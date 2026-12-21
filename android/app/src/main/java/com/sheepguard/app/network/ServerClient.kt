package com.sheepguard.app.network

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.sheepguard.app.data.CameraInfo
import com.sheepguard.app.data.CameraPreset
import com.sheepguard.app.data.CameraTestResult
import com.sheepguard.app.data.GateJobStatus
import com.sheepguard.app.data.GuardEvent
import com.sheepguard.app.data.NormPoint
import com.sheepguard.app.data.OnDemandCountResult
import com.sheepguard.app.data.ServerConfigMeta
import com.sheepguard.app.data.ServerStatus
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class ServerClient {
    @Volatile
    private var authToken: String = ""

    private val authInterceptor = Interceptor { chain ->
        val tok = authToken
        val orig = chain.request()
        if (tok.isBlank()) {
            chain.proceed(orig)
        } else {
            chain.proceed(orig.newBuilder().header("Authorization", "Bearer $tok").build())
        }
    }

    private val apiClient = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val countClient = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .build()

    private val streamClient = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun setAuthToken(token: String) {
        authToken = token.trim()
    }

    private fun normalizeBaseUrl(raw: String): String {
        return raw.trim().trimEnd('/')
    }

    fun testConnection(baseUrl: String): Pair<Boolean, String> {
        val url = "${normalizeBaseUrl(baseUrl)}/health"
        val req = Request.Builder().url(url).get().build()
        val t0 = System.nanoTime()
        return apiClient.newCall(req).execute().use { resp ->
            val ms = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
            if (!resp.isSuccessful) {
                false to "HTTP ${resp.code}"
            } else {
                // Also verify auth passes on /api/status if auth token is enabled
                val statusOk = fetchStatus(baseUrl) != null
                if (statusOk) {
                    true to "متصل بنجاح (${ms} ms)"
                } else {
                    false to "فشل التحقق (تأكد من رمز الأمان API Token)"
                }
            }
        }
    }

    fun fetchStatus(baseUrl: String): ServerStatus? {
        val url = "${normalizeBaseUrl(baseUrl)}/api/status"
        val req = Request.Builder().url(url).get().build()
        apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string() ?: return null
            return parseStatus(JSONObject(body))
        }
    }

    fun fetchConfigMeta(baseUrl: String): ServerConfigMeta? {
        val raw = fetchConfigRaw(normalizeBaseUrl(baseUrl)) ?: return null
        val o = JSONObject(raw)
        return ServerConfigMeta(
            ntfyTopicUrl = o.optString("ntfy_topic_url", ""),
            roiYMin = o.optDouble("roi_y_min", 0.0),
            videoSource = o.optString("video_source", "")
        )
    }

    fun setArmed(baseUrl: String, armed: Boolean): Boolean {
        val url = "${normalizeBaseUrl(baseUrl)}/api/armed"
        val json = JSONObject().put("armed", armed).toString()
        val req = Request.Builder()
            .url(url)
            .post(json.toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(req).execute().use { return it.isSuccessful }
    }

    fun updateMode(
        baseUrl: String,
        denseFlockMode: Boolean? = null,
        pointMode: Boolean? = null,
        roiYMin: Double? = null
    ): ServerStatus? {
        val url = "${normalizeBaseUrl(baseUrl)}/api/mode"
        val obj = JSONObject()
        denseFlockMode?.let { obj.put("dense_flock_mode", it) }
        pointMode?.let { obj.put("point_mode", it) }
        roiYMin?.let { obj.put("roi_y_min", it) }
        val req = Request.Builder()
            .url(url)
            .post(obj.toString().toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string() ?: return null
            val root = JSONObject(body)
            return if (root.has("status")) parseStatus(root.getJSONObject("status")) else null
        }
    }

    fun updateVideoSource(baseUrl: String, source: String, ntfyUrl: String): Boolean {
        val base = normalizeBaseUrl(baseUrl)
        val raw = fetchConfigRaw(base) ?: return false
        val cfgJson = JSONObject(raw)
        if (source.isNotBlank()) cfgJson.put("video_source", source.trim())
        cfgJson.put("ntfy_topic_url", ntfyUrl.trim())

        val postReq = Request.Builder()
            .url("$base/api/config")
            .post(cfgJson.toString().toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(postReq).execute().use { return it.isSuccessful }
    }

    fun updateNtfyTopicUrl(baseUrl: String, ntfyUrl: String): Pair<Boolean, String> {
        val base = normalizeBaseUrl(baseUrl)
        val raw = fetchConfigRaw(base) ?: return false to "تعذّر الاتصال بالسيرفر"
        val cfgJson = JSONObject(raw)
        cfgJson.put("ntfy_topic_url", ntfyUrl.trim())
        val postReq = Request.Builder()
            .url("$base/api/config")
            .post(cfgJson.toString().toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(postReq).execute().use { resp ->
            if (resp.isSuccessful) return true to "تم حفظ قناة الإنذار الخارجي"
            val detail = runCatching { JSONObject(resp.body?.string() ?: "{}").optString("detail") }.getOrDefault("")
            return false to (detail.ifBlank { "HTTP ${resp.code}" })
        }
    }

    fun fetchCameraPresets(baseUrl: String): List<CameraPreset> {
        val url = "${normalizeBaseUrl(baseUrl)}/api/cameras/presets"
        val req = Request.Builder().url(url).get().build()
        apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string() ?: return emptyList()
            val arr = JSONObject(body).optJSONArray("presets") ?: return emptyList()
            val out = ArrayList<CameraPreset>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    CameraPreset(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        defaultPort = o.optInt("default_port", 554),
                        defaultUser = o.optString("default_user", "admin"),
                        needsChannel = o.optBoolean("needs_channel", false),
                        guideAr = o.optString("guide_ar", "")
                    )
                )
            }
            return out
        }
    }

    fun buildAndTestCamera(
        baseUrl: String,
        brand: String,
        ip: String,
        port: Int,
        username: String,
        password: String,
        channel: Int,
        quality: String,
        applyImmediately: Boolean,
        role: String = "both",
        cameraName: String = "",
        createNew: Boolean = false,
        cameraId: String = ""
    ): CameraTestResult {
        val url = "${normalizeBaseUrl(baseUrl)}/api/cameras/build-and-test"
        val payload = JSONObject()
            .put("brand", brand)
            .put("ip", ip.trim())
            .put("port", port)
            .put("username", username.trim())
            .put("password", password.trim())
            .put("channel", channel)
            .put("quality", quality)
            .put("apply_immediately", applyImmediately)
            .put("role", role)
            .put("camera_name", cameraName.trim())
            .put("create_new", createNew)
            .put("camera_id", cameraId.trim())
        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string() ?: "{}"
            val o = JSONObject(body)
            return CameraTestResult(
                ok = o.optBoolean("ok", false),
                url = o.optString("url", ""),
                message = o.optString("message", o.optString("detail", "تعذر فحص الكاميرا"))
            )
        }
    }

    fun triggerOnDemandCount(
        baseUrl: String,
        camId: String? = null,
        useSahi: Boolean = true
    ): OnDemandCountResult {
        val base = normalizeBaseUrl(baseUrl)
        val endpoint = if (!camId.isNullOrBlank()) {
            "$base/api/cameras/$camId/count?use_sahi=$useSahi&model_name=rtdetr-l"
        } else {
            "$base/count?use_sahi=$useSahi&model_name=rtdetr-l"
        }
        val req = Request.Builder()
            .url(endpoint)
            .post("{}".toRequestBody(jsonMediaType))
            .build()
        countClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string() ?: "{}"
            if (!resp.isSuccessful) {
                val detail = try { JSONObject(body).optString("detail") } catch (_: Exception) { "" }
                return OnDemandCountResult(
                    ok = false,
                    message = detail.ifBlank { "HTTP ${resp.code}" }
                )
            }
            val o = JSONObject(body)
            return OnDemandCountResult(
                ok = o.optString("status", "ok") == "ok",
                count = o.optInt("count", 0),
                source = o.optString("source", ""),
                message = "تم عدّ ${o.optInt("count", 0)} رأس (${o.optString("source", "gpu")})"
            )
        }
    }

    fun updateCameraRole(baseUrl: String, camId: String, role: String): Boolean {
        val url = "${normalizeBaseUrl(baseUrl)}/api/cameras/$camId/mode"
        val json = JSONObject().put("role", role).toString()
        val req = Request.Builder()
            .url(url)
            .post(json.toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(req).execute().use { return it.isSuccessful }
    }

    fun setCameraArmed(baseUrl: String, camId: String, armed: Boolean): Boolean {
        val url = "${normalizeBaseUrl(baseUrl)}/api/cameras/$camId/armed"
        val json = JSONObject().put("armed", armed).toString()
        val req = Request.Builder()
            .url(url)
            .post(json.toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(req).execute().use { return it.isSuccessful }
    }

    fun updateCameraMode(
        baseUrl: String,
        camId: String,
        denseFlockMode: Boolean? = null,
        pointMode: Boolean? = null,
        roiYMin: Double? = null,
        gateInDirection: String? = null,
        gateOneWay: Boolean? = null
    ): Boolean {
        val url = "${normalizeBaseUrl(baseUrl)}/api/cameras/$camId/mode"
        val obj = JSONObject()
        denseFlockMode?.let { obj.put("dense_flock_mode", it) }
        pointMode?.let { obj.put("point_mode", it) }
        roiYMin?.let { obj.put("roi_y_min", it) }
        gateInDirection?.let { obj.put("gate_in_direction", it) }
        gateOneWay?.let { obj.put("gate_one_way", it) }
        val req = Request.Builder()
            .url(url)
            .post(obj.toString().toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(req).execute().use { return it.isSuccessful }
    }

    fun startCameraRecording(baseUrl: String, camId: String): Pair<Boolean, String?> {
        val url = "${normalizeBaseUrl(baseUrl)}/api/cameras/$camId/record/start"
        val req = Request.Builder()
            .url(url)
            .post("{}".toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) return true to null
            val detail = runCatching { JSONObject(resp.body?.string() ?: "{}").optString("detail") }.getOrDefault("")
            return false to detail.ifBlank { "HTTP ${resp.code}" }
        }
    }

    fun stopCameraRecording(baseUrl: String, camId: String): GateJobStatus? {
        val url = "${normalizeBaseUrl(baseUrl)}/api/cameras/$camId/record/stop"
        val req = Request.Builder()
            .url(url)
            .post("{}".toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val raw = resp.body?.string() ?: return null
            return parseGateJob(JSONObject(raw))
        }
    }

    // Stream video from ContentResolver without loading the entire MP4 into RAM (prevents OOM)
    fun uploadGateVideoUriStream(
        baseUrl: String,
        cr: ContentResolver,
        uri: Uri,
        fileName: String,
        gateStart: NormPoint = NormPoint(0.10f, 0.62f),
        gateEnd: NormPoint = NormPoint(0.95f, 0.62f),
        inDirection: String = "right_to_left",
        oneWay: Boolean = true,
        highAccuracy: Boolean = true,
        camId: String? = null
    ): GateJobStatus? {
        val url = "${normalizeBaseUrl(baseUrl)}/api/gate/count-video"
        val streamBody = object : RequestBody() {
            override fun contentType(): MediaType = "video/mp4".toMediaType()
            override fun writeTo(sink: BufferedSink) {
                cr.openInputStream(uri)?.use { inp ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = inp.read(buf)
                        if (read < 0) break
                        sink.write(buf, 0, read)
                    }
                } ?: throw IllegalStateException("تعذر فتح ملف الفيديو")
            }
        }
        val builder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", fileName, streamBody)
            .addFormDataPart("gate_start_x", gateStart.x.toString())
            .addFormDataPart("gate_start_y", gateStart.y.toString())
            .addFormDataPart("gate_end_x", gateEnd.x.toString())
            .addFormDataPart("gate_end_y", gateEnd.y.toString())
            .addFormDataPart("gate_in_direction", inDirection)
            .addFormDataPart("one_way", oneWay.toString())
            .addFormDataPart("high_accuracy", highAccuracy.toString())
        if (!camId.isNullOrBlank()) {
            builder.addFormDataPart("camera_id", camId)
        }
        val req = Request.Builder().url(url).post(builder.build()).build()
        countClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val raw = resp.body?.string() ?: return null
            return parseGateJob(JSONObject(raw))
        }
    }

    fun fetchGateJobStatus(baseUrl: String, jobId: String): GateJobStatus? {
        val url = "${normalizeBaseUrl(baseUrl)}/api/gate/jobs/$jobId"
        val req = Request.Builder().url(url).get().build()
        apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val raw = resp.body?.string() ?: return null
            return parseGateJob(JSONObject(raw))
        }
    }

    private fun parseGateJob(o: JSONObject): GateJobStatus {
        return GateJobStatus(
            jobId = o.optString("job_id", ""),
            status = o.optString("status", "idle"),
            progress = o.optInt("progress", 0),
            framesDone = o.optInt("frames_done", 0),
            framesTotal = o.optInt("frames_total", 0),
            sheepIn = o.optInt("sheep_in", 0),
            sheepOut = o.optInt("sheep_out", 0),
            netEntered = o.optInt("net_entered", 0),
            elapsedSec = o.optDouble("elapsed_sec", 0.0),
            highAccuracy = o.optBoolean("high_accuracy", true),
            replayReady = o.optBoolean("replay_ready", false),
            message = o.optString("message", "")
        )
    }

    fun downloadGateReplayBytes(baseUrl: String, jobId: String): ByteArray? {
        val url = "${normalizeBaseUrl(baseUrl)}/api/gate/jobs/$jobId/video"
        val req = Request.Builder().url(url).get().build()
        countClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return resp.body?.bytes()
        }
    }

    fun resetCameraCounts(baseUrl: String, camId: String): Boolean {
        val url = "${normalizeBaseUrl(baseUrl)}/api/cameras/$camId/reset-counts"
        val req = Request.Builder()
            .url(url)
            .post("{}".toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(req).execute().use { return it.isSuccessful }
    }

    fun saveCameraZones(
        baseUrl: String,
        camId: String,
        gateStart: NormPoint?,
        gateEnd: NormPoint?,
        roiPolygon: List<NormPoint>
    ): Boolean {
        val base = normalizeBaseUrl(baseUrl)
        val raw = fetchConfigRaw(base) ?: return false
        val cfgObj = JSONObject(raw)
        val cams = cfgObj.optJSONArray("cameras") ?: return false
        var targetObj: JSONObject? = null
        for (i in 0 until cams.length()) {
            val c = cams.getJSONObject(i)
            if (c.optString("id") == camId) {
                targetObj = c
                break
            }
        }
        val camObj = targetObj ?: return false
        if (gateStart != null && gateEnd != null) {
            val gateObj = camObj.optJSONObject("gate_line") ?: JSONObject()
            gateObj.put("enabled", true)
            gateObj.put("start", JSONObject().put("x", gateStart.x.toDouble()).put("y", gateStart.y.toDouble()))
            gateObj.put("end", JSONObject().put("x", gateEnd.x.toDouble()).put("y", gateEnd.y.toDouble()))
            camObj.put("gate_line", gateObj)
        } else {
            val gateObj = camObj.optJSONObject("gate_line") ?: JSONObject()
            gateObj.put("enabled", false)
            camObj.put("gate_line", gateObj)
        }
        val roiArr = org.json.JSONArray()
        for (pt in roiPolygon) {
            roiArr.put(JSONObject().put("x", pt.x.toDouble()).put("y", pt.y.toDouble()))
        }
        camObj.put("roi_polygon", roiArr)

        val putReq = Request.Builder()
            .url("$base/api/cameras/$camId")
            .put(camObj.toString().toRequestBody(jsonMediaType))
            .build()
        apiClient.newCall(putReq).execute().use { return it.isSuccessful }
    }

    fun countUploadedImage(
        baseUrl: String,
        bytes: ByteArray,
        fileName: String,
        useSahi: Boolean = true,
        roiYMin: Double = 0.0,
        camId: String? = null
    ): OnDemandCountResult {
        val base = normalizeBaseUrl(baseUrl)
        val mediaType = "image/jpeg".toMediaType()
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", fileName, bytes.toRequestBody(mediaType))
            .build()
        val camQ = if (!camId.isNullOrBlank()) "&camera_id=$camId" else ""
        val roiQ = if (roiYMin > 0.0) "&roi_y_min=$roiYMin" else ""
        val req = Request.Builder()
            .url("$base/count?use_sahi=$useSahi&model_name=rtdetr-l$roiQ$camQ")
            .post(body)
            .build()
        countClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string() ?: "{}"
            if (!resp.isSuccessful) {
                return OnDemandCountResult(ok = false, message = "HTTP ${resp.code}")
            }
            val o = JSONObject(raw)
            return OnDemandCountResult(
                ok = o.optString("status", "ok") == "ok",
                count = o.optInt("count", 0),
                source = o.optString("source", ""),
                message = "العدد في الصورة: ${o.optInt("count", 0)} رأس"
            )
        }
    }

    fun uploadCameraMedia(baseUrl: String, camId: String?, bytes: ByteArray, fileName: String): Boolean {
        val base = normalizeBaseUrl(baseUrl)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", fileName, bytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        val q = if (!camId.isNullOrBlank()) "?camera_id=$camId" else ""
        val req = Request.Builder()
            .url("$base/api/upload-video$q")
            .post(body)
            .build()
        countClient.newCall(req).execute().use { return it.isSuccessful }
    }

    fun deleteCamera(baseUrl: String, camId: String): Boolean {
        val url = "${normalizeBaseUrl(baseUrl)}/api/cameras/$camId"
        val req = Request.Builder().url(url).delete().build()
        apiClient.newCall(req).execute().use { return it.isSuccessful }
    }

    private fun fetchConfigRaw(base: String): String? {
        val req = Request.Builder().url("$base/api/config").get().build()
        apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return resp.body?.string()
        }
    }

    fun fetchEvents(baseUrl: String, limit: Int = 40): List<GuardEvent> {
        val url = "${normalizeBaseUrl(baseUrl)}/api/events?limit=$limit"
        val req = Request.Builder().url(url).get().build()
        apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string() ?: return emptyList()
            val arr = JSONObject(body).optJSONArray("events") ?: return emptyList()
            val out = ArrayList<GuardEvent>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val snap = if (obj.isNull("snapshot_filename")) null else obj.optString("snapshot_filename").ifBlank { null }
                out.add(
                    GuardEvent(
                        id = obj.optLong("id"),
                        createdAt = obj.optDouble("created_at"),
                        eventType = obj.optString("event_type"),
                        message = obj.optString("message"),
                        snapshotFilename = snap
                    )
                )
            }
            return out
        }
    }

    fun fetchSnapshot(baseUrl: String, filename: String): Bitmap? {
        val url = "${normalizeBaseUrl(baseUrl)}/api/snapshots/$filename"
        val req = Request.Builder().url(url).get().build()
        apiClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val bytes = resp.body?.bytes() ?: return null
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
    }

    fun connectWebSocket(
        baseUrl: String,
        onStatus: (ServerStatus) -> Unit,
        onThiefAlert: (String, String?) -> Unit,
        onConnectionChanged: (Boolean) -> Unit
    ): WebSocket {
        val normalized = normalizeBaseUrl(baseUrl)
        val baseWs = when {
            normalized.startsWith("https://") -> "wss://" + normalized.removePrefix("https://") + "/ws"
            normalized.startsWith("http://") -> "ws://" + normalized.removePrefix("http://") + "/ws"
            else -> "ws://$normalized/ws"
        }
        val tok = authToken
        val wsUrl = if (tok.isNotBlank()) "$baseWs?token=${URLEncoder.encode(tok, "UTF-8")}" else baseWs
        val req = Request.Builder().url(wsUrl).build()
        return apiClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onConnectionChanged(true)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val root = JSONObject(text)
                    when (root.optString("type")) {
                        "status" -> onStatus(parseStatus(root.getJSONObject("data")))
                        "thief_alert" -> {
                            val data = root.getJSONObject("data")
                            val msg = data.optString("message", "تم رصد متسلل!")
                            val snap = if (data.isNull("snapshot_filename")) null else data.optString("snapshot_filename").ifBlank { null }
                            onThiefAlert(msg, snap)
                        }
                    }
                } catch (_: Exception) {
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onConnectionChanged(false)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onConnectionChanged(false)
            }
        })
    }

    fun streamMjpeg(
        baseUrl: String,
        camId: String? = null,
        isActive: () -> Boolean,
        onFrame: (Bitmap) -> Unit,
        onError: (String) -> Unit
    ) {
        val path = if (!camId.isNullOrBlank()) "/api/cameras/$camId/stream" else "/api/stream"
        streamMjpegUrl("${normalizeBaseUrl(baseUrl)}$path", isActive, onFrame, onError)
    }

    fun streamGateReplay(
        baseUrl: String,
        jobId: String,
        speed: Float = 1.0f,
        isActive: () -> Boolean,
        onFrame: (Bitmap) -> Unit,
        onError: (String) -> Unit
    ) {
        val url = "${normalizeBaseUrl(baseUrl)}/api/gate/jobs/$jobId/replay?speed=$speed&loop=true"
        streamMjpegUrl(url, isActive, onFrame, onError)
    }

    private fun streamMjpegUrl(
        url: String,
        isActive: () -> Boolean,
        onFrame: (Bitmap) -> Unit,
        onError: (String) -> Unit
    ) {
        val req = Request.Builder().url(url).get().build()
        try {
            streamClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    onError("HTTP ${resp.code}")
                    return
                }
                val stream = resp.body?.byteStream() ?: return
                val frameBuf = ByteArrayOutputStream()
                var prev = -1
                var inJpeg = false

                while (isActive()) {
                    val b = stream.read()
                    if (b == -1) break
                    if (!inJpeg) {
                        if (prev == 0xFF && b == 0xD8) {
                            frameBuf.reset()
                            frameBuf.write(0xFF)
                            frameBuf.write(0xD8)
                            inJpeg = true
                        }
                    } else {
                        frameBuf.write(b)
                        if (prev == 0xFF && b == 0xD9) {
                            val bytes = frameBuf.toByteArray()
                            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            if (bmp != null) {
                                onFrame(bmp)
                            }
                            inJpeg = false
                        }
                    }
                    prev = b
                }
            }
        } catch (e: Exception) {
            if (isActive()) {
                onError(e.message ?: "Stream error")
            }
        }
    }

    private fun parseStatus(obj: JSONObject): ServerStatus {
        val camsArr = obj.optJSONArray("cameras")
        val cams = ArrayList<CameraInfo>()
        if (camsArr != null) {
            for (i in 0 until camsArr.length()) {
                val c = camsArr.getJSONObject(i)
                cams.add(
                    CameraInfo(
                        id = c.optString("id"),
                        name = c.optString("name", "كاميرا"),
                        role = c.optString("role", "both"),
                        status = c.optString("status", "idle"),
                        videoSource = c.optString("video_source", ""),
                        armed = c.optBoolean("armed", true),
                        pointMode = c.optBoolean("point_mode", true),
                        liveSheep = c.optInt("live_sheep", 0),
                        sheepIn = c.optInt("sheep_in", 0),
                        sheepOut = c.optInt("sheep_out", 0),
                        intruderActive = c.optBoolean("intruder_active", false),
                        recordingActive = c.optBoolean("recording_active", false),
                        recordingElapsedSec = c.optDouble("recording_elapsed_sec", 0.0),
                        gateInDirection = c.optString("gate_in_direction", "right_to_left"),
                        gateOneWay = c.optBoolean("gate_one_way", false)
                    )
                )
            }
        }
        val activeJobObj = obj.optJSONObject("active_gate_job")
        val activeJob = activeJobObj?.let { parseGateJob(it) }
        return ServerStatus(
            status = obj.optString("status", "idle"),
            modalConfigured = obj.optBoolean("modal_configured", false),
            denseFlockMode = obj.optBoolean("dense_flock_mode", false),
            pointMode = obj.optBoolean("point_mode", true),
            roiYMin = obj.optDouble("roi_y_min", 0.0),
            videoSource = obj.optString("video_source", ""),
            armed = obj.optBoolean("armed", true),
            liveSheep = obj.optInt("total_live_sheep", obj.optInt("live_sheep", 0)),
            sheepIn = obj.optInt("sheep_in", 0),
            sheepOut = obj.optInt("sheep_out", 0),
            intruderActive = obj.optInt("intruder_active", 0) == 1 || obj.optBoolean("intruder_active", false),
            recordingActive = obj.optBoolean("recording_active", false),
            recordingElapsedSec = obj.optDouble("recording_elapsed_sec", 0.0),
            gateInDirection = obj.optString("gate_in_direction", "right_to_left"),
            gateOneWay = obj.optBoolean("gate_one_way", false),
            activeGateJob = activeJob,
            cameras = cams
        )
    }
}
