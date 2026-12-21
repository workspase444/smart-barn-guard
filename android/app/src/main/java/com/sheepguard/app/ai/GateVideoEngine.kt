package com.sheepguard.app.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import com.sheepguard.app.data.NormPoint
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class TrackedSheep(
    val trackId: Int,
    var left: Float,
    var top: Float,
    var right: Float,
    var bottom: Float,
    var cxNorm: Float,
    var cyNorm: Float,
    var footYNorm: Float,
    var gateYNorm: Float,
    var prevCxNorm: Float? = null,
    var prevCyNorm: Float? = null,
    var prevGateYNorm: Float? = null,
    var vxNorm: Float = 0f,
    var vyNorm: Float = 0f,
    var confidence: Float = 0f,
    var confirmedSide: Int? = null,
    var hasEntered: Boolean = false,
    var missedFrames: Int = 0
)

class ByteGateTracker(private val maxMissed: Int = 24) {
    private var nextId = 1
    private val tracks = LinkedHashMap<Int, TrackedSheep>()

    data class FrameStepResult(
        val activeTracks: List<TrackedSheep>,
        val newIn: Int,
        val newOut: Int
    )

    fun reset() {
        nextId = 1
        tracks.clear()
    }

    fun update(
        detections: List<OnDeviceDetection>,
        gateStart: NormPoint,
        gateEnd: NormPoint,
        inDirection: String,
        oneWay: Boolean
    ): FrameStepResult {
        val matchedDet = HashSet<Int>()
        val matchedTrk = HashSet<Int>()

        fun associateStage(indices: List<Int>, minIou: Float, maxDist: Float) {
            data class MatchCand(val score: Float, val tid: Int, val di: Int)
            val pairs = ArrayList<MatchCand>()
            for ((tid, trk) in tracks) {
                if (tid in matchedTrk) continue
                val trkArea = max(1f, (trk.right - trk.left) * (trk.bottom - trk.top))
                val lookahead = min(4, trk.missedFrames + 1).toFloat()
                val predCx = trk.cxNorm + trk.vxNorm * lookahead
                val predCy = trk.cyNorm + trk.vyNorm * lookahead

                for (di in indices) {
                    if (di in matchedDet) continue
                    val det = detections[di]
                    if (det.classId != 18) continue
                    val detArea = max(1f, (det.right - det.left) * (det.bottom - det.top))
                    val areaRatio = detArea / trkArea
                    val iouVal = iou(trk, det)
                    val rawDist = hypot(det.cxNorm - trk.cxNorm, det.cyNorm - trk.cyNorm)
                    val predDist = hypot(det.cxNorm - predCx, det.cyNorm - predCy)
                    val dist = if (trk.missedFrames > 0) predDist else min(rawDist, predDist)
                    if (iouVal >= minIou || (dist <= maxDist && areaRatio in 0.35f..2.85f)) {
                        pairs.add(MatchCand(iouVal + max(0f, maxDist - dist), tid, di))
                    }
                }
            }
            pairs.sortByDescending { it.score }
            for (p in pairs) {
                if (p.tid in matchedTrk || p.di in matchedDet) continue
                matchedTrk.add(p.tid)
                matchedDet.add(p.di)
                val det = detections[p.di]
                val trk = tracks[p.tid] ?: continue
                trk.prevCxNorm = trk.cxNorm
                trk.prevCyNorm = trk.cyNorm
                trk.prevGateYNorm = trk.gateYNorm
                val steps = max(1, trk.missedFrames + 1).toFloat()
                val instVx = ((det.cxNorm - trk.cxNorm) / steps).coerceIn(-0.20f, 0.20f)
                val instVy = ((det.cyNorm - trk.cyNorm) / steps).coerceIn(-0.20f, 0.20f)
                trk.vxNorm = 0.65f * instVx + 0.35f * trk.vxNorm
                trk.vyNorm = 0.65f * instVy + 0.35f * trk.vyNorm
                trk.left = det.left
                trk.top = det.top
                trk.right = det.right
                trk.bottom = det.bottom
                trk.cxNorm = det.cxNorm
                trk.cyNorm = det.cyNorm
                trk.footYNorm = det.footYNorm
                trk.gateYNorm = max(0f, det.cyNorm - 0.44f * max(0f, det.footYNorm - det.cyNorm))
                trk.confidence = det.confidence
                trk.missedFrames = 0
            }
        }

        // True ByteTrack: Stage 1 high conf >= 0.30, Stage 2 occluded recovery < 0.30
        val highIdx = detections.indices.filter { detections[it].confidence >= 0.30f }
        val lowIdx = detections.indices.filter { detections[it].confidence < 0.30f }
        associateStage(highIdx, minIou = 0.14f, maxDist = 0.22f)
        if (lowIdx.isNotEmpty()) {
            associateStage(lowIdx, minIou = 0.18f, maxDist = 0.15f)
        }

        val toRemove = ArrayList<Int>()
        for ((tid, trk) in tracks) {
            if (tid !in matchedTrk) {
                trk.missedFrames += 1
                if (trk.missedFrames > maxMissed) toRemove.add(tid)
            }
        }
        toRemove.forEach { tracks.remove(it) }

        // Only spawn new tracks from confident detections (never ghost low-conf detections)
        for (di in highIdx) {
            if (di in matchedDet) continue
            val det = detections[di]
            if (det.classId != 18) continue
            val tid = nextId++
            tracks[tid] = TrackedSheep(
                trackId = tid,
                left = det.left,
                top = det.top,
                right = det.right,
                bottom = det.bottom,
                cxNorm = det.cxNorm,
                cyNorm = det.cyNorm,
                footYNorm = det.footYNorm,
                gateYNorm = max(0f, det.cyNorm - 0.44f * max(0f, det.footYNorm - det.cyNorm)),
                confidence = det.confidence
            )
        }

        val active = tracks.values.filter { it.missedFrames == 0 }
        val isHorizontal = abs(gateEnd.x - gateStart.x) >= abs(gateEnd.y - gateStart.y)
        var newIn = 0
        var newOut = 0

        for (trk in active) {
            val curY = if (isHorizontal) trk.gateYNorm else trk.cyNorm
            val prevY = if (isHorizontal) trk.prevGateYNorm else trk.prevCyNorm
            val side = gateSide(trk.cxNorm, curY, gateStart, gateEnd, deadband = 0.025f)
            var dir: Int? = null
            if (side != null) {
                val prevSide = trk.confirmedSide
                if (prevSide == null) {
                    val pcx = trk.prevCxNorm
                    if (pcx != null && prevY != null) {
                        dir = segmentsCross(pcx, prevY, trk.cxNorm, curY, gateStart, gateEnd)
                    }
                    trk.confirmedSide = side
                } else if (prevSide != side) {
                    dir = if (prevSide == -1 && side == 1) 1 else -1
                    trk.confirmedSide = side
                }
            }

            if (dir != null) {
                val isIn = (dir == 1 && inDirection == "left_to_right") ||
                    (dir == -1 && inDirection == "right_to_left")
                if (isIn) {
                    if (!(oneWay && trk.hasEntered)) {
                        newIn += 1
                        trk.hasEntered = true
                    }
                } else if (!oneWay) {
                    newOut += 1
                }
            }
        }
        return FrameStepResult(activeTracks = active, newIn = newIn, newOut = newOut)
    }

