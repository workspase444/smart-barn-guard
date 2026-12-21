package com.sheepguard.app.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import ai.onnxruntime.providers.NNAPIFlags
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Build
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Collections
import java.util.EnumSet
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

data class OnDeviceDetection(
    val classId: Int,
    val confidence: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val cxNorm: Float,
    val cyNorm: Float,
    val footYNorm: Float
)

class OnDeviceDetector(context: Context, modelAssetName: String = "yolo11n_416.onnx") {
    private val appCtx = context.applicationContext
    private val assetName = modelAssetName
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var inputName: String = "images"
    val inputSize: Int = 416

    private val lock = Any()
    private val plane = inputSize * inputSize
    private val pixelScratch = IntArray(plane)
    private val chwDirect: FloatBuffer = ByteBuffer
        .allocateDirect(3 * plane * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private val letterboxBmp: Bitmap = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
    private val letterboxCanvas = Canvas(letterboxBmp)
    private val dstRect = RectF()
    private val bgPaint = android.graphics.Paint().apply {
        color = Color.rgb(114, 114, 114)
        style = android.graphics.Paint.Style.FILL
    }
    private val bmpPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

    // Precomputed 256-entry normalization & dark shadow-lift LUTs (0 divisions in hot pixel loop)
    private val normLut = FloatArray(256) { it / 255f }
    private val gammaLut = FloatArray(256) { i ->
        ((i / 255.0).pow(0.76).toFloat()).coerceIn(0f, 1f)
    }

    private fun isEmulatorDevice(): Boolean {
        return Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
            Build.MODEL.contains("Emulator", ignoreCase = true) ||
            Build.MODEL.contains("Android SDK", ignoreCase = true) ||
            Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
            Build.HARDWARE.contains("goldfish", ignoreCase = true)
    }

    private fun ensureModelFile(): File {
        val modelFile = File(appCtx.filesDir, assetName)
        if (!modelFile.exists() || modelFile.length() == 0L) {
            appCtx.assets.open(assetName).use { inp ->
                modelFile.outputStream().use { out -> inp.copyTo(out) }
            }
        }
        return modelFile
    }

    private fun createSessionWithOpts(e: OrtEnvironment, path: String, enableAccelerators: Boolean): OrtSession {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            if (enableAccelerators) {
                runCatching { addXnnpack(Collections.emptyMap()) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && !isEmulatorDevice()) {
                    runCatching { addNnapi(EnumSet.of(NNAPIFlags.USE_FP16)) }
                }
            }
            val optFile = File(appCtx.cacheDir, "${assetName}.ort")
            runCatching { setOptimizedModelFilePath(optFile.absolutePath) }
        }
        return e.createSession(path, opts)
    }

    private fun ensureLoaded(): Boolean {
        if (session != null) return true
        return synchronized(lock) {
            if (session != null) return@synchronized true
            try {
                val e = OrtEnvironment.getEnvironment()
                val modelFile = ensureModelFile()
                val s = try {
                    createSessionWithOpts(e, modelFile.absolutePath, enableAccelerators = true)
                } catch (hwErr: Exception) {
                    Log.w("OnDeviceDetector", "Hardware EP fallback to CPU: ${hwErr.message}")
                    createSessionWithOpts(e, modelFile.absolutePath, enableAccelerators = false)
                }
                env = e
                session = s
                inputName = s.inputNames.firstOrNull() ?: "images"
                true
            } catch (exc: Exception) {
                Log.e("OnDeviceDetector", "Failed to load ONNX model: ${exc.message}", exc)
                false
            }
        }
    }

