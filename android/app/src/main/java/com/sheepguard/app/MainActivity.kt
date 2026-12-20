package com.sheepguard.app

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import com.sheepguard.app.data.CameraInfo
import com.sheepguard.app.data.CameraPreset
import com.sheepguard.app.data.ConnectionMode
import com.sheepguard.app.data.GuardEvent
import com.sheepguard.app.data.NormPoint
import com.sheepguard.app.data.ServerStatus
import com.sheepguard.app.ui.MainViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// UI/UX Pro Max — Minimalist Dark Comfort Palette (Spacious Density)
private val BgCanvas = Color(0xFF0B1220)
private val NavBg = Color(0xFF10192B)
private val CardBg = Color(0xFF162136)
private val CardAccentBg = Color(0xFF1B2B47)
private val BorderSoft = Color(0xFF283A5A)
private val TextMain = Color(0xFFF8FAFC)
private val TextMuted = Color(0xFFCBD5E1)
private val PrimaryGreen = Color(0xFF22C55E)
private val PrimarySky = Color(0xFF38BDF8)
private val AlertRed = Color(0xFFEF4444)
private val WarnAmber = Color(0xFFF59E0B)

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(
                    colorScheme = darkColorScheme(
                        primary = PrimaryGreen,
                        secondary = PrimarySky,
                        background = BgCanvas,
                        surface = CardBg,
                        surfaceVariant = CardAccentBg,
                        onPrimary = Color(0xFF052E16),
                        onBackground = TextMain,
                        onSurface = TextMain,
                        onSurfaceVariant = TextMuted,
                        error = AlertRed
                    )
                ) {
                    SheepGuardApp(vm)
                }
            }
        }
    }
}

private fun friendlyStatus(raw: String): String = when (raw) {
    "running" -> "تراقب الآن"
    "on_demand_ready", "counted_on_demand" -> "جاهزة للعدّ عند الطلب"
    "disabled" -> "متوقفة مؤقتاً"
    "no_source" -> "غير مربوطة بكاميرا بعد"
    "connecting", "reconnecting" -> "جاري الاتصال بالكاميرا..."
    "source_error" -> "تعذّر فتح الكاميرا"
    else -> "في وضع الاستعداد"
}

private fun friendlyRole(role: String): String = when (role.lowercase()) {
    "count", "barn" -> "عدّ الغنم فقط"
    "gate" -> "عدّ دخول الباب (مجاني)"
    "thief" -> "حراسة من السارق"
    "off" -> "متوقفة"
    else -> "عدّ + حراسة"
}

