package com.sheepguard.app.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

data class V380Config(
    val enabled: Boolean = false,
    val name: String = "كاميرا اللمبة V380",
    val ip: String = "",
    val port: Int = 8800,
    val deviceId: Long = 0L,
    val username: String = "admin",
    val password: String = "",
    val role: String = "both"
)

data class V380DiscoveredCamera(
    val deviceId: Long,
    val ip: String,
    val mac: String
)

data class V380ConnectResult(
    val ok: Boolean,
    val width: Int = 0,
    val height: Int = 0,
    val snapshot: Bitmap? = null,
    val message: String = ""
)

/**
 * Native Kotlin V380 LAN client (protocol 1167 auth + 301/303 encrypted H.264 stream on port 8800).
 * Allows connecting directly to local V380 bulb/PTZ cameras without external servers or open RTSP ports.
 */
object V380Client {
    private val STATIC_AUTH_KEY = "macrovideo+*#!^@".toByteArray(Charsets.US_ASCII)
    private const val SEARCH_PAYLOAD = "NVDEVSEARCH^100"
    private const val RANDOM_CHARSET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private val OFFSETS = intArrayOf(16, 12, 8, 4, 0, 20)
    private val rng = SecureRandom()

    /** Broadcasts V380 LAN discovery on UDP 10008 and collects responses on UDP 10009. */
    fun discoverCameras(timeoutMs: Int = 1500): List<V380DiscoveredCamera> {
        val found = LinkedHashMap<String, V380DiscoveredCamera>()
        var sock: DatagramSocket? = null
        try {
            sock = try {
                DatagramSocket(10009)
            } catch (_: Exception) {
                DatagramSocket()
            }
            sock.broadcast = true
            sock.soTimeout = 300
            val cmd = SEARCH_PAYLOAD.toByteArray(Charsets.US_ASCII)
            val dest = InetAddress.getByName("255.255.255.255")
            val deadline = System.currentTimeMillis() + timeoutMs
            val rxBuf = ByteArray(512)
            var probes = 0

            while (System.currentTimeMillis() < deadline) {
                if (probes < 4) {
                    runCatching { sock.send(DatagramPacket(cmd, cmd.size, dest, 10008)) }
                    probes++
                }
                try {
                    val pkt = DatagramPacket(rxBuf, rxBuf.size)
                    sock.receive(pkt)
                    val msg = String(pkt.data, 0, pkt.length, Charsets.US_ASCII)
                    val parts = msg.split('^')
                    if (parts.size >= 13 && parts[0] == "NVDEVRESULT") {
                        val mac = parts[2].trim()
                        val devId = parts[3].trim().toLongOrNull() ?: 0L
                        val ip = parts[12].trim()
                        if (devId > 0L && ip.isNotEmpty() && !found.containsKey(mac)) {
                            found[mac] = V380DiscoveredCamera(deviceId = devId, ip = ip, mac = mac)
                        }
                    }
                } catch (_: Exception) {
                    // Timeout waiting for next broadcast reply
                }
            }
        } catch (_: Exception) {
            // Network discovery unsupported or permission denied
        } finally {
            runCatching { sock?.close() }
        }
        return found.values.toList()
    }

    /** Tests login + stream handshake and grabs a single decoded keyframe bitmap. */
    fun testAndCaptureFrame(cfg: V380Config, highRes: Boolean = true): V380ConnectResult {
        if (cfg.ip.isBlank() || cfg.deviceId <= 0L) {
            return V380ConnectResult(false, message = "أدخل عنوان IP ومعرف الجهاز (ID) الصحيح")
        }
        return try {
            val auth = authenticate(cfg.ip, cfg.port, cfg.deviceId, cfg.username, cfg.password)
                ?: return V380ConnectResult(false, message = "تعذّر الوصول للكاميرا على المنفذ ${cfg.port}")
            if (auth.loginResult != 1001) {
                val err = when (auth.loginResult) {
                    1011 -> "اسم المستخدم غير صحيح"
                    1012 -> "كلمة المرور غير صحيحة"
                    1018 -> "معرف الجهاز (ID) غير صحيح"
                    else -> "فشلت المصادقة (رمز ${auth.loginResult})"
                }
                return V380ConnectResult(false, message = err)
            }

            var captured: Bitmap? = null
            var w = 1280
            var h = 720
            openStreamInternal(cfg, auth, highRes, isActive = { captured == null }) { width, height, bmp ->
                w = width
                h = height
                if (captured == null) captured = bmp
            }
            if (captured != null) {
                V380ConnectResult(
                    ok = true,
                    width = captured!!.width,
                    height = captured!!.height,
                    snapshot = captured,
                    message = "نجح ربط كاميرا V380 (${cfg.deviceId}) — الدقة: ${captured!!.width}×${captured!!.height}"
                )
            } else {
                V380ConnectResult(
                    ok = true,
                    width = w,
                    height = h,
                    message = "تم الاتصال بكاميرا V380 (${cfg.deviceId}) بالدقة ${w}×${h}"
                )
            }
        } catch (e: Exception) {
            V380ConnectResult(false, message = "تعذّر الاتصال بكاميرا V380: ${e.message}")
        }
    }

