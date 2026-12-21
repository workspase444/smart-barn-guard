package com.sheepguard.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.NavigateNext
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.sheepguard.app.data.CameraInfo
import com.sheepguard.app.data.ServerStatus
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.*
import com.sheepguard.app.ui.dialogs.GateLineEditorDialog
import com.sheepguard.app.ui.dialogs.GateReplayDialog
import com.sheepguard.app.ui.dialogs.LiveCameraGateDialog
import com.sheepguard.app.ui.dialogs.PhotoPreviewDialog
import com.sheepguard.app.ui.theme.LocalBarnColors
import com.sheepguard.app.ui.theme.LocalReducedMotion
import com.sheepguard.app.ui.theme.tabular
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: MainViewModel,
    status: ServerStatus,
    counting: Boolean,
    onGoToLive: (String?) -> Unit,
    onGoToGuard: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val c = LocalBarnColors.current
    val reducedMotion = LocalReducedMotion.current
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val gateRecActive by vm.gateRecordingActive.collectAsState()
    val gateRecSec by vm.gateRecordingSeconds.collectAsState()
    val gateJob by vm.activeGateJob.collectAsState()
    val pendingGateVid by vm.pendingGateVideo.collectAsState()
    val photoPreview by vm.photoPreview.collectAsState()
    val replayJob by vm.replayJob.collectAsState()
    val flockTarget by vm.flockTarget.collectAsState()
    val sessionTag by vm.sessionTag.collectAsState()
    val flockHistory by vm.flockHistory.collectAsState()
    val useOnDeviceGate by vm.useOnDeviceGate.collectAsState()
    val displayCount by vm.displayFlockCount.collectAsState()
    val displaySource by vm.displayCountSource.collectAsState()
    val displayTimeMs by vm.displayCountTimeMs.collectAsState()

    val isRecording = gateRecActive || status.recordingActive
    val isGateJobRunning = gateJob?.status == "running"

    val animatedCount by animateIntAsState(
        targetValue = displayCount,
        animationSpec = tween(if (reducedMotion) 0 else 320),
        label = "homeSheepCount"
    )

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            vm.countImageFromPhoneUri(uri, useSahi = true)
        }
    }
    var pendingPhotoUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val takePhotoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = pendingPhotoUri
        if (ok && uri != null) {
            vm.countImageFromPhoneUri(uri, useSahi = true)
        }
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            vm.prepareGateVideoForLineEdit(uri)
        }
    }
    var pendingVideoUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val captureVideoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { ok ->
        val uri = pendingVideoUri
        if (ok && uri != null) {
            vm.prepareGateVideoForLineEdit(uri)
        }
    }

    var showLiveCameraGate by remember { mutableStateOf(false) }
    val camPermForLiveGate = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) showLiveCameraGate = true
    }

    var showCountSheet by remember { mutableStateOf(false) }
    var showTargetDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var sheetCam by remember { mutableStateOf<CameraInfo?>(null) }

    val healthyCameras = status.cameras.filter {
        it.videoSource.isNotBlank() && it.status != "source_error" && it.status != "no_source" && it.status != "unconfigured"
    }
    val hasCountingSource = healthyCameras.any { it.role != "thief" && it.role != "off" }

    val hasDeficit = displayCount > 0 && flockTarget > 0 && displayCount < flockTarget

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1) Urgent Intruder Banner
        AnimatedVisibility(visible = status.intruderActive) {
            BarnCard(
                containerColor = c.dangerTint,
                borderColor = c.danger
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = c.danger, modifier = Modifier.size(26.dp))
                    Text(
                        "انتبه! تم رصد شخص غريب داخل الزريبة الآن",
                        color = c.dangerInk,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { vm.playQuickSirenBeep() },
                        colors = ButtonDefaults.buttonColors(containerColor = c.danger, contentColor = Color.White),
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("صفارة تنبيه", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                    OutlinedButton(
                        onClick = onGoToGuard,
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                        border = BorderStroke(1.dp, c.danger)
                    ) {
                        Text("رؤية اللقطة", color = c.dangerInk, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }

        // 2) Prominent Missing Sheep Deficit Banner when counted < target
        AnimatedVisibility(visible = hasDeficit) {
            val missing = (flockTarget - displayCount).coerceAtLeast(1)
            BarnCard(
                containerColor = c.dangerTint,
                borderColor = c.danger.copy(alpha = 0.7f),
                contentPadding = PaddingValues(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.ReportProblem, contentDescription = null, tint = c.danger, modifier = Modifier.size(24.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "تنبيه: ناقص $missing رؤوس عن القطيع!",
                            color = c.dangerInk,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            "تم عدّ $displayCount من أصل $flockTarget رأساً",
                            color = c.textMuted,
                            fontSize = 12.sp,
                            style = LocalTextStyle.current.tabular()
                        )
                    }
                    TextButton(onClick = { showCountSheet = true }) {
                        Text("إعادة العدّ", fontSize = 12.sp, color = c.dangerInk, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 3) Bento Hero Card: Persisted Flock Count + +/- Manual Adjust + Morning/Evening Session Tags
        BarnCard(containerColor = c.cardAccent, borderColor = c.border) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("آخر إجمالي للقطيع", fontSize = 13.sp, color = c.textMuted, fontWeight = FontWeight.Medium)
                        StatusBadgeChip(
                            text = displaySource,
                            tint = c.card,
                            ink = c.primary
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            "$animatedCount خروف",
                            fontSize = 36.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (hasDeficit) c.danger else c.sky,
                            style = LocalTextStyle.current.tabular(),
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                        // Quick manual -1 / +1 adjustment for occluded headcounts
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilledTonalIconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    vm.adjustFlockCount(-1)
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Rounded.Remove, contentDescription = "نقص 1", modifier = Modifier.size(18.dp))
                            }
                            FilledTonalIconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    vm.adjustFlockCount(1)
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = "زيادة 1", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    if (displayTimeMs > 0L) {
                        Text(
                            "آخر تحديث: ${formatRelativeArabicTime(displayTimeMs)}",
                            fontSize = 11.sp,
                            color = c.textMuted,
                            style = LocalTextStyle.current.tabular()
                        )
                    }
                }

                if (flockTarget > 0) {
                    val diff = displayCount - flockTarget
                    Surface(
                        color = when {
                            displayCount > 0 && diff < 0 -> c.dangerTint
                            displayCount > 0 && diff >= 0 -> c.successTint
                            else -> c.card
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable { showTargetDialog = true }
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                            Text(
                                text = when {
                                    displayCount == 0 -> "الهدف: $flockTarget"
                                    diff == 0 -> "مكتمل ($flockTarget ✓)"
                                    diff > 0 -> "+$diff عن الهدف"
                                    else -> "ناقص ${-diff} رأس!"
                                },
                                color = when {
                                    displayCount > 0 && diff < 0 -> c.dangerInk
                                    displayCount > 0 && diff >= 0 -> c.successInk
                                    else -> c.textPrimary
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                style = LocalTextStyle.current.tabular()
                            )
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = { showTargetDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Flag, contentDescription = null, modifier = Modifier.size(14.dp), tint = c.amber)
                        Spacer(Modifier.width(4.dp))
                        Text("ضبط العدد الكلي", fontSize = 11.sp, color = c.textPrimary)
                    }
                }
            }

            // Morning Exit vs Evening Return Session Chips
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("فترة العدّ:", fontSize = 11.sp, color = c.textMuted)
                listOf("صباح" to "خروج الصباح", "مساء" to "دخول المساء", "حر" to "فحص سريع").forEach { (key, lbl) ->
                    val sel = sessionTag == key
                    FilterChip(
                        selected = sel,
                        onClick = { vm.setSessionTag(key) },
                        label = { Text(lbl, fontSize = 11.sp, maxLines = 1, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = c.primary.copy(alpha = 0.22f),
                            selectedLabelColor = c.primary
                        )
                    )
                }
            }

            if (isGateJobRunning && gateJob != null) {
                val job = gateJob!!
                val etaText = job.estimatedRemainingSec?.let { formatEtaRemaining(it) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (job.framesTotal > 0) "إطار ${job.framesDone}/${job.framesTotal} (${job.progress}%)" else "جاري التحليل...",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.textPrimary,
                            style = LocalTextStyle.current.tabular()
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (etaText != null) {
                                Text(etaText, fontSize = 11.sp, color = c.amber, fontWeight = FontWeight.Bold)
                            }
                            TextButton(
                                onClick = { vm.cancelActiveGateJob() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.defaultMinSize(minHeight = 36.dp)
                            ) {
                                Text("إلغاء", fontSize = 12.sp, color = c.dangerInk, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    LinearProgressIndicator(
                        progress = { ((job.progress).coerceIn(4, 100)) / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(6.dp)),
                        color = c.primary,
                        trackColor = c.card
                    )
                    Text(job.message, fontSize = 12.sp, color = c.successInk)
                }
            } else if (counting) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = c.primary,
                    trackColor = c.card
                )
            } else {
                Text(
                    when {
                        isRecording -> "التسجيل جارٍ من كاميرا الباب... اضغط انتهاء فور اكتمال دخول القطيع."
                        useOnDeviceGate -> "يعالج العدّ المباشر أو الفيديو داخل هاتفك بأوفلاين، مع خيار SAHI للقطيع الكثيف."
                        else -> "يعالج الفيديو عبر سيرفر Render السحابي — يمكنك التحويل لمعالج الهاتف من الإعدادات."
                    },
                    fontSize = 12.sp,
                    color = if (isRecording) c.dangerInk else c.textMuted
                )
            }

            val recTotalSec = maxOf(gateRecSec, status.recordingElapsedSec.toInt())
            val recTimerLabel = formatDurationSec(recTotalSec)

            BarnPrimaryCta(
                text = when {
                    isRecording -> "انتهاء وحساب كم دخل ($recTimerLabel)"
                    isGateJobRunning -> "جاري حساب الدخول (${gateJob?.progress ?: 0}%)..."
                    counting -> "جاري فحص الصورة..."
                    else -> "عدّ الغنم الآن"
                },
                icon = if (isRecording) Icons.Rounded.StopCircle else Icons.Rounded.QrCodeScanner,
                enabled = !counting && !isGateJobRunning,
                containerColor = if (isRecording) c.danger else c.primary,
                contentColor = if (isRecording) Color.White else c.onPrimary,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (isRecording) {
                        vm.stopGateRecordingAndCount()
                    } else {
                        showCountSheet = true
                    }
                }
            )
        }

        // 4) Asymmetric 2-Column Bento Row: Night Guard + Live Camera Counting / Replay Proof
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val guardBg by animateColorAsState(
                targetValue = if (status.armed) c.successTint else c.card,
                animationSpec = tween(if (reducedMotion) 0 else 220),
                label = "guardTileBg"
            )
            BarnCard(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                containerColor = guardBg,
                borderColor = if (status.armed) c.primary.copy(alpha = 0.55f) else c.border,
                contentPadding = PaddingValues(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        imageVector = if (status.armed) Icons.Rounded.VerifiedUser else Icons.Rounded.GppMaybe,
                        contentDescription = null,
                        tint = if (status.armed) c.primary else c.amber,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        if (status.armed) "الحراسة مفعّلة" else "الحراسة متوقفة",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = c.textPrimary
                    )
                }
                Text(
                    if (status.armed) "تنبيه فوري بصورة عند دخول شخص." else "فعّل الحراسة ليلاً لحماية الزريبة.",
                    fontSize = 11.sp,
                    color = c.textMuted
                )
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        vm.toggleArmed()
                    },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 46.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, if (status.armed) c.danger.copy(alpha = 0.55f) else c.primary)
                ) {
                    Text(
                        if (status.armed) "إيقاف مؤقت" else "تفعيل الآن",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (status.armed) c.dangerInk else c.primary
                    )
                }
            }

            // Bento Card B: Live Camera Gate Counter OR Last Gate Video Replay
            val hasReplay = gateJob != null && gateJob?.status == "done" && gateJob?.replayReady == true
            BarnCard(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        imageVector = if (hasReplay) Icons.Rounded.PlayCircle else Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = if (hasReplay) c.primary else c.sky,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        if (hasReplay) "إعادة العدّ جاهزة" else "عدّ مباشر حي",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = c.textPrimary
                    )
                }
                Text(
                    if (hasReplay) "دخل ${gateJob!!.netEntered} خروف • شاهد المربعات والنقاط"
                    else "افتح الكاميرا عند البوابة واسمع العدّ الفوري دون انتظار.",
                    fontSize = 11.sp,
                    color = c.textMuted
                )
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (hasReplay) {
                            vm.openGateReplay(gateJob!!)
                        } else {
                            val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                            if (granted) showLiveCameraGate = true else camPermForLiveGate.launch(Manifest.permission.CAMERA)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 46.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, if (hasReplay) c.primary else c.sky)
                ) {
                    Text(
                        if (hasReplay) "مشاهدة الفيديو" else "ابدأ الكاميرا",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (hasReplay) c.primary else c.sky
                    )
                }
            }
        }

        // 5) Flock Trend Chart & Ledger
        if (flockHistory.isNotEmpty()) {
            BarnCard {
                FlockTrendChart(entries = flockHistory, targetFlock = flockTarget)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "آخر فحص: ${flockHistory.first().label} (${flockHistory.first().count} رأس)",
                        fontSize = 12.sp,
                        color = c.textMuted,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(
                        onClick = { showClearConfirm = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                    ) {
                        Text("مسح السجل", fontSize = 11.sp, color = c.dangerInk)
                    }
                }
            }
        }

        // 6) Connected External RTSP Cameras (only when healthy)
        if (healthyCameras.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "الكاميرات المتصلة (${healthyCameras.size})",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = c.textPrimary
                )
                TextButton(onClick = onOpenSettings) {
                    Text("إدارة الكاميرات", color = c.sky, fontSize = 12.sp)
                }
            }
            healthyCameras.forEach { cam ->
                BarnCard(modifier = Modifier.clickable { onGoToLive(cam.id) }) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(cam.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = c.textPrimary)
                            Text(
                                "${friendlyRole(cam.role)} • ${friendlyStatus(cam.status)}",
                                fontSize = 12.sp,
                                color = c.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (cam.role != "thief") {
                                StatusBadgeChip(text = "${cam.liveSheep}", tint = c.sky.copy(alpha = 0.14f), ink = c.sky)
                            }
                            FilledTonalIconButton(onClick = { sheetCam = cam }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Rounded.Tune, contentDescription = "تحكم في ${cam.name}")
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    // Unified Count Action Sheet
    if (showCountSheet) {
        val countSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showCountSheet = false },
            sheetState = countSheetState,
            containerColor = c.card
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("اختر طريقة عدّ الأغنام", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = c.textPrimary)

                SheetActionItem(
                    icon = Icons.Rounded.Sensors,
                    iconTint = c.primary,
                    title = "العدّ المباشر بالكاميرا الآن (فوري بالصوت)",
                    subtitle = "وجّه هاتفك للبوابة — يحسب المارّين مباشرة مع صوت فوري بدون تسجيل وانتظار",
                    onClick = {
                        showCountSheet = false
                        val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                        if (granted) showLiveCameraGate = true else camPermForLiveGate.launch(Manifest.permission.CAMERA)
                    }
                )

                SheetActionItem(
                    icon = Icons.Rounded.VideoLibrary,
                    iconTint = c.sky,
                    title = "حساب فيديو دخول مسجّل (MP4)",
                    subtitle = "اختر فيديو البوابة وارسم الخط الأصفر مع عرض النتيجة بالمربعات",
                    onClick = {
                        showCountSheet = false
                        videoPicker.launch("video/*")
                    }
                )

                SheetActionItem(
                    icon = Icons.Rounded.Videocam,
                    iconTint = c.sky,
                    title = if (hasCountingSource) "تسجيل دخول الغنم من كاميرا الباب" else "تصوير فيديو دخول ثم تحليله",
                    subtitle = if (hasCountingSource) "يبدأ التسجيل من الكاميرا المربوطة ويحسب الداخلين عند الضغط انتهاء"
                    else "صوّر مرور القطيع ثم ارسم الخط بدقة لكل إطار",
                    onClick = {
                        showCountSheet = false
                        if (hasCountingSource) {
                            vm.startGateRecording()
                        } else {
                            val outFile = File(ctx.cacheDir, "gate_${System.currentTimeMillis()}.mp4")
                            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", outFile)
                            pendingVideoUri = uri
                            captureVideoLauncher.launch(uri)
                        }
                    }
                )

                SheetActionItem(
                    icon = Icons.Rounded.PhotoCamera,
                    iconTint = c.amber,
                    title = if (hasCountingSource) "لقطة القطيع من الكاميرا (SAHI)" else "التقاط صورة للقطيع بالزريبة",
                    subtitle = "عدّ سريع على الهاتف + خيار الدقة العالية عبر السحابة (+100 رأس)",
                    onClick = {
                        showCountSheet = false
                        if (hasCountingSource) {
                            vm.triggerOnDemandCount(null, true)
                        } else {
                            val imgFile = File(ctx.cacheDir, "photo_${System.currentTimeMillis()}.jpg")
                            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", imgFile)
                            pendingPhotoUri = uri
                            takePhotoLauncher.launch(uri)
                        }
                    }
                )

                SheetActionItem(
                    icon = Icons.Rounded.Collections,
                    iconTint = c.amber,
                    title = "اختيار صورة للقطيع من المعرض",
                    subtitle = "يعرض النقاط فوراً على الهاتف مع إمكانية رفعها لـ Modal SAHI",
                    onClick = {
                        showCountSheet = false
                        photoPicker.launch("image/*")
                    }
                )
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = c.card,
            title = { Text("مسح سجل العدّ؟", color = c.textPrimary, fontWeight = FontWeight.Bold) },
            text = { Text("سيتم حذف سجل المقارنة والرسم البياني لآخر 20 عملية عدّ.", color = c.textMuted, fontSize = 13.sp) },
            confirmButton = {
                Button(
                    onClick = {
                        vm.clearFlockHistory()
                        showClearConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = c.danger, contentColor = Color.White)
                ) { Text("مسح نهائي") }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("تراجع") }
            }
        )
    }

    if (showTargetDialog) {
        var targetInput by remember(flockTarget) { mutableStateOf(if (flockTarget > 0) flockTarget.toString() else "") }
        AlertDialog(
            onDismissRequest = { showTargetDialog = false },
            containerColor = c.card,
            title = { Text("تحديد العدد الكلي للقطيع", color = c.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "عند ضبط العدد الإجمالي، سينبّهك التطبيق بالصوت واللون الأحمر إذا نقص عدد الداخلين عن هذا الرقم.",
                        fontSize = 13.sp,
                        color = c.textMuted
                    )
                    OutlinedTextField(
                        value = targetInput,
                        onValueChange = { ch -> targetInput = ch.filter { it.isDigit() } },
                        label = { Text("إجمالي رؤوس القطيع (مثال: 120)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.setFlockTarget(targetInput.toIntOrNull() ?: 0)
                    showTargetDialog = false
                }) { Text("حفظ") }
            },
            dismissButton = {
                TextButton(onClick = { showTargetDialog = false }) { Text("إلغاء") }
            }
        )
    }

    // Complete Camera Control Sheet (Armed, Live, Role, Reset, Delete)
    sheetCam?.let { currentCam ->
        val latest = status.cameras.find { it.id == currentCam.id } ?: currentCam
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { sheetCam = null },
            sheetState = sheetState,
            containerColor = c.card
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(latest.name, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = c.textPrimary)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { vm.toggleCameraArmed(latest.id, !latest.armed) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(if (latest.armed) "إيقاف حراستها" else "تفعيل حراستها", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            sheetCam = null
                            onGoToLive(latest.id)
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("فتح البث والحدود", fontSize = 12.sp)
                    }
                }
                Text("دور الكاميرا:", fontSize = 12.sp, color = c.textMuted)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("both" to "عدّ وحراسة", "thief" to "حراسة فقط", "count" to "عدّ فقط").forEach { (rId, rLbl) ->
                        FilterChip(
                            selected = latest.role == rId,
                            onClick = { vm.setCameraRole(latest.id, rId) },
                            label = { Text(rLbl, fontSize = 11.sp) }
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { vm.resetCameraCounts(latest.id) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                    ) {
                        Text("تصفير العدّاد", fontSize = 12.sp)
                    }
                    if (status.cameras.size > 1) {
                        OutlinedButton(
                            onClick = {
                                vm.deleteCamera(latest.id)
                                sheetCam = null
                            },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp),
                            border = BorderStroke(1.dp, c.danger.copy(alpha = 0.65f))
                        ) {
                            Text("حذف الكاميرا", fontSize = 12.sp, color = c.dangerInk)
                        }
                    }
                }
            }
        }
    }

    if (showLiveCameraGate) {
        LiveCameraGateDialog(vm = vm, onDismiss = { showLiveCameraGate = false })
    }

    photoPreview?.let { pp ->
        PhotoPreviewDialog(preview = pp, vm = vm)
    }

    pendingGateVid?.let { pending ->
        GateLineEditorDialog(pending = pending, vm = vm)
    }

    replayJob?.let { rep ->
        GateReplayDialog(job = rep, vm = vm)
    }
}

@Composable
private fun SheetActionItem(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val c = LocalBarnColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = c.cardAccent,
        border = BorderStroke(1.dp, c.border),
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 64.dp)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                color = iconTint.copy(alpha = 0.16f),
                shape = CircleShape,
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = c.textPrimary)
                Text(subtitle, fontSize = 11.sp, color = c.textMuted)
            }
            Icon(Icons.AutoMirrored.Rounded.NavigateNext, contentDescription = null, tint = c.textMuted)
        }
    }
}