@Composable
private fun SimpleCard(
    modifier: Modifier = Modifier,
    containerColor: Color = CardBg,
    borderColor: Color = BorderSoft,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheepGuardApp(vm: MainViewModel) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val status by vm.status.collectAsState()
    val connected by vm.connected.collectAsState()
    val mode by vm.mode.collectAsState()
    val events by vm.events.collectAsState()
    val toastMsg by vm.toastMessage.collectAsState()
    val counting by vm.countingOnDemand.collectAsState()
    val lastSyncTimeText by vm.lastSyncTimeText.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshNow()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(toastMsg) {
        toastMsg?.let {
            Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show()
            vm.clearToast()
        }
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == 1) vm.startLiveStream() else vm.stopLiveStream()
    }

    val dotColor by animateColorAsState(
        targetValue = if (connected) PrimaryGreen else WarnAmber,
        animationSpec = tween(220),
        label = "connDot"
    )

    Scaffold(
        containerColor = BgCanvas,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = NavBg),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Column {
                            Text(
                                "حارس الزريبة",
                                fontWeight = FontWeight.Bold,
                                fontSize = 19.sp,
                                color = TextMain,
                                maxLines = 1
                            )
                            val connText = if (connected) {
                                val base = if (mode == ConnectionMode.LOCAL) "متصل بالبيت (Wi-Fi)" else "متصل بالإنترنت"
                                if (lastSyncTimeText.isNotEmpty()) "$base • محدث $lastSyncTimeText" else base
                            } else {
                                "جاري الاتصال..."
                            }
                            Text(
                                text = connText,
                                fontSize = 12.sp,
                                color = if (connected) Color(0xFF86EFAC) else Color(0xFFFDE68A),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    FilledTonalButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val next = if (mode == ConnectionMode.LOCAL) ConnectionMode.REMOTE else ConnectionMode.LOCAL
                            vm.switchMode(next)
                        },
                        modifier = Modifier.padding(end = 10.dp).defaultMinSize(minHeight = 40.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = if (mode == ConnectionMode.LOCAL) Icons.Rounded.Public else Icons.Rounded.Wifi,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (mode == ConnectionMode.LOCAL) "إنترنت" else "Wi-Fi", fontSize = 12.sp)
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = NavBg,
                tonalElevation = 0.dp,
                windowInsets = NavigationBarDefaults.windowInsets
            ) {
                val tabs = listOf(
                    Triple(0, Icons.Rounded.Home, "الرئيسية"),
                    Triple(1, Icons.Rounded.Videocam, "البث"),
                    Triple(2, Icons.Rounded.Notifications, "الإنذارات"),
                    Triple(3, Icons.Rounded.AddAPhoto, "الكاميرات")
                )
                tabs.forEach { (idx, icon, label) ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = {
                            selectedTab = idx
                            if (idx == 2) vm.refreshEvents()
                        },
                        icon = { Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp)) },
                        label = {
                            Text(label, fontSize = 11.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = PrimaryGreen,
                            selectedTextColor = PrimaryGreen,
                            unselectedIconColor = TextMuted,
                            unselectedTextColor = TextMuted,
                            indicatorColor = PrimaryGreen.copy(alpha = 0.16f)
                        )
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(BgCanvas)
                .padding(padding)
                .imePadding()
                .padding(horizontal = 18.dp, vertical = 14.dp)
        ) {
            when (selectedTab) {
                0 -> SimpleHomeTab(
                    vm = vm,
                    status = status,
                    counting = counting,
                    onGoToLive = { camId ->
                        if (camId != null) vm.selectCamera(camId)
                        selectedTab = 1
                    },
                    onGoToCameras = { selectedTab = 3 }
                )
                1 -> SimpleLiveTab(vm = vm, status = status, counting = counting)
                2 -> SimpleAlertsTab(events = events, vm = vm)
                3 -> SimpleCamerasWizardTab(
                    vm = vm,
                    status = status,
                    onDoneGoLive = { selectedTab = 1 }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SimpleHomeTab(
    vm: MainViewModel,
    status: ServerStatus,
    counting: Boolean,
    onGoToLive: (String?) -> Unit,
    onGoToCameras: () -> Unit
) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val gateRecActive by vm.gateRecordingActive.collectAsState()
    val gateRecSec by vm.gateRecordingSeconds.collectAsState()
    val gateJob by vm.activeGateJob.collectAsState()
    val pendingGateVid by vm.pendingGateVideo.collectAsState()
    val replayJob by vm.replayJob.collectAsState()
    val isRecording = gateRecActive || status.recordingActive
    val isGateJobRunning = gateJob?.status == "running"

    val animatedCount by animateIntAsState(
        targetValue = status.liveSheep,
        animationSpec = tween(350),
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

    var sheetCam by remember { mutableStateOf<CameraInfo?>(null) }
    val hasCountingSource = status.cameras.any {
        it.role != "thief" && it.role != "off" && it.videoSource.isNotBlank()
    } || status.videoSource.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // 1) Urgent Intruder Alert Banner (only shown if active)
        AnimatedVisibility(visible = status.intruderActive) {
            SimpleCard(
                containerColor = Color(0xFF7F1D1D),
                borderColor = AlertRed
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
                    Text(
                        "انتبه! تم رصد شخص غريب داخل الزريبة الآن",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
            }
        }

        // 2) Card 1: Sheep Count (Simple, crystal clear)
        SimpleCard(containerColor = CardAccentBg, borderColor = Color(0xFF2D4770)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("عدد الغنم الآن", fontSize = 14.sp, color = TextMuted)
                    Text(
                        "$animatedCount خروف",
                        fontSize = 38.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = PrimarySky,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
                FilledTonalIconButton(
                    onClick = { onGoToLive(null) },
                    modifier = Modifier.size(52.dp)
                ) {
                    Icon(Icons.Rounded.Visibility, contentDescription = "مشاهدة الصورة", tint = PrimarySky)
                }
            }

            Text(
                when {
                    isRecording -> "التسجيل جارٍ من كاميرا الباب... اضغط انتهاء فور اكتمال دخول القطيع."
                    isGateJobRunning -> (gateJob?.message ?: "جاري تحليل فيديو الدخول...")
                    hasCountingSource -> "سجّل فيديو دخول الغنم واضغط انتهاء لحساب الصافي (دخل − خرج) بدون استهلاك Modal."
                    else -> "سجّل فيديو دخول الغنم بكاميرا هاتفك، أو اربط كاميرا الباب."
                },
                fontSize = 13.sp,
                color = if (isRecording) Color(0xFFFCA5A5) else TextMuted
            )

            AnimatedVisibility(visible = counting || isGateJobRunning) {
                if (isGateJobRunning) {
                    LinearProgressIndicator(
                        progress = { ((gateJob?.progress ?: 5).coerceIn(5, 100)) / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = PrimaryGreen,
                        trackColor = CardBg
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = PrimaryGreen,
                        trackColor = CardBg
                    )
                }
            }

            val recTotalSec = maxOf(gateRecSec, status.recordingElapsedSec.roundToInt())
            val recTimerLabel = String.format(Locale.US, "%02d:%02d", recTotalSec / 60, recTotalSec % 60)

            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    when {
                        isRecording -> vm.stopGateRecordingAndCount()
                        hasCountingSource -> vm.startGateRecording()
                        else -> {
                            val outFile = File(ctx.cacheDir, "gate_${System.currentTimeMillis()}.mp4")
                            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", outFile)
                            pendingVideoUri = uri
                            captureVideoLauncher.launch(uri)
                        }
                    }
                },
                enabled = !counting && !isGateJobRunning,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isRecording) AlertRed else PrimaryGreen
                )
            ) {
                Icon(
                    imageVector = when {
                        isRecording -> Icons.Rounded.StopCircle
                        hasCountingSource -> Icons.Rounded.FiberManualRecord
                        else -> Icons.Rounded.Videocam
                    },
                    contentDescription = null,
                    tint = if (isRecording) Color.White else Color(0xFF052E16),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        isRecording -> "انتهاء وحساب كم دخل ($recTimerLabel)"
                        isGateJobRunning -> "جاري حساب الدخول (${gateJob?.progress ?: 0}%)..."
                        counting -> "جاري عدّ الصورة..."
                        hasCountingSource -> "بدء تسجيل دخول الغنم"
                        else -> "تسجيل فيديو دخول الغنم"
                    },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isRecording) Color.White else Color(0xFF052E16)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { videoPicker.launch("video/*") },
                    enabled = !counting && !isGateJobRunning && !isRecording,
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                ) {
                    Icon(Icons.Rounded.VideoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("حساب فيديو MP4", fontSize = 12.sp, color = PrimarySky)
                }

                TextButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (hasCountingSource) {
                            vm.triggerOnDemandCount(null, true)
                        } else {
                            photoPicker.launch("image/*")
                        }
                    },
                    enabled = !counting && !isGateJobRunning && !isRecording,
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp)
                ) {
                    Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if (hasCountingSource) "عدّ لقطة القطيع" else "عدّ من صورة", fontSize = 12.sp, color = TextMuted)
                }
            }

            if (gateJob != null && gateJob?.status == "done" && (gateJob?.bindCamera == false || gateJob?.replayReady == true)) {
                Surface(
                    color = Color(0xFF0A2E1A),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, PrimaryGreen.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (gateJob!!.bindCamera) gateJob!!.message else "${gateJob!!.message} (مستقل عن الكاميرات)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF86EFAC)
                        )
                        if (gateJob!!.replayReady) {
                            OutlinedButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    vm.openGateReplay(gateJob!!)
                                },
                                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp),
                                border = BorderStroke(1.dp, PrimaryGreen),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF86EFAC))
                            ) {
                                Icon(Icons.Rounded.PlayCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("مشاهدة فيديو العدّ (المربعات والنقاط)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }

            if (status.sheepIn > 0 || status.sheepOut > 0) {
                Text(
                    "البوابة: دخل ${status.sheepIn} • خرج ${status.sheepOut} • الصافي ${status.barnBalance} (بدون Modal)",
                    fontSize = 12.sp,
                    color = Color(0xFF86EFAC)
                )
            }
        }

        // 3) Card 2: Thief Guard (Simple 1-Tap Protection)
        val guardCardBg by animateColorAsState(
            targetValue = if (status.armed) Color(0xFF132A20) else CardBg,
            animationSpec = tween(220),
            label = "guardCardBg"
        )
        SimpleCard(
            containerColor = guardCardBg,
            borderColor = if (status.armed) PrimaryGreen.copy(alpha = 0.5f) else BorderSoft
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    color = (if (status.armed) PrimaryGreen else WarnAmber).copy(alpha = 0.16f),
                    shape = CircleShape,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (status.armed) Icons.Rounded.VerifiedUser else Icons.Rounded.GppMaybe,
                            contentDescription = null,
                            tint = if (status.armed) PrimaryGreen else WarnAmber
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (status.armed) "الحراسة الليلية مفعّلة" else "الحراسة متوقفة حالياً",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = TextMain
                    )
                    Text(
                        "تصلك صورة فورية إذا دخل شخص غريب للزريبة",
                        fontSize = 12.sp,
                        color = TextMuted
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.toggleArmed()
                },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, if (status.armed) AlertRed.copy(alpha = 0.6f) else PrimaryGreen),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = if (status.armed) Color(0xFFFCA5A5) else PrimaryGreen
                )
            ) {
                Text(
                    if (status.armed) "إيقاف الحراسة مؤقتاً" else "تشغيل الحراسة الآن",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }
        }

        // 4) Card 3: My Cameras (Clean, tap "تحكم" for full options in Bottom Sheet)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("كاميراتي (${status.cameras.size})", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextMain)
            TextButton(
                onClick = onGoToCameras,
                modifier = Modifier.defaultMinSize(minHeight = 44.dp)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("ربط كاميرا", color = PrimarySky, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        status.cameras.forEach { cam ->
            SimpleCard(
                modifier = Modifier.clickable { onGoToLive(cam.id) }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(cam.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = TextMain)
                        Text(
                            "${friendlyRole(cam.role)} • ${friendlyStatus(cam.status)}",
                            fontSize = 12.sp,
                            color = TextMuted
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (cam.role != "thief") {
                            Surface(
                                color = PrimarySky.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(
                                    "${cam.liveSheep}",
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    color = PrimarySky,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            }
                        }
                        FilledTonalIconButton(
                            onClick = { sheetCam = cam },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = "تحكم في ${cam.name}")
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    // Full Per-Camera Control Bottom Sheet (Clean Progressive Disclosure!)
    sheetCam?.let { currentCam ->
        val latest = status.cameras.find { it.id == currentCam.id } ?: currentCam
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { sheetCam = null },
            sheetState = sheetState,
            containerColor = CardBg
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(latest.name, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = TextMain)
                Text("اختر وظيفة هذه الكاميرا:", fontSize = 13.sp, color = TextMuted)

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
                        color = if (selected) PrimaryGreen.copy(alpha = 0.16f) else CardAccentBg,
                        border = BorderStroke(1.dp, if (selected) PrimaryGreen else BorderSoft),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextMain)
                                Text(desc, fontSize = 12.sp, color = TextMuted)
                            }
                            if (selected) {
                                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = PrimaryGreen)
                            }
                        }
                    }
                }

                HorizontalDivider(color = BorderSoft)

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
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = AlertRed)
                        ) {
                            Text("حذف الكاميرا", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }

    pendingGateVid?.let { pending ->
        GateVideoLineDialog(pending = pending, vm = vm)
    }

    replayJob?.let { rep ->
        GateReplayDialog(job = rep, vm = vm)
    }
}