    /** Continuously decodes live video bitmaps from the V380 camera until [isActive] returns false. */
    fun streamFrames(
        cfg: V380Config,
        highRes: Boolean = false,
        isActive: () -> Boolean,
        onFrame: (Bitmap) -> Unit,
        onError: (String) -> Unit
    ) {
        while (isActive()) {
            try {
                val auth = authenticate(cfg.ip, cfg.port, cfg.deviceId, cfg.username, cfg.password)
                if (auth == null || auth.loginResult != 1001) {
                    onError("تعذّر تسجيل الدخول لكاميرا V380 (${auth?.loginResult ?: "timeout"})")
                    Thread.sleep(2000)
                    continue
                }
                openStreamInternal(cfg, auth, highRes, isActive) { _, _, bmp ->
                    onFrame(bmp)
                }
            } catch (e: Exception) {
                if (!isActive()) break
                onError("انقطع الاتصال بكاميرا V380: ${e.message ?: "جاري إعادة المحاولة..."}")
                runCatching { Thread.sleep(1500) }
            }
        }
    }

    private data class AuthSession(
        val loginResult: Int,
        val version: Int,
        val ticket: Int,
        val session: Int
    )

    private fun authenticate(
        ip: String,
        port: Int,
        deviceId: Long,
        username: String,
        password: String
    ): AuthSession? {
        Socket().use { sock ->
            sock.soTimeout = 5000
            sock.connect(InetSocketAddress(ip, port), 5000)
            val cmd = ByteArray(520)
            putUInt32LE(cmd, 0, 1167)
            putUInt32LE(cmd, 4, 120)
            cmd[8] = 31
            putUInt32LE(cmd, 9, 1)
            putUInt32LE(cmd, 13, deviceId)
            val userBytes = username.toByteArray(Charsets.US_ASCII)
            System.arraycopy(userBytes, 0, cmd, 49, minOf(userBytes.size, 32))
            val encPw = generatePassword(password)
            System.arraycopy(encPw, 0, cmd, 81, minOf(encPw.size, 64))

            sock.getOutputStream().apply {
                write(cmd)
                flush()
            }
            val resp = readExact(sock.getInputStream(), 256)
            if (resp.size < 21 || readUInt32LE(resp, 0) != 1168L) return null
            val loginRes = readUInt32LE(resp, 4).toInt()
            val ver = resp[12].toInt() and 0xFF
            val ticket = readUInt32LE(resp, 13).toInt()
            val session = readUInt32LE(resp, 17).toInt()
            return AuthSession(loginRes, ver, ticket, session)
        }
    }