    private fun iou(t: TrackedSheep, d: OnDeviceDetection): Float {
        val ix1 = max(t.left, d.left)
        val iy1 = max(t.top, d.top)
        val ix2 = min(t.right, d.right)
        val iy2 = min(t.bottom, d.bottom)
        val inter = max(0f, ix2 - ix1) * max(0f, iy2 - iy1)
        if (inter <= 0f) return 0f
        val areaA = max(1f, (t.right - t.left) * (t.bottom - t.top))
        val areaB = max(1f, (d.right - d.left) * (d.bottom - d.top))
        return inter / (areaA + areaB - inter)
    }

    private fun gateSide(
        px: Float,
        py: Float,
        a: NormPoint,
        b: NormPoint,
        deadband: Float
    ): Int? {
        var ax = a.x; var ay = a.y; var bx = b.x; var by = b.y
        var dx = bx - ax; var dy = by - ay
        val segLenSq = dx * dx + dy * dy
        if (segLenSq < 1e-9f) return null
        val segLen = sqrt(segLenSq)
        val isVertical = abs(dy) >= abs(dx)
        if (isVertical) {
            if (ay > by) { ax = b.x; ay = b.y; bx = a.x; by = a.y; dx = -dx; dy = -dy }
        } else {
            if (ax > bx) { ax = b.x; ay = b.y; bx = a.x; by = a.y; dx = -dx; dy = -dy }
        }
        val proj = ((px - ax) * dx + (py - ay) * dy) / segLenSq
        if (proj < -0.12f || proj > 1.12f) return null
        val signedDist = (dx * (py - ay) - dy * (px - ax)) / segLen
        if (abs(signedDist) < deadband) return null
        return if (isVertical) {
            if (signedDist > 0f) -1 else 1
        } else {
            if (signedDist < 0f) -1 else 1
        }
    }