@Composable
private fun GateReplayDialog(
    job: com.sheepguard.app.data.GateJobStatus,
    vm: MainViewModel
) {
    val frame by vm.replayFrame.collectAsState()
    val paused by vm.replayPaused.collectAsState()
    val slow by vm.replaySlow.collectAsState()

    Dialog(onDismissRequest = { vm.closeGateReplay() }) {
        SimpleCard(containerColor = CardBg, borderColor = PrimaryGreen) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("إعادة عرض طريقة العدّ", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextMain)
                    Surface(color = PrimaryGreen.copy(alpha = 0.16f), shape = RoundedCornerShape(8.dp)) {
                        Text(
                            "دخل ${job.netEntered}",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            color = PrimaryGreen,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }
                Text(
                    "المربع الأخضر: قبل الخط • المربع الذهبي والنقطة: تم احتساب دخوله",
                    fontSize = 11.sp,
                    color = TextMuted
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = frame
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "فيديو نتيجة العدّ",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(28.dp), color = PrimaryGreen, strokeWidth = 2.dp)
                            Text("جاري تشغيل الفيديو المؤشّر...", fontSize = 12.sp, color = TextMuted)
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { vm.toggleReplayPause() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                    ) {
                        Icon(
                            imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (paused) "تشغيل" else "إيقاف", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { vm.toggleReplaySpeed() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                    ) {
                        Icon(Icons.Rounded.SlowMotionVideo, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (slow) "بطيء 0.5x" else "سرعة 1x", fontSize = 12.sp)
                    }
                }

                Button(
                    onClick = { vm.closeGateReplay() },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("إغلاق", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun GateVideoLineDialog(
    pending: MainViewModel.PendingGateVideo,
    vm: MainViewModel
) {
    val haptic = LocalHapticFeedback.current
    var startPt by remember(pending.uri) { mutableStateOf(NormPoint(0.10f, 0.62f)) }
    var endPt by remember(pending.uri) { mutableStateOf(NormPoint(0.95f, 0.62f)) }
    var tapStage by remember(pending.uri) { mutableIntStateOf(0) }
    var inDirection by remember(pending.uri) { mutableStateOf("right_to_left") }
    var oneWay by remember(pending.uri) { mutableStateOf(true) }
    var highAccuracy by remember(pending.uri) { mutableStateOf(true) }
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }

    Dialog(onDismissRequest = { vm.dismissPendingGateVideo() }) {
        SimpleCard(containerColor = CardBg, borderColor = PrimarySky) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("تعديل خط الدخول للفيديو", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextMain)
                Text(
                    "انقر نقطتين على الصورة لتحديد خط الباب، أو حرّك شريط الارتفاع بالأسفل. لن يرتبط الفيديو بأي كاميرا.",
                    fontSize = 12.sp,
                    color = TextMuted
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(270.dp),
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
                            drawCircle(Color(0xFFFACC15), radius = 7.dp.toPx(), center = p1)
                            drawCircle(Color(0xFFFACC15), radius = 7.dp.toPx(), center = p2)
                            val mx = (p1.x + p2.x) * 0.5f
                            val my = (p1.y + p2.y) * 0.5f
                            val isVertical = kotlin.math.abs(p2.y - p1.y) >= kotlin.math.abs(p2.x - p1.x)
                            val sign = if (inDirection == "left_to_right") 1f else -1f
                            val tip = if (isVertical) Offset(mx + sign * 26.dp.toPx(), my) else Offset(mx, my + sign * 26.dp.toPx())
                            drawLine(PrimaryGreen, start = Offset(mx, my), end = tip, strokeWidth = 4.dp.toPx())
                            drawCircle(PrimaryGreen, radius = 5.dp.toPx(), center = tip)
                        }
                    }
                }

                val midY = ((startPt.y + endPt.y) * 0.5f).coerceIn(0.15f, 0.90f)
                Text("مكان الخط عمودياً: ${(midY * 100).roundToInt()}%", fontSize = 12.sp, color = PrimarySky)
                Slider(
                    value = midY,
                    onValueChange = { y ->
                        startPt = NormPoint(0.10f, y)
                        endPt = NormPoint(0.95f, y)
                        tapStage = 0
                    },
                    valueRange = 0.15f..0.90f
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            inDirection = if (inDirection == "right_to_left") "left_to_right" else "right_to_left"
                        },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 44.dp)
                    ) {
                        Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("عكس الاتجاه", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            startPt = NormPoint(0.10f, 0.62f)
                            endPt = NormPoint(0.95f, 0.62f)
                            inDirection = "right_to_left"
                            tapStage = 0
                        },
                        modifier = Modifier.weight(0.8f).defaultMinSize(minHeight = 44.dp)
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
                        Text("دخول فقط (اتجاه واحد)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
                        Text("يمنع نقصان العدّ عند تردد الغنم أو انكشاف أرجلها", fontSize = 11.sp, color = TextMuted)
                    }
                    Switch(checked = oneWay, onCheckedChange = { oneWay = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("فحص كل الإطارات (دقة 100%)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
                        Text("أدق عدّ بدون تفويت الغنم السريع — أبطأ على الإنترنت وسريع محلياً", fontSize = 11.sp, color = TextMuted)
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
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen)
                    ) {
                        Text("ابدأ حساب الداخلين", fontWeight = FontWeight.Bold, color = Color(0xFF052E16))
                    }
                }
            }
        }
    }
}