    private fun openStreamInternal(
        cfg: V380Config,
        auth: AuthSession,
        highRes: Boolean,
        isActive: () -> Boolean,
        onDecoded: (Int, Int, Bitmap) -> Unit
    ) {
        Socket().use { sock ->
            sock.soTimeout = 5000
            sock.tcpNoDelay = true
            sock.receiveBufferSize = 32768
            sock.connect(InetSocketAddress(cfg.ip, cfg.port), 5000)

            val cmd301 = ByteArray(256)
            putUInt32LE(cmd301, 0, 301)
            putUInt32LE(cmd301, 4, cfg.deviceId)
            putUInt32LE(cmd301, 8, 0)
            putUInt16LE(cmd301, 12, 20)
            putUInt32LE(cmd301, 14, auth.ticket.toLong() and 0xFFFFFFFFL)
            putUInt32LE(cmd301, 22, 4096) // audio off
            putUInt32LE(cmd301, 26, if (highRes) 1L else 0L)

            val out = sock.getOutputStream()
            out.write(cmd301)
            out.flush()

            val inp = sock.getInputStream()
            val resp401 = ByteArray(412)
            var got = 0
            while (got < 16) {
                val n = inp.read(resp401, got, resp401.size - got)
                if (n <= 0) return
                got += n
            }
            if (readUInt32LE(resp401, 0) != 401L) return
            val res401 = readInt32LE(resp401, 4)
            if (res401 == -11 || res401 == -12) return

            val width = readUInt32LE(resp401, 10).toInt().coerceIn(320, 2560)
            val height = readUInt32LE(resp401, 14).toInt().coerceIn(240, 1920)
            val mediaKey = generateMediaKey(auth.ticket)
            val decrypt = auth.version > 30
            val cipher = if (decrypt) {
                Cipher.getInstance("AES/ECB/NoPadding").apply {
                    init(Cipher.DECRYPT_MODE, SecretKeySpec(mediaKey, "AES"))
                }
            } else null

            val cmd303 = ByteArray(256)
            putUInt32LE(cmd303, 0, 303)
            putUInt16LE(cmd303, 4, 0x3001)
            out.write(cmd303)
            out.flush()

            val decoder = H264DecoderSession(width, height)
            val hdr = ByteArray(12)
            val frameBuf = ByteArrayOutputStream(65536)
            var startType = -1
            var gotKey = false

            try {
                while (isActive()) {
                    val hBytes = readExact(inp, 12, hdr)
                    if (hBytes.size < 12) break
                    if ((hdr[0].toInt() and 0xFF) != 0x7F) continue

                    val ftype = hdr[1].toInt() and 0xFF
                    val total = readUInt16LE(hdr, 3)
                    val cur = readUInt16LE(hdr, 5)
                    val pLen = readUInt16LE(hdr, 7)
                    if (pLen <= 0 || pLen > 24000 || total <= 0 || cur >= total) continue

                    val pay = readExact(inp, pLen)
                    if (pay.size < pLen) break
                    if (ftype == 0x5B) continue

                    if (cur == 0) {
                        frameBuf.reset()
                        startType = ftype
                    }
                    frameBuf.write(pay)

                    if (cur == total - 1 && frameBuf.size() >= 16) {
                        val full = frameBuf.toByteArray()
                        frameBuf.reset()
                        if (startType != 0x00 && startType != 0x01) continue

                        val nalPacket = extractNalAccessUnit(full, cipher) ?: continue
                        val scLen = if (nalPacket.size > 4 && nalPacket[2].toInt() == 0 && nalPacket[3].toInt() == 1) 4 else 3
                        val nalType = if (nalPacket.size > scLen) nalPacket[scLen].toInt() and 0x1F else 0
                        if (!gotKey) {
                            if (startType == 0x00 || nalType == 5 || nalType == 7 || nalType == 8) {
                                gotKey = true
                            } else {
                                continue
                            }
                        }
                        val bmp = decoder.decodeFrame(nalPacket)
                        if (bmp != null) {
                            onDecoded(width, height, bmp)
                        }
                    }
                }
            } finally {
                decoder.release()
            }
        }
    }

    private fun extractNalAccessUnit(full: ByteArray, cipher: Cipher?): ByteArray? {
        for (off in OFFSETS) {
            if (full.size <= off) continue
            val cand = full.copyOfRange(off, full.size)
            if (cipher != null && cand.size >= 16) {
                var o = 0
                while (o + 64 <= cand.size) {
                    var j = 0
                    while (j < 4) {
                        val p = o + j * 16
                        val dec = cipher.doFinal(cand, p, 16)
                        System.arraycopy(dec, 0, cand, p, 16)
                        j++
                    }
                    o += 80
                }
            }
            val limit = minOf(cand.size - 4, 32)
            for (i in 0..limit) {
                val b0 = cand[i].toInt()
                val b1 = cand[i + 1].toInt()
                val b2 = cand[i + 2].toInt()
                val b3 = cand[i + 3].toInt()
                if (b0 == 0 && b1 == 0 && b2 == 0 && b3 == 1 && i + 4 < cand.size) {
                    val nal = cand[i + 4].toInt() and 0x1F
                    if (nal in 1..23) return cand.copyOfRange(i, cand.size)
                } else if (b0 == 0 && b1 == 0 && b2 == 1 && i + 3 < cand.size) {
                    val nal = cand[i + 3].toInt() and 0x1F
                    if (nal in 1..23) {
                        val out = ByteArray(cand.size - i + 1)
                        out[0] = 0
                        System.arraycopy(cand, i, out, 1, cand.size - i)
                        return out
                    }
                }
            }
        }
        return null
    }

