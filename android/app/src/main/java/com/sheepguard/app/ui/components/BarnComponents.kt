package com.sheepguard.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import java.text.SimpleDateFormat
import java.util.Date
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sheepguard.app.data.FlockHistoryEntry
import com.sheepguard.app.ui.theme.BarnMotion
import com.sheepguard.app.ui.theme.LocalBarnColors
import com.sheepguard.app.ui.theme.LocalReducedMotion
import com.sheepguard.app.ui.theme.tabular
import java.util.Locale

@Composable
fun BarnCard(
    modifier: Modifier = Modifier,
    containerColor: Color = LocalBarnColors.current.card,
    borderColor: Color = LocalBarnColors.current.border,
    contentPadding: PaddingValues = PaddingValues(18.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
fun BarnPrimaryCta(
    text: String,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    containerColor: Color = LocalBarnColors.current.primary,
    contentColor: Color = LocalBarnColors.current.onPrimary,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val reducedMotion = LocalReducedMotion.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reducedMotion) 0.97f else 1f,
        animationSpec = BarnMotion.pressSpring,
        label = "ctaPressScale"
    )
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor
        )
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = LocalTextStyle.current.tabular()
        )
    }
}

@Composable
fun StatusBadgeChip(
    text: String,
    tint: Color,
    ink: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = tint,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
    ) {
        Text(
            text = text,
            color = ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            style = LocalTextStyle.current.tabular()
        )
    }
}

@Composable
fun FlockTrendChart(
    entries: List<FlockHistoryEntry>,
    targetFlock: Int,
    modifier: Modifier = Modifier
) {
    val c = LocalBarnColors.current
    // Render chronologically (oldest -> newest), max 7 points for clarity
    val points = remember(entries) { entries.take(7).reversed() }
    if (points.isEmpty()) return

    val maxCount = maxOf(
        points.maxOfOrNull { it.count } ?: 1,
        targetFlock,
        1
    )

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "سجل آخر ${points.size} عمليات عدّ",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = c.textPrimary
            )
            if (targetFlock > 0) {
                Text(
                    "الهدف: $targetFlock خروف",
                    fontSize = 12.sp,
                    color = c.amber,
                    fontWeight = FontWeight.SemiBold,
                    style = LocalTextStyle.current.tabular()
                )
            }
        }

        if (points.size >= 2) {
            // Render chart + labels identically in LTR so oldest (left) -> newest (right) align 1:1
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(108.dp)
                ) {
                    Canvas(modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 12.dp)) {
                        val w = size.width
                        val h = size.height
                        if (w <= 4f || h <= 4f) return@Canvas

                        val stepX = w / (points.size - 1).toFloat()

                        if (targetFlock > 0) {
                            val ty = h - (targetFlock.toFloat() / maxCount.toFloat()).coerceIn(0f, 1f) * h
                            drawLine(
                                color = c.amber.copy(alpha = 0.75f),
                                start = Offset(0f, ty),
                                end = Offset(w, ty),
                                strokeWidth = 2.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                            )
                        }

                        val coords = points.mapIndexed { idx, entry ->
                            val x = idx * stepX
                            val y = h - (entry.count.toFloat() / maxCount.toFloat()).coerceIn(0f, 1f) * h
                            Offset(x, y)
                        }

                        val linePath = Path().apply {
                            moveTo(coords.first().x, coords.first().y)
                            for (i in 1 until coords.size) lineTo(coords[i].x, coords[i].y)
                        }
                        val areaPath = Path().apply {
                            addPath(linePath)
                            lineTo(coords.last().x, h)
                            lineTo(coords.first().x, h)
                            close()
                        }
                        drawPath(
                            path = areaPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(c.primary.copy(alpha = 0.24f), c.primary.copy(alpha = 0.02f)),
                                startY = 0f,
                                endY = h
                            )
                        )
                        drawPath(
                            path = linePath,
                            color = c.primary,
                            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )

                        coords.forEachIndexed { idx, pt ->
                            val entry = points[idx]
                            val isDrop = targetFlock > 0 && entry.count < targetFlock
                            val dotColor = if (isDrop) c.danger else c.primary
                            drawCircle(color = c.card, radius = 6.dp.toPx(), center = pt)
                            drawCircle(color = dotColor, radius = 4.2.dp.toPx(), center = pt)
                        }
                    }
                }

                val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    points.forEach { item ->
                        val isDrop = targetFlock > 0 && item.count < targetFlock
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = if (isDrop) "↓${item.count}" else "${item.count}",
                                fontSize = 11.sp,
                                fontWeight = if (isDrop) FontWeight.Bold else FontWeight.Medium,
                                color = if (isDrop) c.danger else c.textMuted,
                                style = LocalTextStyle.current.tabular()
                            )
                            if (item.timestampMs > 0L) {
                                Text(
                                    text = timeFmt.format(Date(item.timestampMs)),
                                    fontSize = 9.sp,
                                    color = c.textMuted.copy(alpha = 0.72f),
                                    style = LocalTextStyle.current.tabular()
                                )
                            }
                        }
                    }
                }
            }
        } else {
            val only = points.first()
            val isDrop = targetFlock > 0 && only.count < targetFlock
            Surface(
                color = if (isDrop) c.dangerTint else c.successTint,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        only.label.ifBlank { "أحدث عملية عدّ" },
                        fontSize = 12.sp,
                        color = if (isDrop) c.dangerInk else c.successInk,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        "${only.count} خروف",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isDrop) c.dangerInk else c.successInk,
                        style = LocalTextStyle.current.tabular()
                    )
                }
            }
        }
    }
}

fun friendlyStatus(raw: String): String = when (raw) {
    "running" -> "تراقب الآن"
    "on_demand_ready", "counted_on_demand" -> "جاهزة للعدّ عند الطلب"
    "disabled" -> "متوقفة مؤقتاً"
    "no_source" -> "غير مربوطة بكاميرا بعد"
    "connecting", "reconnecting" -> "جاري الاتصال بالكاميرا..."
    "source_error" -> "تعذّر فتح الكاميرا"
    else -> "في وضع الاستعداد"
}

fun friendlyRole(role: String): String = when (role.lowercase()) {
    "count", "barn" -> "عدّ الغنم بالصورة"
    "gate" -> "عدّ دخول الباب (مجاني)"
    "thief" -> "حراسة من السارق"
    "off" -> "متوقفة"
    else -> "عدّ + حراسة"
}

fun formatDurationSec(totalSeconds: Int): String {
    val clean = totalSeconds.coerceAtLeast(0)
    val m = clean / 60
    val s = clean % 60
    return if (m >= 60) {
        String.format(Locale.US, "%d:%02d:%02d", m / 60, m % 60, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

fun formatEtaRemaining(seconds: Int): String {
    val clean = seconds.coerceAtLeast(1)
    return if (clean >= 60) {
        val m = clean / 60
        val s = clean % 60
        "المتبقي تقريباً: ${m}د ${s}ث"
    } else {
        "المتبقي تقريباً: ${clean}ث"
    }
}

fun formatRelativeArabicTime(epochMillis: Long): String {
    val diffSec = ((System.currentTimeMillis() - epochMillis) / 1000L).coerceAtLeast(0L)
    if (diffSec < 60L) return "الآن"
    val mins = diffSec / 60L
    if (mins < 60L) return "منذ $mins د"
    val hours = mins / 60L
    val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMillis))
    if (hours < 24L) return "منذ $hours س • $timeStr"
    val days = hours / 24L
    if (days == 1L) return "أمس • $timeStr"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(epochMillis))
}