@Composable
fun SimpleLiveTab(vm: MainViewModel, status: ServerStatus, counting: Boolean) {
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                status.cameras.take(3).forEach { cam ->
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
                Text(activeCam?.name ?: "الكاميرا", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = TextMain)
                Text(
                    "المرصود الآن: ${activeCam?.liveSheep ?: status.liveSheep} خروف",
                    fontSize = 13.sp,
                    color = PrimarySky
                )
            }
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    vm.triggerOnDemandCount(targetId, true)
                },
                enabled = !counting,
                modifier = Modifier.defaultMinSize(minHeight = 46.dp),
                shape = RoundedCornerShape(12.dp)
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
                color = PrimaryGreen,
                trackColor = CardBg
            )
        }

        // Clean 4:3 Live Video Box
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Black)
                .onSizeChanged { boxSize = it }
                .pointerInput(drawMode, boxSize) {
                    detectTapGestures { offset ->
                        if (drawMode == "none" || boxSize.width <= 1 || boxSize.height <= 1) return@detectTapGestures
                        val nx = (offset.x / boxSize.width.toFloat()).coerceIn(0f, 1f)
                        val ny = (offset.y / boxSize.height.toFloat()).coerceIn(0f, 1f)
                        val pt = NormPoint(nx, ny)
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
                    Icon(Icons.Rounded.VideocamOff, contentDescription = null, tint = TextMuted, modifier = Modifier.size(34.dp))
                    Text(
                        if (activeCam?.videoSource.isNullOrBlank()) "اربط الكاميرا أولاً من تبويب الكاميرات" else (err ?: "جاري عرض الصورة..."),
                        color = TextMuted,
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
                            strokeWidth = 3.dp.toPx()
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

        // Simple 2-control row
        SimpleCard {
            val ptMode = activeCam?.pointMode ?: status.pointMode
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("إظهار نقطة مرقّمة على كل خروف", fontSize = 14.sp, color = TextMain)
                Switch(
                    checked = ptMode,
                    onCheckedChange = { vm.setCameraCountingMode(targetId, pointMode = it) }
                )
            }

            HorizontalDivider(color = BorderSoft)

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { showZoneTools = !showZoneTools },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                ) {
                    Icon(Icons.Rounded.EditLocationAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("تحديد منطقة / باب", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { vm.stopLiveStream(); vm.startLiveStream() },
                    modifier = Modifier.weight(0.8f).defaultMinSize(minHeight = 46.dp)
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
                        color = PrimarySky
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
                    }
                    OutlinedButton(
                        onClick = {
                            val curDir = activeCam?.gateInDirection ?: status.gateInDirection
                            vm.flipGateDirection(targetId, curDir)
                        },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp)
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
                        Text("دخول فقط (اتجاه واحد)", fontSize = 13.sp, color = TextMain)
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
                                modifier = Modifier.weight(1f)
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
                            modifier = Modifier.weight(1f)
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

@Composable
fun SimpleAlertsTab(events: List<GuardEvent>, vm: MainViewModel) {
    var filter by remember { mutableStateOf("ALL") }
    var zoomed by remember { mutableStateOf<Bitmap?>(null) }

    val filtered = remember(events, filter) {
        if (filter == "THIEF") events.filter { it.eventType == "thief_alert" } else events
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = filter == "ALL", onClick = { filter = "ALL" }, label = { Text("كل الأحداث") })
                FilterChip(selected = filter == "THIEF", onClick = { filter = "THIEF" }, label = { Text("السارق فقط") })
            }
            IconButton(onClick = { vm.refreshEvents() }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Refresh, contentDescription = "تحديث الأحداث", tint = PrimarySky)
            }
        }

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("لا توجد إنذارات أو عمليات مسجلة بعد.", color = TextMuted)
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(filtered, key = { it.id }) { ev ->
                    AlertItemCard(ev, vm) { zoomed = it }
                }
            }
        }
    }

    zoomed?.let { bmp ->
        Dialog(onDismissRequest = { zoomed = null }) {
            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = CardBg)) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "صورة الإنذار",
                    modifier = Modifier.fillMaxWidth().clickable { zoomed = null },
                    contentScale = ContentScale.FillWidth
                )
            }
        }
    }
}