    fun detect(
        bitmap: Bitmap,
        sheepConf: Float = 0.22f,
        personConf: Float = 0.36f,
        iouThreshold: Float = 0.60f,
        targetClasses: IntArray = intArrayOf(18)
    ): List<OnDeviceDetection> {
        if (!ensureLoaded()) return emptyList()
        val e = env ?: return emptyList()
        val s = session ?: return emptyList()

        val origW = bitmap.width.coerceAtLeast(1)
        val origH = bitmap.height.coerceAtLeast(1)
        val scale = min(inputSize.toFloat() / origW.toFloat(), inputSize.toFloat() / origH.toFloat())
        val nw = (origW * scale).roundToInt().coerceIn(1, inputSize)
        val nh = (origH * scale).roundToInt().coerceIn(1, inputSize)
        val padX = (inputSize - nw) / 2f
        val padY = (inputSize - nh) / 2f

        synchronized(lock) {
            // Draw into preallocated 416x416 canvas without allocating temporary scaled Bitmaps
            letterboxCanvas.drawRect(0f, 0f, inputSize.toFloat(), inputSize.toFloat(), bgPaint)
            dstRect.set(padX, padY, padX + nw, padY + nh)
            letterboxCanvas.drawBitmap(bitmap, null, dstRect, bmpPaint)

            letterboxBmp.getPixels(pixelScratch, 0, inputSize, 0, 0, inputSize, inputSize)

            // Quick lower-ROI BT.601 luma estimate to apply shadow lift on dusk/night scenes
            val startY = (padY + nh * 0.35f).roundToInt().coerceIn(0, inputSize - 1)
            var lumaSum = 0L
            var lumaCount = 0L
            var y = startY
            while (y < (padY + nh).roundToInt().coerceAtMost(inputSize)) {
                var x = padX.roundToInt().coerceIn(0, inputSize - 1)
                val endX = (padX + nw).roundToInt().coerceAtMost(inputSize)
                val rowOff = y * inputSize
                while (x < endX) {
                    val px = pixelScratch[rowOff + x]
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    lumaSum += (77L * r + 150L * g + 29L * b) ushr 8
                    lumaCount += 1L
                    x += 8
                }
                y += 8
            }
            val meanLuma = if (lumaCount > 0L) (lumaSum.toFloat() / lumaCount.toFloat()) else 128f
            val lut = if (meanLuma < 78f) gammaLut else normLut

            chwDirect.clear()
            for (i in 0 until plane) {
                val px = pixelScratch[i]
                chwDirect.put(i, lut[(px ushr 16) and 0xFF])
                chwDirect.put(plane + i, lut[(px ushr 8) and 0xFF])
                chwDirect.put(plane * 2 + i, lut[px and 0xFF])
            }
            chwDirect.position(0)

            val shape = longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())
            OnnxTensor.createTensor(e, chwDirect, shape).use { tensor ->
                s.run(Collections.singletonMap(inputName, tensor)).use { outputs ->
                    val outTensor = outputs[0] as? OnnxTensor ?: return emptyList()
                    val tInfo = outTensor.info as? TensorInfo ?: return emptyList()
                    val fb = outTensor.floatBuffer ?: return emptyList()
                    return decodeFlatTensor(
                        buf = fb,
                        dims = tInfo.shape,
                        origW = origW.toFloat(),
                        origH = origH.toFloat(),
                        scale = scale,
                        padX = padX,
                        padY = padY,
                        sheepConf = sheepConf,
                        personConf = personConf,
                        iouThreshold = iouThreshold,
                        targetClasses = targetClasses
                    )
                }
            }
        }
    }

    private fun decodeFlatTensor(
        buf: FloatBuffer,
        dims: LongArray,
        origW: Float,
        origH: Float,
        scale: Float,
        padX: Float,
        padY: Float,
        sheepConf: Float,
        personConf: Float,
        iouThreshold: Float,
        targetClasses: IntArray
    ): List<OnDeviceDetection> {
        val d0: Int
        val d1: Int
        when (dims.size) {
            3 -> {
                d0 = dims[1].toInt()
                d1 = dims[2].toInt()
            }
            2 -> {
                d0 = dims[0].toInt()
                d1 = dims[1].toInt()
            }
            else -> return emptyList()
        }
        if (d0 <= 0 || d1 <= 0) return emptyList()

        // Dynamically supports 80-class COCO (84 rows) and custom 1–124 class models (e.g., 6 rows)
        val transposedLayout = d0 < d1 && d0 in 5..128
        val numPred = if (transposedLayout) d1 else d0
        val numAttrs = if (transposedLayout) d0 else d1
        if (numAttrs < 5) return emptyList()

        buf.rewind()
        val limit = buf.remaining()

        val candidatesByClass = HashMap<Int, MutableList<OnDeviceDetection>>()
        for (cid in targetClasses) candidatesByClass[cid] = ArrayList()

        for (i in 0 until numPred) {
            var bestCid = -1
            var bestScore = 0f
            for (cid in targetClasses) {
                val attrIdx = 4 + cid
                if (attrIdx >= numAttrs) continue
                val flatIdx = if (transposedLayout) attrIdx * numPred + i else i * numAttrs + attrIdx
                if (flatIdx >= limit) continue
                val sc = buf.get(flatIdx)
                val thr = if (cid == 0) personConf else sheepConf
                if (sc >= thr && sc > bestScore) {
                    bestScore = sc
                    bestCid = cid
                }
            }
            if (bestCid < 0) continue

            val cxBox = buf.get(if (transposedLayout) i else i * numAttrs)
            val cyBox = buf.get(if (transposedLayout) numPred + i else i * numAttrs + 1)
            val wBox = buf.get(if (transposedLayout) 2 * numPred + i else i * numAttrs + 2)
            val hBox = buf.get(if (transposedLayout) 3 * numPred + i else i * numAttrs + 3)

            val cxOrig = (cxBox - padX) / scale
            val cyOrig = (cyBox - padY) / scale
            val wOrig = wBox / scale
            val hOrig = hBox / scale

            val x1 = (cxOrig - wOrig * 0.5f).coerceIn(0f, origW - 1f)
            val y1 = (cyOrig - hOrig * 0.5f).coerceIn(0f, origH - 1f)
            val x2 = (cxOrig + wOrig * 0.5f).coerceIn(0f, origW - 1f)
            val y2 = (cyOrig + hOrig * 0.5f).coerceIn(0f, origH - 1f)
            if (x2 <= x1 + 2f || y2 <= y1 + 2f) continue

            val cxN = ((x1 + x2) * 0.5f) / origW
            val cyN = ((y1 + y2) * 0.5f) / origH
            candidatesByClass[bestCid]?.add(
                OnDeviceDetection(
                    classId = bestCid,
                    confidence = bestScore,
                    left = x1,
                    top = y1,
                    right = x2,
                    bottom = y2,
                    cxNorm = cxN,
                    cyNorm = cyN,
                    footYNorm = y2 / origH
                )
            )
        }

        val finalList = ArrayList<OnDeviceDetection>()
        for ((_, list) in candidatesByClass) {
            if (list.isEmpty()) continue
            val nmsKept = applyNms(list, iouThreshold)
            finalList.addAll(suppressFragments(nmsKept))
        }
        return finalList
    }

    private fun boxIou(a: OnDeviceDetection, b: OnDeviceDetection): Float {
        val ix1 = max(a.left, b.left)
        val iy1 = max(a.top, b.top)
        val ix2 = min(a.right, b.right)
        val iy2 = min(a.bottom, b.bottom)
        val iw = max(0f, ix2 - ix1)
        val ih = max(0f, iy2 - iy1)
        val inter = iw * ih
        if (inter <= 0f) return 0f
        val areaA = max(1f, (a.right - a.left) * (a.bottom - a.top))
        val areaB = max(1f, (b.right - b.left) * (b.bottom - b.top))
        return inter / (areaA + areaB - inter)
    }

    private fun applyNms(dets: List<OnDeviceDetection>, iouThr: Float): List<OnDeviceDetection> {
        val sorted = dets.sortedByDescending { it.confidence }
        val kept = ArrayList<OnDeviceDetection>()
        for (cand in sorted) {
            var sup = false
            for (k in kept) {
                if (boxIou(cand, k) >= iouThr) {
                    sup = true
                    break
                }
            }
            if (!sup) kept.add(cand)
        }
        return kept
    }

    // Fragment-safe containment: drops tiny inner head/leg fragments without deleting nearby lambs
    private fun suppressFragments(
        dets: List<OnDeviceDetection>,
        containmentThr: Float = 0.72f,
        fragmentRatio: Float = 0.30f
    ): List<OnDeviceDetection> {
        val sorted = dets.sortedByDescending { it.confidence }
        val kept = ArrayList<OnDeviceDetection>()
        for (cand in sorted) {
            val areaC = max(1f, (cand.right - cand.left) * (cand.bottom - cand.top))
            var sup = false
            for (prev in kept) {
                val ix1 = max(cand.left, prev.left)
                val iy1 = max(cand.top, prev.top)
                val ix2 = min(cand.right, prev.right)
                val iy2 = min(cand.bottom, prev.bottom)
                if (ix2 > ix1 && iy2 > iy1) {
                    val inter = (ix2 - ix1) * (iy2 - iy1)
                    val areaP = max(1f, (prev.right - prev.left) * (prev.bottom - prev.top))
                    val ios = inter / min(areaC, areaP)
                    val ratio = min(areaC, areaP) / max(areaC, areaP)
                    if (ios >= containmentThr && ratio < fragmentRatio) {
                        sup = true
                        break
                    }
                }
            }
            if (!sup) kept.add(cand)
        }
        return kept
    }

    fun close() {
        synchronized(lock) {
            runCatching { session?.close() }
            session = null
        }
    }
}
