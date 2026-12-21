package com.sheepguard.app.ui.dialogs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sheepguard.app.data.NormPoint
import com.sheepguard.app.data.PendingGateVideo
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.BarnCard
import com.sheepguard.app.ui.components.formatDurationSec
import com.sheepguard.app.ui.theme.LocalBarnColors
import com.sheepguard.app.ui.theme.tabular
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class DragHandle { NONE, START, END, CENTER }

@Composable
fun GateLineEditorDialog(
    pending: PendingGateVideo,
    vm: MainViewModel
) {
    val c = LocalBarnColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var startPt by remember(pending.uri) { mutableStateOf(NormPoint(0.10f, 0.62f)) }
    var endPt by remember(pending.uri) { mutableStateOf(NormPoint(0.95f, 0.62f)) }
    var tapStage by remember(pending.uri) { mutableIntStateOf(0) }
    var activeHandle by remember(pending.uri) { mutableStateOf(DragHandle.NONE) }
    var inDirection by remember(pending.uri) { mutableStateOf("right_to_left") }
    var oneWay by remember(pending.uri) { mutableStateOf(true) }
    var highAccuracy by remember(pending.uri) { mutableStateOf(true) }
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }
    var scrubMs by remember(pending.uri) { mutableLongStateOf(minOf(1000L, pending.durationMs)) }

    val isVerticalGate = abs(endPt.y - startPt.y) > abs(endPt.x - startPt.x)
    val directionLabel = when {
        isVerticalGate && inDirection == "left_to_right" -> "الدخول: يسار ➔ يمين"
        isVerticalGate -> "الدخول: يمين ➔ يسار"
        inDirection == "left_to_right" -> "الدخول: أعلى ➔ أسفل"
        else -> "الدخول: أسفل ➔ أعلى"
    }

    Dialog(
        onDismissRequest = { vm.dismissPendingGateVideo() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BarnCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            containerColor = c.card,
            borderColor = c.sky
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "تحديد خط الباب على الفيديو",
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = c.textPrimary
                    )
                    Surface(color = c.sky.copy(alpha = 0.14f), shape = RoundedCornerShape(8.dp)) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.TouchApp, contentDescription = null, tint = c.sky, modifier = Modifier.size(14.dp))
                            Text("اسحب بالإصبع", fontSize = 11.sp, color = c.sky, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Text(
                    "اسحب طرفي الخط الأصفر أو منتصفه فوق البوابة، والسهم الأخضر يحدد اتجاه الدخول.",
                    fontSize = 12.sp,
                    color = c.textMuted
                )

                // Direct 1:1 Drag & Tap Video Preview Box
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(275.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .then(
                                if (pending.aspectRatio < 1f) {
                                    Modifier.fillMaxHeight().aspectRatio(pending.aspectRatio, matchHeightConstraintsFirst = true)
                                } else {
                                    Modifier.fillMaxWidth().aspectRatio(pending.aspectRatio)
                                }
                            )
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black)
                            .onSizeChanged { boxSize = it }
                            .pointerInput(boxSize) {
                                val hitRadiusPx = with(density) { 36.dp.toPx() }
                                detectDragGestures(
                                    onDragStart = { offset ->
                                        if (boxSize.width <= 1 || boxSize.height <= 1) return@detectDragGestures
                                        val w = boxSize.width.toFloat()
                                        val h = boxSize.height.toFloat()
                                        val p1 = Offset(startPt.x * w, startPt.y * h)
                                        val p2 = Offset(endPt.x * w, endPt.y * h)
                                        val mid = Offset((p1.x + p2.x) * 0.5f, (p1.y + p2.y) * 0.5f)

                                        val d1 = hypot(offset.x - p1.x, offset.y - p1.y)
                                        val d2 = hypot(offset.x - p2.x, offset.y - p2.y)
                                        val dMid = hypot(offset.x - mid.x, offset.y - mid.y)
                                        activeHandle = when {
                                            d1 <= d2 && d1 <= dMid && d1 <= hitRadiusPx -> DragHandle.START
                                            d2 <= d1 && d2 <= dMid && d2 <= hitRadiusPx -> DragHandle.END
                                            else -> DragHandle.CENTER
                                        }
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        if (boxSize.width <= 1 || boxSize.height <= 1) return@detectDragGestures
                                        val dx = dragAmount.x / boxSize.width.toFloat()
                                        val dy = dragAmount.y / boxSize.height.toFloat()
                                        when (activeHandle) {
                                            DragHandle.START -> {
                                                startPt = NormPoint(
                                                    (startPt.x + dx).coerceIn(0.02f, 0.98f),
                                                    (startPt.y + dy).coerceIn(0.05f, 0.95f)
                                                )
                                            }
                                            DragHandle.END -> {
                                                endPt = NormPoint(
                                                    (endPt.x + dx).coerceIn(0.02f, 0.98f),
                                                    (endPt.y + dy).coerceIn(0.05f, 0.95f)
                                                )
                                            }
                                            DragHandle.CENTER, DragHandle.NONE -> {
                                                // Shared delta clamping preserves exact tilt/angle of diagonal lines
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
                                    onDragEnd = { activeHandle = DragHandle.NONE },
                                    onDragCancel = { activeHandle = DragHandle.NONE }
                                )
                            }
                            .pointerInput(boxSize) {
                                detectTapGestures { offset ->
                                    if (boxSize.width <= 1 || boxSize.height <= 1) return@detectTapGestures
                                    val nx = (offset.x / boxSize.width.toFloat()).coerceIn(0.02f, 0.98f)
                                    val ny = (offset.y / boxSize.height.toFloat()).coerceIn(0.05f, 0.95f)
                                    val pt = NormPoint(nx, ny)
                                    if (tapStage == 0) {
                                        startPt = pt
                                        endPt = NormPoint(if (nx < 0.5f) 0.95f else 0.05f, ny)
                                        tapStage = 1
                                    } else {
                                        endPt = pt
                                        tapStage = 0
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        pending.preview?.let { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "معاينة الفيديو",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.FillBounds
                            )
                        }
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val w = size.width
                            val h = size.height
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
                            val tip = if (isVertical) Offset(mx + sign * 30.dp.toPx(), my) else Offset(mx, my + sign * 30.dp.toPx())
                            drawLine(Color(0xFF22C55E), start = Offset(mx, my), end = tip, strokeWidth = 4.dp.toPx())
                            drawCircle(Color(0xFF22C55E), radius = 6.5.dp.toPx(), center = tip)
                            drawCircle(Color.White, radius = 4.dp.toPx(), center = Offset(mx, my))
                        }
                    }
                }

                // Video Time Scrubber
                if (pending.durationMs > 1500L) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("معاينة ثانية من الفيديو", fontSize = 12.sp, color = c.textMuted)
                        Text(
                            "${formatDurationSec((scrubMs / 1000L).toInt())} / ${formatDurationSec((pending.durationMs / 1000L).toInt())}",
                            fontSize = 12.sp,
                            color = c.sky,
                            fontWeight = FontWeight.Bold,
                            style = LocalTextStyle.current.tabular()
                        )
                    }
                    Slider(
                        value = scrubMs.toFloat().coerceIn(0f, pending.durationMs.toFloat()),
                        onValueChange = { scrubMs = it.toLong() },
                        onValueChangeFinished = { vm.updatePendingGatePreviewAt(scrubMs) },
                        valueRange = 0f..pending.durationMs.toFloat().coerceAtLeast(1000f)
                    )
                }

                val midY = ((startPt.y + endPt.y) * 0.5f).coerceIn(0.10f, 0.92f)
                Text(
                    "مكان الخط عمودياً: ${(midY * 100).roundToInt()}%",
                    fontSize = 12.sp,
                    color = c.primary,
                    fontWeight = FontWeight.SemiBold,
                    style = LocalTextStyle.current.tabular()
                )
                Slider(
                    value = midY,
                    onValueChange = { y ->
                        // Shift vertically while preserving custom x-endpoints and tilt
                        val dy = y - midY
                        val minDy = maxOf(0.05f - startPt.y, 0.05f - endPt.y)
                        val maxDy = minOf(0.95f - startPt.y, 0.95f - endPt.y)
                        val sDy = dy.coerceIn(minDy, maxDy)
                        startPt = startPt.copy(y = startPt.y + sDy)
                        endPt = endPt.copy(y = endPt.y + sDy)
                        tapStage = 0
                    },
                    valueRange = 0.10f..0.92f
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            inDirection = if (inDirection == "right_to_left") "left_to_right" else "right_to_left"
                        },
                        modifier = Modifier.weight(1.25f).defaultMinSize(minHeight = 46.dp)
                    ) {
                        Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(directionLabel, fontSize = 11.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            startPt = NormPoint(0.10f, 0.62f)
                            endPt = NormPoint(0.95f, 0.62f)
                            inDirection = "right_to_left"
                            tapStage = 0
                        },
                        modifier = Modifier.weight(0.75f).defaultMinSize(minHeight = 46.dp)
                    ) {
                        Text("افتراضي", fontSize = 12.sp)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("دخول فقط (اتجاه واحد)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.textPrimary)
                        Text("يمنع نقصان العدّ عند تردد الغنم أو انكشاف أرجلها", fontSize = 11.sp, color = c.textMuted)
                    }
                    Switch(checked = oneWay, onCheckedChange = { oneWay = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("فحص كل الإطارات (دقة قصوى)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.textPrimary)
                        Text("تتبّع أدق للغنم السريع — أوقفها للهواتف الأقدم لتسريع العدّ مرتين", fontSize = 11.sp, color = c.textMuted)
                    }
                    Switch(checked = highAccuracy, onCheckedChange = { highAccuracy = it })
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { vm.dismissPendingGateVideo() },
                        modifier = Modifier.weight(0.7f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            vm.submitPendingGateVideo(startPt, endPt, inDirection, oneWay, highAccuracy)
                        },
                        modifier = Modifier.weight(1.3f).defaultMinSize(minHeight = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = c.primary, contentColor = c.onPrimary)
                    ) {
                        Text("ابدأ حساب الداخلين", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