@Composable
private fun AlertItemCard(ev: GuardEvent, vm: MainViewModel, onZoom: (Bitmap) -> Unit) {
    val isThief = ev.eventType == "thief_alert"
    var bmp by remember(ev.snapshotFilename) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(ev.snapshotFilename) {
        val name = ev.snapshotFilename
        if (!name.isNullOrBlank()) bmp = vm.loadSnapshot(name)
    }

    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    val dateStr = fmt.format(Date((ev.createdAt * 1000).toLong()))

    SimpleCard(
        containerColor = if (isThief) Color(0xFF3B1219) else CardBg,
        borderColor = if (isThief) AlertRed else BorderSoft
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                imageVector = if (isThief) Icons.Rounded.Warning else Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = if (isThief) AlertRed else PrimaryGreen,
                modifier = Modifier.size(18.dp)
            )
            Text(ev.message, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextMain)
        }
        Text(dateStr, fontSize = 12.sp, color = TextMuted)
        bmp?.let { img ->
            Image(
                bitmap = img.asImageBitmap(),
                contentDescription = "صورة الإنذار",
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onZoom(img) },
                contentScale = ContentScale.Crop
            )
        }
    }
}

@Composable
fun SimpleCamerasWizardTab(
    vm: MainViewModel,
    status: ServerStatus,
    onDoneGoLive: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val presets by vm.cameraPresets.collectAsState()
    val testResult by vm.cameraTestResult.collectAsState()
    val isTesting by vm.testingCamera.collectAsState()
    val localSaved by vm.localUrl.collectAsState()
    val remoteSaved by vm.remoteUrl.collectAsState()
    val modeSaved by vm.mode.collectAsState()
    val autoRefresh by vm.autoRefreshEnabled.collectAsState()

    // Guided 3-step Wizard State (max 1-2 inputs per step!)
    var wizardStep by remember { mutableIntStateOf(1) }
    var chosenRole by remember { mutableStateOf("count") }
    var camSourceType by remember { mutableStateOf("cctv") } // "cctv" | "phone_cam" | "media"
    var chosenBrandId by remember { mutableStateOf("hikvision") }

    var camIp by remember { mutableStateOf("192.168.1.64") }
    var camPass by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var showExtraCctv by remember { mutableStateOf(false) }
    var camName by remember { mutableStateOf("كاميرا القطيع") }
    var camUser by remember { mutableStateOf("admin") }
    var camPort by remember { mutableStateOf("554") }
    var camChannel by remember { mutableStateOf("1") }
    var createNew by remember { mutableStateOf(true) }

    var showAdvancedNet by remember { mutableStateOf(false) }
    var localInput by remember(localSaved) { mutableStateOf(localSaved) }
    var remoteInput by remember(remoteSaved) { mutableStateOf(remoteSaved) }
    var selectedMode by remember(modeSaved) { mutableStateOf(modeSaved) }
    var manualSource by remember(status.videoSource) { mutableStateOf(status.videoSource) }
    var roiSlider by remember(status.roiYMin) { mutableFloatStateOf(status.roiYMin.toFloat()) }

    val mediaUploadLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val cid = status.cameras.firstOrNull()?.id ?: "cam_1"
            vm.uploadMediaFromPhoneUri(cid, uri)
            onDoneGoLive()
        }
    }

    val fallbackBrands = remember {
        listOf(
            CameraPreset("hikvision", "Hikvision / HiLook", 554, "admin", true, "أدخل عنوان IP الجهاز وكلمة المرور"),
            CameraPreset("dahua_imou", "Dahua / IMOU", 554, "admin", true, "كلمة المرور في IMOU مكتوبة على ملصق الكاميرا"),
            CameraPreset("ezviz", "EZVIZ", 554, "admin", false, "فعّل RTSP في تطبيق EZVIZ ثم ضع رمز التحقق"),
            CameraPreset("tapo", "TP-Link Tapo", 554, "", false, "استعمل حساب الكاميرا المنشأ من تطبيق Tapo"),
            CameraPreset("yoosee_onvif", "كاميرا صينية / Yoosee", 554, "admin", false, "فعّل ONVIF/RTSP في إعدادات الكاميرا")
        )
    }
    val cctvBrands = remember(presets) {
        val list = presets.filter { it.id != "ip_webcam" }
        list.ifEmpty { fallbackBrands }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Step Indicator Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("ربط كاميرا جديدة", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = TextMain)
            Surface(color = PrimarySky.copy(alpha = 0.16f), shape = RoundedCornerShape(10.dp)) {
                Text(
                    "الخطوة $wizardStep من 3",
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    color = PrimarySky,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // STEP 1: Choose Goal (0 text inputs!)
        if (wizardStep == 1) {
            SimpleCard {
                Text("1. ماذا تريد أن تفعل هذه الكاميرا؟", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextMain)

                listOf(
                    Triple("gate", "عدّ دخول الباب بالفيديو (مجاني)", "يسجّل فيديو عند دخول الغنم ويحسب الصافي بدون تكلفة Modal"),
                    Triple("count", "عدّ القطيع بالصورة", "تعدّ القطيع داخل الزريبة بصورة واحدة عالية الدقة"),
                    Triple("thief", "حراسة من السارق فقط", "تراقب الحظيرة وترسل إنذاراً فورياً عند دخول شخص"),
                    Triple("both", "العدّ والحراسة معاً", "تقوم بالوظيفتين معاً من نفس الكاميرا")
                ).forEach { (roleId, title, desc) ->
                    val selected = chosenRole == roleId
                    Surface(
                        onClick = {
                            chosenRole = roleId
                            camName = when (roleId) {
                                "gate" -> "كاميرا الباب"
                                "count" -> "كاميرا القطيع"
                                "thief" -> "كاميرا الحراسة"
                                else -> "الكاميرا الشاملة"
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) PrimaryGreen.copy(alpha = 0.16f) else CardAccentBg,
                        border = BorderStroke(1.dp, if (selected) PrimaryGreen else BorderSoft),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = TextMain)
                                Text(desc, fontSize = 12.sp, color = TextMuted)
                            }
                            if (selected) Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = PrimaryGreen)
                        }
                    }
                }

                Button(
                    onClick = { wizardStep = 2 },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 50.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("التالي", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
        }

        // STEP 2: Minimal Inputs (1-2 fields max!)
        if (wizardStep == 2) {
            SimpleCard {
                Text("2. اختر نوع الكاميرا أو التجربة", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextMain)

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = camSourceType == "cctv",
                        onClick = { camSourceType = "cctv"; camPort = "554" },
                        modifier = Modifier.weight(1f),
                        label = { Text("كاميرا مراقبة", fontSize = 12.sp) }
                    )
                    FilterChip(
                        selected = camSourceType == "phone_cam",
                        onClick = { camSourceType = "phone_cam"; camPort = "8080" },
                        modifier = Modifier.weight(1f),
                        label = { Text("هاتف قديم", fontSize = 12.sp) }
                    )
                    FilterChip(
                        selected = camSourceType == "media",
                        onClick = { camSourceType = "media" },
                        modifier = Modifier.weight(1f),
                        label = { Text("صورة/فيديو", fontSize = 12.sp) }
                    )
                }

                if (camSourceType == "cctv") {
                    Text("ماركة الكاميرا:", fontSize = 12.sp, color = TextMuted)
                    cctvBrands.chunked(2).forEach { pair ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { b ->
                                FilterChip(
                                    selected = chosenBrandId == b.id,
                                    onClick = {
                                        chosenBrandId = b.id
                                        camPort = b.defaultPort.toString()
                                        camUser = b.defaultUser
                                    },
                                    modifier = Modifier.weight(1f),
                                    label = {
                                        val cleanBrand = b.name
                                            .replace("كاميرات صينية عامة / ", "")
                                            .substringBefore(" (")
                                        Text(cleanBrand, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }

                    OutlinedTextField(
                        value = camIp,
                        onValueChange = { camIp = it },
                        label = { Text("عنوان IP الكاميرا (مثال: 192.168.1.64)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    OutlinedTextField(
                        value = camPass,
                        onValueChange = { camPass = it },
                        label = { Text("كلمة المرور") },
                        visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showPass = !showPass }) {
                                Text(if (showPass) "إخفاء" else "إظهار", fontSize = 11.sp)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )

                    TextButton(onClick = { showExtraCctv = !showExtraCctv }) {
                        Text(if (showExtraCctv) "إخفاء التفاصيل الإضافية" else "تفاصيل إضافية (الاسم، المستخدم، القناة)")
                    }

                    AnimatedVisibility(visible = showExtraCctv) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = camName,
                                onValueChange = { camName = it },
                                label = { Text("اسم الكاميرا") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = camUser,
                                    onValueChange = { camUser = it },
                                    label = { Text("المستخدم") },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = camChannel,
                                    onValueChange = { camChannel = it },
                                    label = { Text("القناة") },
                                    modifier = Modifier.weight(0.6f),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = camPort,
                                    onValueChange = { camPort = it },
                                    label = { Text("المنفذ") },
                                    modifier = Modifier.weight(0.6f),
                                    singleLine = true
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = createNew,
                                    onClick = { createNew = true },
                                    label = { Text("إضافة ككاميرا جديدة", fontSize = 12.sp) }
                                )
                                FilterChip(
                                    selected = !createNew,
                                    onClick = { createNew = false },
                                    label = { Text("تحديث الكاميرا الرئيسية", fontSize = 12.sp) }
                                )
                            }
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { wizardStep = 1 },
                            modifier = Modifier.weight(0.8f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("السابق")
                        }
                        Button(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                vm.testAndConnectCamera(
                                    brand = chosenBrandId,
                                    ip = camIp,
                                    port = camPort.toIntOrNull() ?: 554,
                                    username = camUser,
                                    password = camPass,
                                    channel = camChannel.toIntOrNull() ?: 1,
                                    quality = "main",
                                    applyImmediately = true,
                                    role = chosenRole,
                                    cameraName = camName,
                                    createNew = createNew
                                )
                                wizardStep = 3
                            },
                            enabled = !isTesting,
                            modifier = Modifier.weight(1.4f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(if (isTesting) "جاري الفحص..." else "ربط الكاميرا الآن", fontWeight = FontWeight.Bold)
                        }
                    }
                } else if (camSourceType == "phone_cam") {
                    Text(
                        "ثبّت تطبيق IP Webcam على هاتف قديم، اضغط Start Server ثم أدخل عنوان IP الظاهر على شاشته:",
                        fontSize = 13.sp,
                        color = TextMuted
                    )
                    OutlinedTextField(
                        value = camIp,
                        onValueChange = { camIp = it },
                        label = { Text("عنوان IP الهاتف (مثال: 192.168.1.50)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { wizardStep = 1 },
                            modifier = Modifier.weight(0.8f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("السابق")
                        }
                        Button(
                            onClick = {
                                vm.testAndConnectCamera(
                                    brand = "ip_webcam",
                                    ip = camIp,
                                    port = 8080,
                                    username = "",
                                    password = "",
                                    channel = 1,
                                    quality = "main",
                                    applyImmediately = true,
                                    role = chosenRole,
                                    cameraName = camName,
                                    createNew = createNew
                                )
                                wizardStep = 3
                            },
                            enabled = !isTesting,
                            modifier = Modifier.weight(1.4f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("ربط الهاتف الآن", fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    Text(
                        "اختر صورة أو فيديو من هاتفك لتجربة العدّ أو الحراسة فوراً بدون أي كاميرا خارجية:",
                        fontSize = 13.sp,
                        color = TextMuted
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { wizardStep = 1 },
                            modifier = Modifier.weight(0.8f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("السابق")
                        }
                        Button(
                            onClick = { mediaUploadLauncher.launch("*/*") },
                            modifier = Modifier.weight(1.4f).defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("اختيار صورة أو فيديو", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // STEP 3: Clear Result Feedback
        if (wizardStep == 3) {
            SimpleCard(
                containerColor = when {
                    isTesting -> CardBg
                    testResult?.ok == true -> Color(0xFF0A2E1A)
                    else -> Color(0xFF3A1219)
                },
                borderColor = when {
                    isTesting -> BorderSoft
                    testResult?.ok == true -> PrimaryGreen
                    else -> AlertRed
                }
            ) {
                Text("3. نتيجة فحص الكاميرا", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextMain)
                when {
                    isTesting -> {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                            Text("جاري الاتصال بالكاميرا والتحقق من البث...", fontSize = 14.sp, color = TextMuted)
                        }
                    }
                    testResult != null -> {
                        Text(testResult!!.message, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextMain)
                        if (testResult!!.ok) {
                            Button(
                                onClick = onDoneGoLive,
                                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                            ) {
                                Text("عرض الكاميرا الآن", fontWeight = FontWeight.Bold)
                            }
                        } else {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(
                                    onClick = { wizardStep = 2 },
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("تعديل البيانات")
                                }
                                Button(
                                    onClick = { mediaUploadLauncher.launch("*/*") },
                                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text("جرب بصورة")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Collapsible Advanced Settings (Hidden by default so daily use stays clean!)
        SimpleCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showAdvancedNet = !showAdvancedNet },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.SettingsEthernet, contentDescription = null, tint = TextMuted)
                    Text("إعدادات متقدمة (عنوان السيرفر والرابط اليدوي)", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextMain)
                }
                Icon(
                    imageVector = if (showAdvancedNet) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = TextMuted
                )
            }

            AnimatedVisibility(visible = showAdvancedNet) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HorizontalDivider(color = BorderSoft)

                    OutlinedTextField(
                        value = localInput,
                        onValueChange = { localInput = it },
                        label = { Text("العنوان المحلي (Wi-Fi)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = remoteInput,
                        onValueChange = { remoteInput = it },
                        label = { Text("رابط الإنترنت (Render)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = selectedMode == ConnectionMode.REMOTE,
                            onClick = { selectedMode = ConnectionMode.REMOTE },
                            label = { Text("عبر الإنترنت") }
                        )
                        FilterChip(
                            selected = selectedMode == ConnectionMode.LOCAL,
                            onClick = { selectedMode = ConnectionMode.LOCAL },
                            label = { Text("محلي Wi-Fi") }
                        )
                    }
                    Button(
                        onClick = { vm.saveConnection(localInput, remoteInput, selectedMode) },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 46.dp)
                    ) {
                        Text("حفظ الاتصال")
                    }

                    HorizontalDivider(color = BorderSoft)

                    OutlinedTextField(
                        value = manualSource,
                        onValueChange = { manualSource = it },
                        label = { Text("رابط بث يدوي RTSP/HTTP") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    OutlinedButton(
                        onClick = { vm.updateServerSource(manualSource, "") },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp)
                    ) {
                        Text("تشغيل الرابط اليدوي")
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("تحديث تلقائي كل 10 ثوانٍ", fontSize = 13.sp, color = TextMain)
                            Text("يبقي عدد الغنم والإنذارات محدثة تلقائياً", fontSize = 11.sp, color = TextMuted)
                        }
                        Switch(
                            checked = autoRefresh,
                            onCheckedChange = { vm.toggleAutoRefresh(it) }
                        )
                    }

                    HorizontalDivider(color = BorderSoft)

                    Text("تجاهل أعلى الصورة (السماء): ${(roiSlider * 100).roundToInt()}%", fontSize = 12.sp, color = TextMuted)
                    Slider(
                        value = roiSlider,
                        onValueChange = { roiSlider = it },
                        onValueChangeFinished = { vm.setCountingMode(roiYMin = roiSlider.toDouble()) },
                        valueRange = 0f..0.6f
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