    private fun segmentsCross(
        p1x: Float, p1y: Float, p2x: Float, p2y: Float,
        a: NormPoint, b: NormPoint
    ): Int? {
        var ax = a.x; var ay = a.y; var bx = b.x; var by = b.y
        var dx = bx - ax; var dy = by - ay
        val segLenSq = dx * dx + dy * dy
        if (segLenSq < 1e-9f) return null
        val isVertical = abs(dy) >= abs(dx)
        if (isVertical) {
            if (ay > by) { ax = b.x; ay = b.y; bx = a.x; by = a.y; dx = -dx; dy = -dy }
        } else {
            if (ax > bx) { ax = b.x; ay = b.y; bx = a.x; by = a.y; dx = -dx; dy = -dy }
        }
        fun side(px: Float, py: Float): Float = dx * (py - ay) - dy * (px - ax)
        val s1 = side(p1x, p1y)
        val s2 = side(p2x, p2y)
        if (s1 == 0f || s2 == 0f || (s1 > 0f) == (s2 > 0f)) return null
        val tCross = abs(s1) / (abs(s1) + abs(s2) + 1e-12f)
        val ix = p1x + tCross * (p2x - p1x)
        val iy = p1y + tCross * (p2y - p1y)
        val proj = ((ix - ax) * dx + (iy - ay) * dy) / segLenSq
        if (proj !in -0.05f..1.05f) return null
        return if (isVertical) {
            if (s1 > 0f && s2 < 0f) 1 else -1
        } else {
            if (s1 < 0f && s2 > 0f) 1 else -1
        }
    }
}

