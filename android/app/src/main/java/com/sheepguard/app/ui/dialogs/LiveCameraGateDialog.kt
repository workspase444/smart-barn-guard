package com.sheepguard.app.ui.dialogs

import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.sheepguard.app.ai.ByteGateTracker
import com.sheepguard.app.data.NormPoint
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.BarnCard
import com.sheepguard.app.ui.components.StatusBadgeChip
import com.sheepguard.app.ui.components.formatDurationSec
import com.sheepguard.app.ui.theme.LocalBarnColors
import com.sheepguard.app.ui.theme.tabular
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

private enum class LiveDragHandle { NONE, START, END, CENTER }

private data class LiveOverlayBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val entered: Boolean
)

@Composable
fun LiveCameraGateDialog(
    vm: MainViewModel,
    onDismiss: () -> Unit
) {
    val c = LocalBarnColors.current
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    var startPt by remember { mutableStateOf(NormPoint(0.10f, 0.62f)) }
    var endPt by remember { mutableStateOf(NormPoint(0.95f, 0.62f)) }
    var inDirection by remember { mutableStateOf("right_to_left") }
    var oneWay by remember { mutableStateOf(true) }
    var voiceEnabled by remember { mutableStateOf(true) }
    var activeHandle by remember { mutableStateOf(LiveDragHandle.NONE) }
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }

    var sheepIn by remember { mutableIntStateOf(0) }
    var sheepOut by remember { mutableIntStateOf(0) }
    var elapsedSec by remember { mutableIntStateOf(0) }
    var overlayBoxes by remember { mutableStateOf<List<LiveOverlayBox>>(emptyList()) }

    val tracker = remember { ByteGateTracker(maxMissed = 18) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    val toneGen = remember {
        runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85) }.getOrNull()
    }
    var ttsReady by remember { mutableStateOf(false) }
    val tts = remember {
        var inst: TextToSpeech? = null
        inst = TextToSpeech(ctx) { status ->
            if (status == TextToSpeech.SUCCESS) {
                runCatching { inst?.language = Locale("ar") }
                ttsReady = true
            }
        }
        inst
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L)
            elapsedSec += 1
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { cameraProviderRef?.unbindAll() }
            runCatching { executor.shutdownNow() }
            runCatching { toneGen?.release() }
            runCatching {
                tts.stop()
                tts.shutdown()
            }
        }
    }

    val netEntered = max(0, sheepIn - sheepOut)
    val startState by rememberUpdatedState(startPt)
    val endState by rememberUpdatedState(endPt)
    val dirState by rememberUpdatedState(inDirection)
    val oneWayState by rememberUpdatedState(oneWay)
    val voiceState by rememberUpdatedState(voiceEnabled)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BarnCard(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .padding(horizontal = 14.dp),
            containerColor = c.card,
            borderColor = c.primary
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("العدّ المباشر بالكاميرا", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = c.textPrimary)
                    Text("وجّه الكاميرا لبوابة الزريبة — يبدأ العدّ تلقائياً", fontSize = 11.sp, color = c.textMuted)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { voiceEnabled = !voiceEnabled }) {
                        Icon(
                            imageVector = if (voiceEnabled) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                            contentDescription = "صوت العدّ",
                            tint = if (voiceEnabled) c.primary else c.textMuted
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "إغلاق", tint = c.textPrimary)
                    }
                }
            }

            // Live CameraX Preview + Yellow Draggable Gate Line + Tracked Boxes
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black)
                    .onSizeChanged { boxSize = it }
                    .pointerInput(boxSize) {
                        val hitRadiusPx = with(density) { 36.dp.toPx() }
                        detectDragGestures(
                            onDragStart = { offset ->
                                if (boxSize.width <= 1 || boxSize.height <= 1) return@detectDragGestures
                                val w = boxSize.width.toFloat()
                                val h = boxSize.height.toFloat()
                                val p1 = Offset(startState.x * w, startState.y * h)
                                val p2 = Offset(endState.x * w, endState.y * h)
                                val mid = Offset((p1.x + p2.x) * 0.5f, (p1.y + p2.y) * 0.5f)
                                val d1 = hypot(offset.x - p1.x, offset.y - p1.y)
                                val d2 = hypot(offset.x - p2.x, offset.y - p2.y)
                                val dMid = hypot(offset.x - mid.x, offset.y - mid.y)
                                activeHandle = when {
                                    d1 <= d2 && d1 <= dMid && d1 <= hitRadiusPx -> LiveDragHandle.START
                                    d2 <= d1 && d2 <= dMid && d2 <= hitRadiusPx -> LiveDragHandle.END
                                    else -> LiveDragHandle.CENTER
                                }
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                if (boxSize.width <= 1 || boxSize.height <= 1) return@detectDragGestures
                                val dx = dragAmount.x / boxSize.width.toFloat()
                                val dy = dragAmount.y / boxSize.height.toFloat()
                                when (activeHandle) {
                                    LiveDragHandle.START -> {
                                        startPt = NormPoint(
                                            (startPt.x + dx).coerceIn(0.02f, 0.98f),
                                            (startPt.y + dy).coerceIn(0.05f, 0.95f)
                                        )
                                    }
                                    LiveDragHandle.END -> {
                                        endPt = NormPoint(
                                            (endPt.x + dx).coerceIn(0.02f, 0.98f),
                                            (endPt.y + dy).coerceIn(0.05f, 0.95f)
                                        )
                                    }
                                    LiveDragHandle.CENTER, LiveDragHandle.NONE -> {
                                        val minDy = maxOf(0.05f - startPt.y, 0.05f - endPt.y)
                                        val maxDy = minOf(0.95f - startPt.y, 0.95f - endPt.y)
                                        val sDy = dy.coerceIn(minDy, maxDy)
                                        val minDx = maxOf(0.02f - startPt.x, 0.02f - endPt.x)
                                        val maxDx = minOf(0.98f - startPt.x, 0.98f - endPt.x)
                                        val sDx = dx.coerceIn(minDx, maxDx)
                                        startPt = NormPoint(startPt.x + sDx, startPt.y + sDy)
                                        endPt = NormPoint(endPt.x + sDx, endPt.y + sDy)
                                    }
                                }
                            },
                            onDragEnd = { activeHandle = LiveDragHandle.NONE },
                            onDragCancel = { activeHandle = LiveDragHandle.NONE }
                        )
                    }
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        val previewView = PreviewView(context).apply {
                            keepScreenOn = true
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                        }
                        val future = ProcessCameraProvider.getInstance(context)
                        future.addListener({
                            runCatching {
                                val provider = future.get()
                                cameraProviderRef = provider
                                val preview = Preview.Builder().build().also {
                                    it.surfaceProvider = previewView.surfaceProvider
                                }
                                val resSel = ResolutionSelector.Builder()
                                    .setResolutionStrategy(
                                        ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                                    )
                                    .build()
                                val analysis = ImageAnalysis.Builder()
                                    .setResolutionSelector(resSel)
                                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                                    .also { ia ->
                                        ia.setAnalyzer(executor) { imageProxy ->
                                            try {
                                                val raw = imageProxy.toBitmap()
                                                val rot = imageProxy.imageInfo.rotationDegrees
                                                val oriented: Bitmap = if (rot != 0) {
                                                    val m = Matrix().apply { postRotate(rot.toFloat()) }
                                                    Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { raw.recycle() }
                                                } else raw

                                                val bw = oriented.width.coerceAtLeast(1).toFloat()
                                                val bh = oriented.height.coerceAtLeast(1).toFloat()
                                                val dets = vm.detectLiveGateFrame(oriented)
                                                oriented.recycle()

                                                val stepRes = synchronized(tracker) {
                                                    tracker.update(dets, startState, endState, dirState, oneWayState)
                                                }
                                                val mapped = stepRes.activeTracks.map { trk ->
                                                    LiveOverlayBox(
                                                        left = (trk.left / bw).coerceIn(0f, 1f),
                                                        top = (trk.top / bh).coerceIn(0f, 1f),
                                                        right = (trk.right / bw).coerceIn(0f, 1f),
                                                        bottom = (trk.bottom / bh).coerceIn(0f, 1f),
                                                        entered = trk.hasEntered
                                                    )
                                                }
                                                ContextCompat.getMainExecutor(context).execute {
                                                    overlayBoxes = mapped
                                                    if (stepRes.newIn > 0 || stepRes.newOut > 0) {
                                                        sheepIn += stepRes.newIn
                                                        sheepOut += stepRes.newOut
                                                        val updatedNet = max(0, sheepIn - sheepOut)
                                                        if (voiceState) {
                                                            runCatching { toneGen?.startTone(ToneGenerator.TONE_PROP_BEEP, 90) }
                                                            if (ttsReady && (updatedNet <= 5 || updatedNet % 5 == 0)) {
                                                                runCatching {
                                                                    tts.speak("$updatedNet", TextToSpeech.QUEUE_FLUSH, null, "cnt_$updatedNet")
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            } catch (_: Throwable) {
                                            } finally {
                                                imageProxy.close()
                                            }
                                        }
                                    }
                                provider.unbindAll()
                                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                            }
                        }, ContextCompat.getMainExecutor(context))
                        previewView
                    }
                )

                // Bounding boxes + gate line overlay
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    for (b in overlayBoxes) {
                        val col = if (b.entered) Color(0xFFFACC15) else Color(0xFF22C55E)
                        drawRect(
                            color = col,
                            topLeft = Offset(b.left * w, b.top * h),
                            size = androidx.compose.ui.geometry.Size((b.right - b.left) * w, (b.bottom - b.top) * h),
                            style = Stroke(width = 3.dp.toPx())
                        )
                    }
                    val p1 = Offset(startPt.x * w, startPt.y * h)
                    val p2 = Offset(endPt.x * w, endPt.y * h)
                    drawLine(Color(0xFFFACC15), start = p1, end = p2, strokeWidth = 4.dp.toPx())
                    drawCircle(Color(0x88FACC15), radius = 16.dp.toPx(), center = p1)
                    drawCircle(Color(0xFFFACC15), radius = 8.dp.toPx(), center = p1)
                    drawCircle(Color(0x88FACC15), radius = 16.dp.toPx(), center = p2)
                    drawCircle(Color(0xFFFACC15), radius = 8.dp.toPx(), center = p2)

                    val mx = (p1.x + p2.x) * 0.5f
                    val my = (p1.y + p2.y) * 0.5f
                    val isVertical = abs(p2.y - p1.y) >= abs(p2.x - p1.x)
                    val sign = if (inDirection == "left_to_right") 1f else -1f
                    val tip = if (isVertical) Offset(mx + sign * 28.dp.toPx(), my) else Offset(mx, my + sign * 28.dp.toPx())
                    drawLine(Color(0xFF22C55E), start = Offset(mx, my), end = tip, strokeWidth = 4.dp.toPx())
                    drawCircle(Color(0xFF22C55E), radius = 6.dp.toPx(), center = tip)
                }

                // Live Floating HUD
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(12.dp)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusBadgeChip(
                        text = "الداخل: $netEntered خروف",
                        tint = Color(0xCC09111E),
                        ink = Color(0xFF22C55E)
                    )
                    StatusBadgeChip(
                        text = formatDurationSec(elapsedSec),
                        tint = Color(0xCC09111E),
                        ink = Color.White
                    )
                }
            }

            // Direction & One-way Quick Controls
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { inDirection = if (inDirection == "right_to_left") "left_to_right" else "right_to_left" },
                    modifier = Modifier.weight(1.2f).defaultMinSize(minHeight = 46.dp)
                ) {
                    Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    val isV = abs(endPt.y - startPt.y) > abs(endPt.x - startPt.x)
                    val lbl = when {
                        isV && inDirection == "left_to_right" -> "يسار ➔ يمين"
                        isV -> "يمين ➔ يسار"
                        inDirection == "left_to_right" -> "أعلى ➔ أسفل"
                        else -> "أسفل ➔ أعلى"
                    }
                    Text(lbl, fontSize = 11.sp, maxLines = 1)
                }
                FilterChip(
                    selected = oneWay,
                    onClick = { oneWay = !oneWay },
                    label = { Text(if (oneWay) "اتجاه واحد" else "دخول وخروج", fontSize = 11.sp) }
                )
                IconButton(
                    onClick = {
                        synchronized(tracker) { tracker.reset() }
                        sheepIn = 0
                        sheepOut = 0
                        elapsedSec = 0
                    },
                    modifier = Modifier.size(46.dp)
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = "تصفير العدّ", tint = c.textMuted)
                }
            }

            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.saveLiveCameraGateResult(sheepIn, sheepOut, elapsedSec)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = c.primary, contentColor = c.onPrimary)
            ) {
                Text(
                    "إنهاء وحفظ العدد ($netEntered خروف)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    style = LocalTextStyle.current.tabular()
                )
            }
        }
    }
}
