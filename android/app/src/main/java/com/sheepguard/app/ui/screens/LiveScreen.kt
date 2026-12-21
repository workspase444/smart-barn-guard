package com.sheepguard.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.EditLocationAlt
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sheepguard.app.data.NormPoint
import com.sheepguard.app.data.ServerStatus
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.BarnCard
import com.sheepguard.app.ui.theme.LocalBarnColors
import com.sheepguard.app.ui.theme.tabular

@Composable
fun LiveScreen(vm: MainViewModel, status: ServerStatus, counting: Boolean) {
    val c = LocalBarnColors.current
    val haptic = LocalHapticFeedback.current
    val frame by vm.liveFrame.collectAsState()
    val err by vm.streamError.collectAsState()
    val selectedCamId by vm.selectedCamId.collectAsState()
    val activeCam = status.cameras.find { it.id == selectedCamId } ?: status.cameras.firstOrNull()
    val targetId = activeCam?.id ?: selectedCamId

    var showZoneTools by remember { mutableStateOf(false) }
    var drawMode by remember { mutableStateOf("none") }
    var gatePts by remember(targetId) { mutableStateOf<List<NormPoint>>(emptyList()) }
    var roiPts by remember(targetId) { mutableStateOf<List<NormPoint>>(emptyList()) }
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (status.cameras.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                status.cameras.forEach { cam ->
                    FilterChip(
                        selected = cam.id == targetId,
                        onClick = { vm.selectCamera(cam.id) },
                        label = { Text(cam.name, fontSize = 12.sp, maxLines = 1) }
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(activeCam?.name ?: "الكاميرا", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = c.textPrimary)
                Text(
                    "المرصود الآن: ${activeCam?.liveSheep ?: status.liveSheep} خروف",
                    fontSize = 13.sp,
                    color = c.sky,
                    style = LocalTextStyle.current.tabular()
                )
            }
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.triggerOnDemandCount(targetId, true)
                },
                enabled = !counting,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = c.primary, contentColor = c.onPrimary)
            ) {
                Text(if (counting) "جاري العدّ..." else "احسب الغنم", fontWeight = FontWeight.Bold)
            }
        }

        AnimatedVisibility(visible = counting) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = c.primary,
                trackColor = c.card
            )
        }

        val dynRatio = frame?.let { (it.width.toFloat() / it.height.coerceAtLeast(1).toFloat()).coerceIn(0.6f, 2.2f) } ?: (4f / 3f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(dynRatio)
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Black)
                .onSizeChanged { boxSize = it }
                .pointerInput(drawMode, boxSize) {
                    detectTapGestures { offset ->
                        if (drawMode == "none" || boxSize.width <= 1 || boxSize.height <= 1) return@detectTapGestures
                        val nx = (offset.x / boxSize.width.toFloat()).coerceIn(0f, 1f)
                        val ny = (offset.y / boxSize.height.toFloat()).coerceIn(0f, 1f)
                        val pt = NormPoint(nx, ny)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (drawMode == "gate") {
                            gatePts = if (gatePts.size >= 2) listOf(pt) else gatePts + pt
                        } else if (drawMode == "roi") {
                            roiPts = roiPts + pt
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            val bmp = frame
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "بث الكاميرا المباشر",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.VideocamOff, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(34.dp))
                    Text(
                        if (activeCam?.videoSource.isNullOrBlank()) "اربط الكاميرا أولاً من معالج الربط" else (err ?: "جاري عرض الصورة..."),
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 13.sp
                    )
                }
            }

            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                if (gatePts.isNotEmpty()) {
                    gatePts.forEach { p ->
                        drawCircle(Color(0xFFFACC15), radius = 8.dp.toPx(), center = Offset(p.x * w, p.y * h))
                    }
                    if (gatePts.size == 2) {
                        drawLine(
                            color = Color(0xFFFACC15),
                            start = Offset(gatePts[0].x * w, gatePts[0].y * h),
                            end = Offset(gatePts[1].x * w, gatePts[1].y * h),
                            strokeWidth = 3.5.dp.toPx()
                        )
                    }
                }
                if (roiPts.isNotEmpty()) {
                    roiPts.forEach { p ->
                        drawCircle(Color(0xFFF43F5E), radius = 7.dp.toPx(), center = Offset(p.x * w, p.y * h))
                    }
                    if (roiPts.size >= 2) {
                        val path = Path().apply {
                            moveTo(roiPts[0].x * w, roiPts[0].y * h)
                            for (i in 1 until roiPts.size) lineTo(roiPts[i].x * w, roiPts[i].y * h)
                            if (roiPts.size >= 3) close()
                        }
                        drawPath(path, color = Color(0xFFF43F5E), style = Stroke(width = 3.dp.toPx()))
                    }
                }
            }
        }

        BarnCard {
            val ptMode = activeCam?.pointMode ?: status.pointMode
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("إظهار نقطة مرقّمة على كل خروف", fontSize = 14.sp, color = c.textPrimary)
                Switch(
                    checked = ptMode,
                    onCheckedChange = { vm.setCameraCountingMode(targetId, pointMode = it) }
                )
            }

            HorizontalDivider(color = c.border)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { showZoneTools = !showZoneTools },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(Icons.Rounded.EditLocationAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("تحديد منطقة / باب", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { vm.stopLiveStream(); vm.startLiveStream() },
                    modifier = Modifier.weight(0.8f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("تحديث", fontSize = 12.sp)
                }
            }

            AnimatedVisibility(visible = showZoneTools) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        when (drawMode) {
                            "gate" -> "انقر نقطتين فوق صورة الباب على الفيديو ثم اضغط حفظ"
                            "roi" -> "انقر زوايا المنطقة الممنوعة للسارق على الفيديو ثم اضغط حفظ"
                            else -> "اختر ما تريد تحديده باللمس على الصورة:"
                        },
                        fontSize = 12.sp,
                        color = c.sky
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = drawMode == "gate",
                            onClick = { drawMode = if (drawMode == "gate") "none" else "gate"; gatePts = emptyList() },
                            label = { Text("خط الباب", fontSize = 12.sp) }
                        )
                        FilterChip(
                            selected = drawMode == "roi",
                            onClick = { drawMode = if (drawMode == "roi") "none" else "roi" },
                            label = { Text("منطقة السارق", fontSize = 12.sp) }
                        )
                        if (roiPts.isNotEmpty() && drawMode == "roi") {
                            IconButton(
                                onClick = { roiPts = roiPts.dropLast(1) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "تراجع عن آخر نقطة", tint = c.textMuted)
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            val curDir = activeCam?.gateInDirection ?: status.gateInDirection
                            vm.flipGateDirection(targetId, curDir)
                        },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 46.dp)
                    ) {
                        val curDir = activeCam?.gateInDirection ?: status.gateInDirection
                        Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (curDir == "left_to_right") "اتجاه الدخول: يسار ➔ يمين (اضغط للعكس)"
                            else "اتجاه الدخول: يمين ➔ يسار (اضغط للعكس)",
                            fontSize = 12.sp
                        )
                    }
                    val curOneWay = activeCam?.gateOneWay ?: status.gateOneWay
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("دخول فقط (اتجاه واحد)", fontSize = 13.sp, color = c.textPrimary)
                        Switch(
                            checked = curOneWay,
                            onCheckedChange = { vm.toggleGateOneWay(targetId, it) }
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (gatePts.size == 2 || roiPts.size >= 3) {
                            Button(
                                onClick = {
                                    vm.saveCameraZones(targetId, gatePts.getOrNull(0), gatePts.getOrNull(1), roiPts)
                                    drawMode = "none"
                                    showZoneTools = false
                                },
                                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                            ) {
                                Text("حفظ الحدود")
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                gatePts = emptyList()
                                roiPts = emptyList()
                                drawMode = "none"
                                vm.saveCameraZones(targetId, null, null, emptyList())
                            },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                        ) {
                            Text("مسح الكل")
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