object OnDeviceGateProcessor {
    data class RunResult(
        val jobId: String,
        val framesDone: Int,
        val framesTotal: Int,
        val sheepIn: Int,
        val sheepOut: Int,
        val netEntered: Int,
        val elapsedSec: Double,
        val replayDir: File
    )

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(250, 204, 21)
        strokeWidth = 5f
        style = Paint.Style.STROKE
    }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 22f
        isFakeBoldText = true
    }
    private val hudBgPaint = Paint().apply {
        color = Color.argb(210, 15, 23, 42)
        style = Paint.Style.FILL
    }
    private val hudTxtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 24f
        isFakeBoldText = true
    }

    fun processVideoUri(
        context: Context,
        detector: OnDeviceDetector,
        uri: Uri,
        gateStart: NormPoint,
        gateEnd: NormPoint,
        inDirection: String,
        oneWay: Boolean,
        highAccuracy: Boolean,
        isCancelled: () -> Boolean = { false },
        onProgress: (framesDone: Int, framesTotal: Int, sheepIn: Int, sheepOut: Int, elapsedSec: Double) -> Unit
    ): RunResult? {
        val tStart = System.nanoTime()
        val jobId = "local_${UUID.randomUUID().toString().take(8)}"
        val replayDir = File(context.cacheDir, "replay_$jobId").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }

        // Cleanup older local replay caches (keep latest 2)
        context.cacheDir.listFiles { f -> f.isDirectory && f.name.startsWith("replay_local_") && f.name != replayDir.name }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(1)
            ?.forEach { it.deleteRecursively() }

        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frameCountMeta = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
            } else 0

            val estFps = if (durationMs > 0 && frameCountMeta > 0) {
                (frameCountMeta * 1000f / durationMs.toFloat()).coerceIn(10f, 60f)
            } else 30f
            val sampleFps = if (highAccuracy) min(estFps, 30f) else 15f
            val maxMissedTimeScaled = max(12, (sampleFps * 0.9f).roundToInt())
            val tracker = ByteGateTracker(maxMissed = maxMissedTimeScaled)

            var sheepIn = 0
            var sheepOut = 0
            var done = 0
            var replayIdx = 0

            val sampleRatio = min(1f, sampleFps / estFps)
            val estSamples = if (frameCountMeta > 0) {
                max(1, (frameCountMeta * sampleRatio).roundToInt())
            } else {
                max(1, ((durationMs / 1000f) * sampleFps).roundToInt())
            }
            val replayStride = max(1, (sampleFps / 12f).roundToInt())

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && frameCountMeta > 0) {
                // Keep batch size small (4) to avoid decoding dozens of full-res Bitmaps into RAM (prevents OOM on older phones)
                val batchSize = 4
                var idx = 0
                var acc = 1.0f
                while (idx < frameCountMeta && !isCancelled()) {
                    val count = min(batchSize, frameCountMeta - idx)
                    val batch = retriever.getFramesAtIndex(idx, count)
                    for (bi in batch.indices) {
                        val bmp = batch[bi]
                        if (isCancelled()) {
                            bmp.recycle()
                            continue
                        }
                        if (acc >= 1.0f) {
                            acc = (acc - 1.0f) + sampleRatio
                            done += 1
                            val dets = detector.detect(bmp, sheepConf = 0.22f, personConf = 0.40f, iouThreshold = 0.60f, targetClasses = intArrayOf(18))
                            val res = tracker.update(dets, gateStart, gateEnd, inDirection, oneWay)
                            sheepIn += res.newIn
                            sheepOut += res.newOut

                            if ((done - 1) % replayStride == 0 || res.newIn > 0 || res.newOut > 0) {
                                saveAnnotatedReplayFrame(bmp, gateStart, gateEnd, oneWay, res, sheepIn, sheepOut, File(replayDir, String.format("f_%05d.jpg", replayIdx++)))
                            }
                            if (done % 5 == 0 || done == 1) {
                                val elapsed = (System.nanoTime() - tStart) / 1_000_000_000.0
                                onProgress(done, estSamples, sheepIn, sheepOut, elapsed)
                            }
                        } else {
                            acc += sampleRatio
                        }
                        bmp.recycle()
                    }
                    idx += count
                }
            } else {
                val stepUs = (1_000_000f / sampleFps).toLong().coerceAtLeast(33_333L)
                val totalUs = durationMs * 1000L
                var curUs = 0L
                while (curUs <= totalUs && !isCancelled()) {
                    val bmp = retriever.getFrameAtTime(curUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    if (bmp != null) {
                        done += 1
                        val dets = detector.detect(bmp, sheepConf = 0.22f, personConf = 0.40f, iouThreshold = 0.60f, targetClasses = intArrayOf(18))
                        val res = tracker.update(dets, gateStart, gateEnd, inDirection, oneWay)
                        sheepIn += res.newIn
                        sheepOut += res.newOut
                        if ((done - 1) % replayStride == 0 || res.newIn > 0 || res.newOut > 0) {
                            saveAnnotatedReplayFrame(bmp, gateStart, gateEnd, oneWay, res, sheepIn, sheepOut, File(replayDir, String.format("f_%05d.jpg", replayIdx++)))
                        }
                        bmp.recycle()
                        if (done % 5 == 0 || done == 1) {
                            val elapsed = (System.nanoTime() - tStart) / 1_000_000_000.0
                            onProgress(done, estSamples, sheepIn, sheepOut, elapsed)
                        }
                    }
                    curUs += stepUs
                }
            }

            if (isCancelled()) {
                replayDir.deleteRecursively()
                return null
            }
            val totalElapsed = (System.nanoTime() - tStart) / 1_000_000_000.0
            onProgress(done, max(done, estSamples), sheepIn, sheepOut, totalElapsed)
            RunResult(
                jobId = jobId,
                framesDone = done,
                framesTotal = max(done, estSamples),
                sheepIn = sheepIn,
                sheepOut = sheepOut,
                netEntered = max(0, sheepIn - sheepOut),
                elapsedSec = (totalElapsed * 10.0).roundToInt() / 10.0,
                replayDir = replayDir
            )
        } catch (t: Throwable) {
            Log.e("GateVideoEngine", "Video processing error: ${t.message}", t)
            replayDir.deleteRecursively()
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun saveAnnotatedReplayFrame(
        src: Bitmap,
        gateStart: NormPoint,
        gateEnd: NormPoint,
        oneWay: Boolean,
        res: ByteGateTracker.FrameStepResult,
        sheepIn: Int,
        sheepOut: Int,
        outFile: File
    ) {
        val targetW = min(540, src.width).coerceAtLeast(1)
        val scale = targetW.toFloat() / src.width.toFloat()
        val targetH = (src.height * scale).roundToInt().coerceAtLeast(1)
        val vis = Bitmap.createScaledBitmap(src, targetW, targetH, true)
        val canvas = Canvas(vis)

        canvas.drawLine(gateStart.x * targetW, gateStart.y * targetH, gateEnd.x * targetW, gateEnd.y * targetH, linePaint)

        val isHoriz = abs(gateEnd.x - gateStart.x) >= abs(gateEnd.y - gateStart.y)
        for (trk in res.activeTracks) {
            val col = if (trk.hasEntered) Color.rgb(250, 204, 21) else Color.rgb(34, 197, 94)
            boxPaint.color = col
            dotPaint.color = col
            textPaint.color = col
            val l = trk.left * scale
            val t = trk.top * scale
            val r = trk.right * scale
            val b = trk.bottom * scale
            canvas.drawRect(RectF(l, t, r, b), boxPaint)
            val px = trk.cxNorm * targetW
            val py = (if (isHoriz) trk.gateYNorm else trk.cyNorm) * targetH
            canvas.drawCircle(px, py, 6f, dotPaint)
            canvas.drawText("#${trk.trackId}", l, max(24f, t - 6f), textPaint)
        }

        canvas.drawRect(0f, 0f, targetW.toFloat(), 44f, hudBgPaint)
        val net = max(0, sheepIn - sheepOut)
        val label = if (oneWay) "IN: $sheepIn  |  NET: $net" else "IN: $sheepIn  OUT: $sheepOut  NET: $net"
        canvas.drawText(label, 14f, 30f, hudTxtPaint)

        outFile.outputStream().use { vis.compress(Bitmap.CompressFormat.JPEG, 78, it) }
        vis.recycle()
    }
}
