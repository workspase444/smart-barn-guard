package com.sheepguard.app.ui.screens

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
import androidx.core.content.FileProvider
import com.sheepguard.app.data.CameraInfo
import com.sheepguard.app.data.ServerStatus
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.*
import com.sheepguard.app.ui.dialogs.GateLineEditorDialog
import com.sheepguard.app.ui.dialogs.GateReplayDialog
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
    onGoToAlerts: () -> Unit,
    onGoToCameras: () -> Unit
) {
    val c = LocalBarnColors.current
    val reducedMotion = LocalReducedMotion.current
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current

    val gateRecActive by vm.gateRecordingActive.collectAsState()
    val gateRecSec by vm.gateRecordingSeconds.collectAsState()
    val gateJob by vm.activeGateJob.collectAsState()
    val pendingGateVid by vm.pendingGateVideo.collectAsState()
    val replayJob by vm.replayJob.collectAsState()
    val flockTarget by vm.flockTarget.collectAsState()
    val flockHistory by vm.flockHistory.collectAsState()

    val isRecording = gateRecActive || status.recordingActive
    val isGateJobRunning = gateJob?.status == "running"

    val animatedCount by animateIntAsState(
        targetValue = status.liveSheep,
        animationSpec = tween(if (reducedMotion) 0 else 320),
        label = "homeSheepCount"
    )

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val countCam = status.cameras.firstOrNull { it.role != "thief" && it.role != "off" }?.id ?: "cam_1"
            vm.countImageFromPhoneUri(uri, useSahi = true, camId = countCam)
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

    var showCountSheet by remember { mutableStateOf(false) }
    var showTargetDialog by remember { mutableStateOf(false) }
    var sheetCam by remember { mutableStateOf<CameraInfo?>(null) }

    val hasCountingSource = status.cameras.any {
        it.role != "thief" && it.role != "off" && it.videoSource.isNotBlank()
    } || status.videoSource.isNotBlank()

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
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("صفارة تنبيه", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                    OutlinedButton(
                        onClick = onGoToAlerts,
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp),
                        border = BorderStroke(1.dp, c.danger)
                    ) {
                        Text("رؤية اللقطة", color = c.dangerInk, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }

        // 2) Bento Hero Card: Flock Count + Target Comparison + Single Primary CTA
        BarnCard(containerColor = c.cardAccent, borderColor = c.border) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
                    Text("عدد الغنم الآن", fontSize = 13.sp, color = c.textMuted, fontWeight = FontWeight.Medium)
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "$animatedCount خروف",
                            fontSize = 36.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = c.sky,
                            style = LocalTextStyle.current.tabular(),
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                }
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (flockTarget > 0) {
                        val diff = status.liveSheep - flockTarget
                        StatusBadgeChip(
                            text = when {
                                status.liveSheep == 0 -> "الهدف: $flockTarget"
                                diff == 0 -> "مكتمل ($flockTarget ✓)"
                                diff > 0 -> "+$diff عن الهدف"
                                else -> "ناقص ${-diff} رأس!"
                            },
                            tint = when {
                                status.liveSheep > 0 && diff < 0 -> c.dangerTint
                                status.liveSheep > 0 && diff >= 0 -> c.successTint
                                else -> c.card
                            },
                            ink = when {
                                status.liveSheep > 0 && diff < 0 -> c.dangerInk
                                status.liveSheep > 0 && diff >= 0 -> c.successInk
                                else -> c.textPrimary
                            },
                            modifier = Modifier.clickable { showTargetDialog = true }
                        )
                    } else {
                        OutlinedButton(
                            onClick = { showTargetDialog = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.defaultMinSize(minHeight = 36.dp)
                        ) {
                            Icon(Icons.Rounded.Flag, contentDescription = null, modifier = Modifier.size(14.dp), tint = c.amber)
                            Spacer(Modifier.width(4.dp))
                            Text("ضبط العدد الكلي", fontSize = 11.sp, color = c.textPrimary)
                        }
                    }
                }
            }

            if (isGateJobRunning && gateJob != null) {
                val job = gateJob!!
                val etaText = job.estimatedRemainingSec?.let { formatEtaRemaining(it) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (job.framesTotal > 0) "إطار ${job.framesDone}/${job.framesTotal} (${job.progress}%)" else "جاري التحليل...",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = c.textPrimary,
                            style = LocalTextStyle.current.tabular()
                        )
                        if (etaText != null) {
                            Text(etaText, fontSize = 12.sp, color = c.amber, fontWeight = FontWeight.Bold)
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
                    Text(
                        job.message,
                        fontSize = 12.sp,
                        color = c.successInk
                    )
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
                        hasCountingSource -> "تحكم ذكي في عدّ القطيع عند البوابة أو بالصورة دون هدر رصيد Modal."
                        else -> "احسب قطيعك برفع فيديو MP4 أو تصوير الدخول بكاميرا الهاتف مباشرة."
                    },
                    fontSize = 13.sp,
                    color = if (isRecording) c.dangerInk else c.textMuted
                )
            }

            val recTotalSec = maxOf(gateRecSec, status.recordingElapsedSec.toInt())
            val recTimerLabel = formatDurationSec(recTotalSec)

            BarnPrimaryCta(
                text = when {
                    isRecording -> "انتهاء وحساب كم دخل ($recTimerLabel)"
                    isGateJobRunning -> "جاري حساب الدخول (${gateJob?.progress ?: 0}%)..."
                    counting -> "جاري عدّ الصورة..."
                    else -> "عدّ الغنم الآن"
                },
                icon = when {
                    isRecording -> Icons.Rounded.StopCircle
                    else -> Icons.Rounded.AddCircleOutline
                },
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

        // 3) Asymmetric 2-Column Bento Row: Night Guard + Last Video Replay/Result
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
                    if (status.armed) "تنبيه فوري بصورة عند أي حركة شخص." else "فعّل الحراسة ليلاً لحماية الزريبة.",
                    fontSize = 11.sp,
                    color = c.textMuted,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        vm.toggleArmed()
                    },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp),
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

            // Bento Card B: Replay Proof / Quick Live View
            BarnCard(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(14.dp)
            ) {
                val hasReplay = gateJob != null && gateJob?.status == "done" && gateJob?.replayReady == true
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        imageVector = if (hasReplay) Icons.Rounded.PlayCircle else Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = if (hasReplay) c.primary else c.sky,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        if (hasReplay) "إعادة العدّ جاهزة" else "البث والمراقبة",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = c.textPrimary
                    )
                }
                Text(
                    if (hasReplay) "دخل ${gateJob!!.netEntered} خروف • شاهد المربعات والنقاط"
                    else if (status.sheepIn > 0 || status.sheepOut > 0) "دخل ${status.sheepIn} • خرج ${status.sheepOut} • الصافي ${status.barnBalance}"
                    else "شاهد الصورة الحية أو اختبر كاميرا البوابة.",
                    fontSize = 11.sp,
                    color = c.textMuted
                )
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (hasReplay) vm.openGateReplay(gateJob!!) else onGoToLive(null)
                    },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, if (hasReplay) c.primary else c.sky)
                ) {
                    Text(
                        if (hasReplay) "مشاهدة الفيديو" else "فتح البث",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (hasReplay) c.primary else c.sky
                    )
                }
            }
        }

        // 4) Flock Trend Chart & Recent Ledger Card (when history exists)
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
                        color = c.textMuted
                    )
                    TextButton(
                        onClick = { vm.clearFlockHistory() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("مسح السجل", fontSize = 11.sp, color = c.textMuted)
                    }
                }
            }
        }

        // 5) My Cameras Section
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "كاميراتي (${status.cameras.size})",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = c.textPrimary,
                style = LocalTextStyle.current.tabular()
            )
            TextButton(
                onClick = onGoToCameras,
                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp), tint = c.sky)
                Spacer(Modifier.width(4.dp))
                Text("ربط كاميرا", color = c.sky, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        status.cameras.forEach { cam ->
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
                            StatusBadgeChip(
                                text = "${cam.liveSheep}",
                                tint = c.sky.copy(alpha = 0.14f),
                                ink = c.sky
                            )
                        }
                        FilledTonalIconButton(
                            onClick = { sheetCam = cam },
                            modifier = Modifier.size(46.dp)
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = "تحكم في ${cam.name}")
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    // Unified Count Action Bottom Sheet (replaces crowded buttons!)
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
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("اختر طريقة عدّ الأغنام", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = c.textPrimary)
                Text("كل الطرق تحافظ على الرصيد وتعمل بسلاسة عبر الإنترنت", fontSize = 12.sp, color = c.textMuted)

                SheetActionItem(
                    icon = Icons.Rounded.VideoLibrary,
                    iconTint = c.primary,
                    title = "حساب فيديو دخول MP4",
                    subtitle = "ارفع فيديو من الهاتف واضبط خط الباب بالسحب — دقة تصل إلى 100% مجاناً",
                    onClick = {
                        showCountSheet = false
                        videoPicker.launch("video/*")
                    }
                )

                SheetActionItem(
                    icon = Icons.Rounded.Videocam,
                    iconTint = c.sky,
                    title = if (hasCountingSource) "تسجيل دخول الغنم من كاميرا الباب" else "تصوير فيديو دخول بكاميرا الهاتف",
                    subtitle = if (hasCountingSource) "يبدأ التسجيل من الكاميرا المربوطة ويحسب الداخلين عند الضغط انتهاء"
                    else "صوّر دخول القطيع بهاتفك ثم اضبط الخط واحسب العدد",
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
                    title = if (hasCountingSource) "عدّ لقطة القطيع من الكاميرا (SAHI)" else "عدّ القطيع من صورة ثابتة (SAHI)",
                    subtitle = "مناسب للقطيع الثابت داخل الحظيرة عبر GPU Modal السحابي",
                    onClick = {
                        showCountSheet = false
                        if (hasCountingSource) {
                            vm.triggerOnDemandCount(null, true)
                        } else {
                            photoPicker.launch("image/*")
                        }
                    }
                )
            }
        }
    }

    // Target Flock Goal Dialog
    if (showTargetDialog) {
        var targetInput by remember(flockTarget) { mutableStateOf(if (flockTarget > 0) flockTarget.toString() else "31") }
        AlertDialog(
            onDismissRequest = { showTargetDialog = false },
            containerColor = c.card,
            title = { Text("تحديد العدد الكلي للقطيع", color = c.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "عند ضبط العدد الإجمالي، سينبّهك التطبيق تلقائياً إذا نقص عدد الداخلين عن هذا الرقم.",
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
                }) {
                    Text("حفظ")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTargetDialog = false }) {
                    Text("إلغاء")
                }
            }
        )
    }

    // Per-Camera Bottom Sheet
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
                Text("اختر وظيفة هذه الكاميرا:", fontSize = 13.sp, color = c.textMuted)

                listOf(
                    Triple("gate", "عدّ دخول الباب بالفيديو (مجاني)", "يحسب صافي الداخلين من الباب ويطرح من خرج بدون Modal"),
                    Triple("count", "عدّ القطيع بالصورة", "تعدّ الأغنام عند الضغط بدون استهلاك مستمر"),
                    Triple("thief", "حراسة من السارق فقط", "تراقب طوال الوقت وتنبهك بصورة أي متسلل"),
                    Triple("both", "عدّ + حراسة معاً", "تجمع بين الحراسة والعدّ في نفس الكاميرا"),
                    Triple("off", "إيقاف هذه الكاميرا مؤقتاً", "لا تراقب ولا تحسب حتى تعيد تشغيلها")
                ).forEach { (roleId, title, desc) ->
                    val selected = latest.role == roleId
                    Surface(
                        onClick = { vm.setCameraRole(latest.id, roleId) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) c.successTint else c.cardAccent,
                        border = BorderStroke(1.dp, if (selected) c.primary else c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = c.textPrimary)
                                Text(desc, fontSize = 12.sp, color = c.textMuted)
                            }
                            if (selected) {
                                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = c.primary)
                            }
                        }
                    }
                }

                HorizontalDivider(color = c.border)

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

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { vm.resetCameraCounts(latest.id) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text("تصفير عدّاد البوابة", fontSize = 12.sp)
                    }
                    if (status.cameras.size > 1) {
                        OutlinedButton(
                            onClick = {
                                vm.deleteCamera(latest.id)
                                sheetCam = null
                            },
                            modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = c.danger)
                        ) {
                            Text("حذف الكاميرا", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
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
            Icon(Icons.Rounded.ChevronLeft, contentDescription = null, tint = c.textMuted)
        }
    }
}
