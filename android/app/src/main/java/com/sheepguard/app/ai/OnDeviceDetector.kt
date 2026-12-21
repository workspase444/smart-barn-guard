package com.sheepguard.app.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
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
    val footXNorm: Float,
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
    private val pixelScratch = IntArray(inputSize * inputSize)
    private val chwScratch = FloatArray(3 * inputSize * inputSize)

    private fun ensureLoaded(): Boolean {
        if (session != null) return true
        return synchronized(lock) {
            if (session != null) return@synchronized true
            try {
                val e = OrtEnvironment.getEnvironment()
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(4)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                val bytes = appCtx.assets.open(assetName).use { it.readBytes() }
                val s = e.createSession(bytes, opts)
                env = e
                session = s
                inputName = s.inputNames.firstOrNull() ?: "images"
                true
            } catch (_: Exception) {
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

        val scaled = Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        val canvasBmp = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(canvasBmp)
        canvas.drawColor(Color.rgb(114, 114, 114))
        canvas.drawBitmap(scaled, padX, padY, null)
        if (scaled != bitmap) scaled.recycle()

        synchronized(lock) {
            canvasBmp.getPixels(pixelScratch, 0, inputSize, 0, 0, inputSize, inputSize)
            canvasBmp.recycle()

            val plane = inputSize * inputSize
            for (i in 0 until plane) {
                val px = pixelScratch[i]
                chwScratch[i] = ((px ushr 16) and 0xFF) / 255f
                chwScratch[plane + i] = ((px ushr 8) and 0xFF) / 255f
                chwScratch[plane * 2 + i] = (px and 0xFF) / 255f
            }

            val shape = longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())
            OnnxTensor.createTensor(e, FloatBuffer.wrap(chwScratch), shape).use { tensor ->
                s.run(mapOf(inputName to tensor)).use { outputs ->
                    val raw = outputs[0].value
                    return decodeYoloOutput(
                        raw = raw,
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

    @Suppress("UNCHECKED_CAST")
    private fun decodeYoloOutput(
        raw: Any?,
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
        val batch = raw as? Array<Array<FloatArray>> ?: return emptyList()
        if (batch.isEmpty()) return emptyList()
        val mat = batch[0]
        if (mat.isEmpty()) return emptyList()

        // Standard Ultralytics YOLO11 ONNX layout: [84, N]
        val rows = mat.size
        val cols = mat[0].size
        val transposedLayout = rows < cols && (rows == 84 || rows == 85 || rows == 5)
        val numPred = if (transposedLayout) cols else rows
        val numAttrs = if (transposedLayout) rows else cols
        if (numAttrs < 5) return emptyList()

        val candidatesByClass = HashMap<Int, MutableList<OnDeviceDetection>>()
        for (cid in targetClasses) candidatesByClass[cid] = ArrayList()

        for (i in 0 until numPred) {
            var bestCid = -1
            var bestScore = 0f
            for (cid in targetClasses) {
                val attrIdx = 4 + cid
                if (attrIdx >= numAttrs) continue
                val sc = if (transposedLayout) mat[attrIdx][i] else mat[i][attrIdx]
                val thr = if (cid == 0) personConf else sheepConf
                if (sc >= thr && sc > bestScore) {
                    bestScore = sc
                    bestCid = cid
                }
            }
            if (bestCid < 0) continue

            val cxBox = if (transposedLayout) mat[0][i] else mat[i][0]
            val cyBox = if (transposedLayout) mat[1][i] else mat[i][1]
            val wBox = if (transposedLayout) mat[2][i] else mat[i][2]
            val hBox = if (transposedLayout) mat[3][i] else mat[i][3]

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
                    footXNorm = cxN,
                    footYNorm = y2 / origH
                )
            )
        }

        val finalList = ArrayList<OnDeviceDetection>()
        for ((_, list) in candidatesByClass) {
            if (list.isEmpty()) continue
            val nmsKept = applyNms(list, iouThreshold)
            finalList.addAll(suppressNested(nmsKept, containmentThr = 0.65f))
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

    private fun suppressNested(dets: List<OnDeviceDetection>, containmentThr: Float): List<OnDeviceDetection> {
        val sorted = dets.sortedByDescending { it.confidence }
        val kept = ArrayList<OnDeviceDetection>()
        for (cand in sorted) {
            val areaC = max(1f, (cand.right - cand.left) * (cand.bottom - cand.top))
            var sup = false
            var replaceIdx = -1
            for (i in kept.indices) {
                val prev = kept[i]
                val ix1 = max(cand.left, prev.left)
                val iy1 = max(cand.top, prev.top)
                val ix2 = min(cand.right, prev.right)
                val iy2 = min(cand.bottom, prev.bottom)
                if (ix2 > ix1 && iy2 > iy1) {
                    val inter = (ix2 - ix1) * (iy2 - iy1)
                    val areaP = max(1f, (prev.right - prev.left) * (prev.bottom - prev.top))
                    if (inter / areaC >= containmentThr) {
                        sup = true
                        break
                    }
                    if (inter / areaP >= containmentThr && cand.confidence >= 0.35f) {
                        replaceIdx = i
                        break
                    }
                }
            }
            if (!sup) {
                if (replaceIdx >= 0) kept[replaceIdx] = cand else kept.add(cand)
            }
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