    private fun generatePassword(password: String): ByteArray {
        val rk = ByteArray(16) { RANDOM_CHARSET[rng.nextInt(RANDOM_CHARSET.length)].code.toByte() }
        val pwBytes = password.toByteArray(Charsets.US_ASCII)
        val pad = ByteArray(48)
        System.arraycopy(pwBytes, 0, pad, 0, minOf(pwBytes.size, 48))

        val c1 = Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(STATIC_AUTH_KEY, "AES"))
        }
        val step1 = c1.doFinal(pad)

        val c2 = Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(rk, "AES"))
        }
        val step2 = c2.doFinal(step1)

        val out = ByteArray(64)
        System.arraycopy(rk, 0, out, 0, 16)
        System.arraycopy(step2, 0, out, 16, 48)
        return out
    }

    private fun generateMediaKey(ticket: Int): ByteArray {
        val key = ByteArray(16)
        val bb = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(ticket)
        bb.putLong(0x618123462c14795cL)
        bb.putInt(0x82800df0.toInt())
        return key
    }

    private fun readExact(inp: InputStream, len: Int, dst: ByteArray = ByteArray(len)): ByteArray {
        var off = 0
        while (off < len) {
            val n = inp.read(dst, off, len - off)
            if (n <= 0) return dst.copyOf(off)
            off += n
        }
        return dst
    }

    private fun putUInt32LE(b: ByteArray, o: Int, v: Long) {
        b[o] = (v and 0xFF).toByte()
        b[o + 1] = ((v ushr 8) and 0xFF).toByte()
        b[o + 2] = ((v ushr 16) and 0xFF).toByte()
        b[o + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun putUInt16LE(b: ByteArray, o: Int, v: Int) {
        b[o] = (v and 0xFF).toByte()
        b[o + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun readUInt32LE(b: ByteArray, o: Int): Long {
        return (b[o].toLong() and 0xFF) or
            ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or
            ((b[o + 3].toLong() and 0xFF) shl 24)
    }

    private fun readInt32LE(b: ByteArray, o: Int): Int = readUInt32LE(b, o).toInt()

    private fun readUInt16LE(b: ByteArray, o: Int): Int {
        return (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    }
}

private class H264DecoderSession(width: Int, height: Int) {
    private val codec: MediaCodec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val info = MediaCodec.BufferInfo()
    private var ptsUs = 0L

    init {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        codec.configure(fmt, null, null, 0)
        codec.start()
    }

    fun decodeFrame(annexB: ByteArray): Bitmap? {
        val inIdx = codec.dequeueInputBuffer(15_000)
        if (inIdx >= 0) {
            val inBuf = codec.getInputBuffer(inIdx)
            if (inBuf != null) {
                inBuf.clear()
                val copyLen = minOf(annexB.size, inBuf.capacity())
                inBuf.put(annexB, 0, copyLen)
                ptsUs += 50_000L
                codec.queueInputBuffer(inIdx, 0, copyLen, ptsUs, 0)
            }
        }

        var latest: Bitmap? = null
        while (true) {
            val outIdx = codec.dequeueOutputBuffer(info, 25_000)
            if (outIdx >= 0) {
                val img = codec.getOutputImage(outIdx)
                if (img != null) {
                    latest = yuv420ImageToBitmap(img)
                    img.close()
                }
                codec.releaseOutputBuffer(outIdx, false)
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
            } else {
                break
            }
        }
        return latest
    }

    private fun yuv420ImageToBitmap(image: Image): Bitmap? {
        val w = image.width
        val h = image.height
        val planes = image.planes
        if (planes.size < 3) return null

        val nv21 = ByteArray(w * h * 3 / 2)
        val yBuf = planes[0].buffer
        val yRowStride = planes[0].rowStride
        val yPixStride = planes[0].pixelStride
        var pos = 0
        for (row in 0 until h) {
            val base = row * yRowStride
            if (yPixStride == 1) {
                yBuf.position(base)
                yBuf.get(nv21, pos, w)
                pos += w
            } else {
                for (col in 0 until w) {
                    nv21[pos++] = yBuf.get(base + col * yPixStride)
                }
            }
        }

        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer
        val uRowStride = planes[1].rowStride
        val uPixStride = planes[1].pixelStride
        val vRowStride = planes[2].rowStride
        val vPixStride = planes[2].pixelStride
        val halfH = h / 2
        val halfW = w / 2
        for (row in 0 until halfH) {
            val uBase = row * uRowStride
            val vBase = row * vRowStride
            for (col in 0 until halfW) {
                nv21[pos++] = vBuf.get(vBase + col * vPixStride)
                nv21[pos++] = uBuf.get(uBase + col * uPixStride)
            }
        }

        val yuv = YuvImage(nv21, ImageFormat.NV21, w, h, null)
        val baos = ByteArrayOutputStream(w * h / 2)
        yuv.compressToJpeg(Rect(0, 0, w, h), 85, baos)
        val jpg = baos.toByteArray()
        return BitmapFactory.decodeByteArray(jpg, 0, jpg.size)
    }

    fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }
}
