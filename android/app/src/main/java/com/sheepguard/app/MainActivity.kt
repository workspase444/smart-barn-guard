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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.sheepguard.app.data.CameraPreset
import com.sheepguard.app.data.ConnectionMode
import com.sheepguard.app.data.GuardEvent
import com.sheepguard.app.data.NormPoint
import com.sheepguard.app.data.ServerStatus
import com.sheepguard.app.ui.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// UI/UX Pro Max Dark OLED + High-Contrast Semantic Tokens
private val BgOled = Color(0xFF050A14)
private val NavBarBg = Color(0xFF0B1324)
private val SurfaceCard = Color(0xFF0F192D)
private val SurfaceHero = Color(0xFF142442)
private val BorderVisible = Color(0xFF243757)
private val TextHigh = Color(0xFFF8FAFC)      // >= 14:1 contrast on SurfaceCard
private val TextSecondary = Color(0xFFCBD5E1) // >= 9:1 contrast on SurfaceCard
private val AccentEmerald = Color(0xFF22C55E)
private val AccentCyan = Color(0xFF38BDF8)
private val AccentGold = Color(0xFFF59E0B)
private val AccentDanger = Color(0xFFEF4444)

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
                        primary = AccentCyan,
                        secondary = AccentEmerald,
                        background = BgOled,
                        surface = SurfaceCard,
                        surfaceVariant = SurfaceHero,
                        onBackground = TextHigh,
                        onSurface = TextHigh,
                        onSurfaceVariant = TextSecondary,
                        error = AccentDanger
                    )
                ) {
                    SheepGuardApp(vm)
                }
            }
        }
    }
}

private fun translateStatus(raw: String): String = when (raw) {
    "running" -> "تعمل وتراقب الآن"
    "on_demand_ready" -> "جاهزة للعدّ عند الطلب (Modal)"
    "counted_on_demand" -> "تم العدّ عند الطلب"
    "disabled" -> "متوقفة مؤقتاً"
    "no_source" -> "لم يتم اختيار مصدر"
    "connecting" -> "جاري الاتصال..."
    "reconnecting" -> "إعادة الاتصال..."
    "source_error" -> "تعذّر فتح البث"
    "idle" -> "في وضع الاستعداد"
    else -> raw
}

private fun translateRole(role: String): String = when (role.lowercase()) {
    "count", "barn" -> "عدّ فقط (عند الطلب)"
    "thief", "gate" -> "حراسة وسرقة (24/7)"
    "off" -> "معطّلة"
    else -> "عدّ + حراسة"
}

@Composable
private fun GuardCard(
    modifier: Modifier = Modifier,
    containerColor: Color = SurfaceCard,
    borderColor: Color = BorderVisible,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
private fun SectionHeader(icon: ImageVector, title: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(imageVector = icon, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(20.dp))
            Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = TextHigh)
        }
        if (actionLabel != null && onAction != null) {
            TextButton(
                onClick = onAction,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(actionLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheepGuardApp(vm: MainViewModel) {
    val ctx = LocalContext.current
    val status by vm.status.collectAsState()
    val connected by vm.connected.collectAsState()
    val mode by vm.mode.collectAsState()
    val events by vm.events.collectAsState()
    val toastMsg by vm.toastMessage.collectAsState()
    val countingOnDemand by vm.countingOnDemand.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }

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
        if (selectedTab == 1) {
            vm.startLiveStream()
        } else {
            vm.stopLiveStream()
        }
    }

    val statusDotColor by animateColorAsState(
        targetValue = if (connected) AccentEmerald else AccentGold,
        animationSpec = tween(220),
        label = "statusDot"
    )

    Scaffold(
        containerColor = BgOled,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = NavBarBg),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(statusDotColor)
                        )
                        Column {
                            Text(
                                "حارس الزريبة الذكي",
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                color = TextHigh,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (connected) {
                                    if (mode == ConnectionMode.LOCAL) "متصل بالشبكة المحلية (Wi-Fi)" else "متصل عن بُعد (Render + Modal)"
                                } else {
                                    "غير متصل بالسيرفر — جاري المحاولة"
                                },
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
                            val next = if (mode == ConnectionMode.LOCAL) ConnectionMode.REMOTE else ConnectionMode.LOCAL
                            vm.switchMode(next)
                        },
                        modifier = Modifier.padding(end = 8.dp).defaultMinSize(minHeight = 40.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = if (mode == ConnectionMode.LOCAL) Icons.Rounded.Cloud else Icons.Rounded.Wifi,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (mode == ConnectionMode.LOCAL) "للإنترنت" else "للمحلي", fontSize = 12.sp)
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = NavBarBg,
                tonalElevation = 0.dp,
                windowInsets = NavigationBarDefaults.windowInsets
            ) {
                val navItems = listOf(
                    Triple(0, Icons.Rounded.Dashboard, "الرئيسية"),
                    Triple(1, Icons.Rounded.Videocam, "الكاميرا"),
                    Triple(2, Icons.Rounded.NotificationsActive, "الإنذارات"),
                    Triple(3, Icons.Rounded.Settings, "الإعدادات")
                )
                navItems.forEach { (idx, icon, label) ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = {
                            selectedTab = idx
                            if (idx == 2) vm.refreshEvents()
                        },
                        icon = { Icon(imageVector = icon, contentDescription = label, modifier = Modifier.size(22.dp)) },
                        label = {
                            Text(
                                label,
                                fontSize = 11.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = AccentCyan,
                            selectedTextColor = AccentCyan,
                            unselectedIconColor = TextSecondary,
                            unselectedTextColor = TextSecondary,
                            indicatorColor = AccentCyan.copy(alpha = 0.16f)
                        )
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(BgOled)
                .padding(padding)
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            when (selectedTab) {
                0 -> DashboardTab(
                    vm = vm,
                    status = status,
                    countingOnDemand = countingOnDemand,
                    onOpenCameraSetup = { selectedTab = 3 },
                    onOpenLive = { camId ->
                        if (camId != null) vm.selectCamera(camId)
                        selectedTab = 1
                    }
                )
                1 -> LiveCameraTab(vm, status)
                2 -> EventsTab(events, vm)
                3 -> CameraSetupAndSettingsTab(vm)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardTab(
    vm: MainViewModel,
    status: ServerStatus,
    countingOnDemand: Boolean,
    onOpenCameraSetup: () -> Unit,
    onOpenLive: (String?) -> Unit
) {
    val photoResult by vm.lastPhotoCountResult.collectAsState()
    val imageCountLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            vm.countImageFromPhoneUri(uri, useSahi = true)
        }
    }
    var roiSlider by remember(status.roiYMin) { mutableFloatStateOf(status.roiYMin.toFloat()) }

    val globalGuardBg by animateColorAsState(
        targetValue = if (status.armed) Color(0xFF2B1018) else SurfaceCard,
        animationSpec = tween(220),
        label = "globalGuardBg"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        AnimatedVisibility(visible = status.intruderActive) {
            GuardCard(
                containerColor = Color(0xFF7F1D1D),
                borderColor = AccentDanger
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                    Text(
                        "تنبيه عاجل: تم رصد شخص داخل الحظيرة الآن!",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                }
            }
        }

        // Hero Sheep Count Card
        GuardCard(
            containerColor = SurfaceHero,
            borderColor = Color(0xFF2E4B78)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("إجمالي الغنم المرصودة", fontSize = 13.sp, color = TextSecondary)
                    Text(
                        text = "${status.liveSheep} رأس",
                        fontSize = 36.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = AccentCyan
                    )
                }
                Button(
                    onClick = { onOpenLive(null) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.Videocam, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("عرض البث", fontWeight = FontWeight.Bold)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { vm.triggerOnDemandCount(null, true) },
                    enabled = !countingOnDemand,
                    modifier = Modifier.weight(1.3f).defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCyan)
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = Color(0xFF06101F),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (countingOnDemand) "جاري العدّ..." else "عدّ الآن (SAHI)",
                        color = Color(0xFF06101F),
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1
                    )
                }
                OutlinedButton(
                    onClick = { imageCountLauncher.launch("image/*") },
                    enabled = !countingOnDemand,
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("عدّ صورة", fontSize = 12.sp, maxLines = 1)
                }
            }

            photoResult?.let { pr ->
                Surface(
                    color = if (pr.ok) Color(0xFF052E16) else Color(0xFF450A0A),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "نتيجة صورة الهاتف: ${pr.message}",
                        modifier = Modifier.padding(12.dp),
                        fontSize = 13.sp,
                        color = TextHigh
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.Speed, contentDescription = null, tint = AccentEmerald, modifier = Modifier.size(16.dp))
                Text(
                    text = translateStatus(status.status) + if (status.lastInferenceMs > 0) " • ${status.lastInferenceMs.toInt()} ms" else "",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
            }

            if (status.status == "no_source") {
                OutlinedButton(
                    onClick = onOpenCameraSetup,
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("ربط كاميرا الحظيرة الآن")
                }
            }
        }

        // Connected Cameras Full Control Section
        if (status.cameras.isNotEmpty()) {
            SectionHeader(
                icon = Icons.Rounded.LinkedCamera,
                title = "الكاميرات والتحكم الكامل (${status.cameras.size})",
                actionLabel = "+ إضافة كاميرا",
                onAction = onOpenCameraSetup
            )

            status.cameras.forEach { cam ->
                GuardCard(
                    containerColor = if (cam.intruderActive) Color(0xFF3F1219) else SurfaceCard,
                    borderColor = if (cam.intruderActive) AccentDanger else BorderVisible
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(cam.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = TextHigh)
                            Text(
                                "${translateRole(cam.role)} • ${translateStatus(cam.status)}",
                                fontSize = 12.sp,
                                color = TextSecondary
                            )
                        }
                        Surface(
                            color = AccentCyan.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                "${cam.liveSheep} رأس",
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                fontWeight = FontWeight.Bold,
                                color = AccentCyan,
                                fontSize = 13.sp
                            )
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            "count" to "عدّ فقط (طلب)",
                            "thief" to "سرقة فقط",
                            "both" to "كلاهما",
                            "off" to "إيقاف"
                        ).forEach { (roleId, label) ->
                            FilterChip(
                                selected = cam.role == roleId,
                                onClick = { vm.setCameraRole(cam.id, roleId) },
                                modifier = Modifier.defaultMinSize(minHeight = 40.dp),
                                label = { Text(label, fontSize = 12.sp) }
                            )
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { vm.toggleCameraArmed(cam.id, !cam.armed) },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = if (cam.armed) Color(0xFF451A22) else Color(0xFF1E293B)
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = if (cam.armed) Icons.Rounded.Shield else Icons.Rounded.RemoveModerator,
                                contentDescription = null,
                                tint = if (cam.armed) Color(0xFFFCA5A5) else TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (cam.armed) "الحراسة مفعّلة" else "حراسة متوقفة",
                                fontSize = 12.sp,
                                color = if (cam.armed) Color(0xFFFCA5A5) else TextSecondary
                            )
                        }

                        if (cam.role != "thief" && cam.role != "off") {
                            OutlinedButton(
                                onClick = { vm.triggerOnDemandCount(cam.id, true) },
                                enabled = !countingOnDemand,
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("عدّ الآن", fontSize = 12.sp)
                            }
                        }

                        OutlinedButton(
                            onClick = { onOpenLive(cam.id) },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("بث وحدود", fontSize = 12.sp)
                        }

                        OutlinedButton(
                            onClick = { vm.resetCameraCounts(cam.id) },
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("تصفير", fontSize = 12.sp)
                        }

                        if (status.cameras.size > 1) {
                            OutlinedButton(
                                onClick = { vm.deleteCamera(cam.id) },
                                modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = AccentDanger),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("حذف", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }

        // Gate Balance Row
        SectionHeader(icon = Icons.Rounded.SwapHoriz, title = "حساب البوابة اليومي (الداخل − الخارج)")
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatBox("دخلوا", "${status.sheepIn}", AccentEmerald, Modifier.weight(1f))
            StatBox("خرجوا", "${status.sheepOut}", AccentGold, Modifier.weight(1f))
            StatBox("الرصيد", "${status.barnBalance}", AccentCyan, Modifier.weight(1f))
        }

        // Global Guard Mode Card
        GuardCard(
            containerColor = globalGuardBg,
            borderColor = if (status.armed) Color(0xFF7F1D1D) else BorderVisible
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Security,
                    contentDescription = null,
                    tint = if (status.armed) Color(0xFFFCA5A5) else TextSecondary
                )
                Text(
                    if (status.armed) "الحماية العامة من السارق: مفعّلة" else "الحماية العامة من السارق: متوقفة",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = if (status.armed) Color(0xFFFCA5A5) else TextHigh
                )
            }
            Text(
                "عند تفعيلها يصلك إشعار فوري مع لقطة صورة عند دخول أي شخص للمنطقة المحمية.",
                fontSize = 12.sp,
                color = TextSecondary
            )
            Button(
                onClick = { vm.toggleArmed() },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (status.armed) AccentDanger else AccentEmerald
                )
            ) {
                Text(
                    if (status.armed) "إيقاف الحراسة لكل الكاميرات" else "تفعيل الحراسة لكل الكاميرات",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // AI & Display Settings Card
        GuardCard {
            SectionHeader(icon = Icons.Rounded.Tune, title = "إعدادات الذكاء وطريقة العرض")

            Row(
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("العدّ النقطي (نقطة على كل خروف)", fontWeight = FontWeight.Medium, color = TextHigh)
                    Text("أوضح للعين في القطعان الكبيرة", fontSize = 12.sp, color = TextSecondary)
                }
                Switch(
                    checked = status.pointMode,
                    onCheckedChange = { vm.setCountingMode(pointMode = it) }
                )
            }

            HorizontalDivider(color = BorderVisible)

            Row(
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("عدّ القطيع الكثيف جداً (SAHI)", fontWeight = FontWeight.Medium, color = TextHigh)
                    Text("يقطّع الصورة لشرائح لعدّ الغنم البعيدة", fontSize = 12.sp, color = TextSecondary)
                }
                Switch(
                    checked = status.denseFlockMode,
                    onCheckedChange = { vm.setCountingMode(denseFlockMode = it) }
                )
            }

            HorizontalDivider(color = BorderVisible)

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "استبعاد أعلى الصورة / السماء: ${(roiSlider * 100).roundToInt()}%",
                    fontSize = 13.sp,
                    color = TextHigh
                )
                Slider(
                    value = roiSlider,
                    onValueChange = { roiSlider = it },
                    onValueChangeFinished = { vm.setCountingMode(roiYMin = roiSlider.toDouble()) },
                    valueRange = 0f..0.6f
                )
            }

            HorizontalDivider(color = BorderVisible)
            Text("محرك السيرفر النشط:", fontSize = 12.sp, color = TextSecondary)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = status.detectorBackend == "gpu_rtdetr",
                    onClick = { vm.setCountingMode(detectorBackend = "gpu_rtdetr") },
                    label = { Text("RT-DETR GPU", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = status.detectorBackend == "gpu_yolo11m",
                    onClick = { vm.setCountingMode(detectorBackend = "gpu_yolo11m") },
                    label = { Text("YOLO11m GPU", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = status.detectorBackend == "onnx_cpu",
                    onClick = { vm.setCountingMode(detectorBackend = "onnx_cpu") },
                    label = { Text("CPU خفيف", fontSize = 12.sp) }
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { vm.resetCounts() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Text("تصفير البوابة")
            }
            OutlinedButton(
                onClick = { vm.reconnect() },
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("تحديث الاتصال")
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun StatBox(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        border = BorderStroke(1.dp, BorderVisible)
    ) {
        Column(modifier = Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 12.sp, color = TextSecondary, maxLines = 1)
            Spacer(Modifier.height(4.dp))
            Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = color)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveCameraTab(vm: MainViewModel, status: ServerStatus) {
    val frame by vm.liveFrame.collectAsState()
    val err by vm.streamError.collectAsState()
    val selectedCamId by vm.selectedCamId.collectAsState()
    val countingOnDemand by vm.countingOnDemand.collectAsState()

    val activeCam = status.cameras.find { it.id == selectedCamId } ?: status.cameras.firstOrNull()

    var drawMode by remember { mutableStateOf("none") }
    var gatePts by remember(selectedCamId) { mutableStateOf<List<NormPoint>>(emptyList()) }
    var roiPts by remember(selectedCamId) { mutableStateOf<List<NormPoint>>(emptyList()) }
    var boxSize by remember { mutableStateOf(IntSize(1, 1)) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (status.cameras.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                status.cameras.forEach { cam ->
                    FilterChip(
                        selected = cam.id == (activeCam?.id ?: selectedCamId),
                        onClick = { vm.selectCamera(cam.id) },
                        modifier = Modifier.defaultMinSize(minHeight = 40.dp),
                        label = { Text("${cam.name} (${cam.liveSheep})", fontSize = 12.sp) }
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "المرصود: ${activeCam?.liveSheep ?: status.liveSheep} رأس",
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                color = AccentCyan
            )
            Button(
                onClick = { vm.triggerOnDemandCount(activeCam?.id ?: selectedCamId, true) },
                enabled = !countingOnDemand,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (countingOnDemand) "عدّ..." else "عدّ الآن (SAHI)", fontSize = 12.sp)
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val ptMode = activeCam?.pointMode ?: status.pointMode
            val sahiMode = activeCam?.denseFlockMode ?: status.denseFlockMode
            val armedCam = activeCam?.armed ?: status.armed
            val targetId = activeCam?.id ?: selectedCamId

            FilterChip(
                selected = ptMode,
                onClick = { vm.setCameraCountingMode(targetId, pointMode = !ptMode) },
                label = { Text(if (ptMode) "عرض نقطي" else "عرض مربعات", fontSize = 12.sp) }
            )
            FilterChip(
                selected = sahiMode,
                onClick = { vm.setCameraCountingMode(targetId, denseFlockMode = !sahiMode) },
                label = { Text("SAHI", fontSize = 12.sp) }
            )
            FilterChip(
                selected = armedCam,
                onClick = { vm.toggleCameraArmed(targetId, !armedCam) },
                label = { Text(if (armedCam) "الحراسة مفعّلة" else "الحراسة متوقفة", fontSize = 12.sp) }
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(16.dp))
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
                    contentDescription = "البث المباشر للكاميرا",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds
                )
            } else {
                Text(err ?: "جاري تحميل البث المباشر...", color = Color.White, fontSize = 13.sp)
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
                            for (i in 1 until roiPts.size) {
                                lineTo(roiPts[i].x * w, roiPts[i].y * h)
                            }
                            if (roiPts.size >= 3) close()
                        }
                        drawPath(path, color = Color(0xFFF43F5E), style = Stroke(width = 3.dp.toPx()))
                    }
                }
            }
        }

        GuardCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.EditLocationAlt, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(18.dp))
                Text(
                    when (drawMode) {
                        "gate" -> "انقر نقطتين على الفيديو لتحديد خط البوابة"
                        "roi" -> "انقر زوايا المنطقة المحمية ثم اضغط حفظ"
                        else -> "رسم خط البوابة أو منطقة السرقة على الفيديو"
                    },
                    fontSize = 13.sp,
                    color = if (drawMode == "none") TextSecondary else AccentCyan
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = drawMode == "gate",
                    onClick = {
                        drawMode = if (drawMode == "gate") "none" else "gate"
                        gatePts = emptyList()
                    },
                    label = { Text("خط البوابة", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = drawMode == "roi",
                    onClick = { drawMode = if (drawMode == "roi") "none" else "roi" },
                    label = { Text("منطقة الحراسة", fontSize = 12.sp) }
                )
                if (gatePts.size == 2 || roiPts.size >= 3) {
                    Button(
                        onClick = {
                            val targetId = activeCam?.id ?: selectedCamId
                            vm.saveCameraZones(
                                targetId,
                                gatePts.getOrNull(0),
                                gatePts.getOrNull(1),
                                roiPts
                            )
                            drawMode = "none"
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                    ) {
                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("حفظ الحدود", fontSize = 12.sp)
                    }
                }
                OutlinedButton(
                    onClick = {
                        val targetId = activeCam?.id ?: selectedCamId
                        gatePts = emptyList()
                        roiPts = emptyList()
                        drawMode = "none"
                        vm.saveCameraZones(targetId, null, null, emptyList())
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 40.dp)
                ) {
                    Icon(Icons.Rounded.Clear, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("مسح الحدود", fontSize = 12.sp)
                }
            }
        }

        GuardCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("الداخل: ${activeCam?.sheepIn ?: status.sheepIn} | الخارج: ${activeCam?.sheepOut ?: status.sheepOut}", fontSize = 13.sp, color = TextHigh)
                Text(
                    if (activeCam?.armed ?: status.armed) "الحراسة مفعّلة" else "الحراسة متوقفة",
                    fontSize = 13.sp,
                    color = if (activeCam?.armed ?: status.armed) Color(0xFFFCA5A5) else TextSecondary
                )
            }
        }

        Button(
            onClick = { vm.stopLiveStream(); vm.startLiveStream() },
            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
            shape = RoundedCornerShape(12.dp)
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("إعادة تحديث البث المباشر")
        }
        Spacer(Modifier.height(24.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EventsTab(events: List<GuardEvent>, vm: MainViewModel) {
    var filter by remember { mutableStateOf("ALL") }
    var zoomedImage by remember { mutableStateOf<Bitmap?>(null) }

    val filtered = remember(events, filter) {
        when (filter) {
            "THIEF" -> events.filter { it.eventType == "thief_alert" }
            "SHEEP" -> events.filter {
                it.eventType == "sheep_in" || it.eventType == "sheep_out" || it.eventType == "sheep_count"
            }
            else -> events
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(selected = filter == "ALL", onClick = { filter = "ALL" }, label = { Text("الكل") })
            FilterChip(selected = filter == "THIEF", onClick = { filter = "THIEF" }, label = { Text("إنذارات السرقة") })
            FilterChip(selected = filter == "SHEEP", onClick = { filter = "SHEEP" }, label = { Text("العدّ والحركة") })
            OutlinedButton(
                onClick = { vm.refreshEvents() },
                modifier = Modifier.defaultMinSize(minHeight = 40.dp)
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("تحديث", fontSize = 12.sp)
            }
        }

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("لا توجد أحداث مسجلة بعد.", color = TextSecondary)
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(filtered, key = { it.id }) { ev ->
                    EventRow(ev, vm) { bmp -> zoomedImage = bmp }
                }
            }
        }
    }

    zoomedImage?.let { bmp ->
        Dialog(onDismissRequest = { zoomedImage = null }) {
            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = SurfaceCard)) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "لقطة الحدث مكبّرة",
                    modifier = Modifier.fillMaxWidth().clickable { zoomedImage = null },
                    contentScale = ContentScale.FillWidth
                )
            }
        }
    }
}

@Composable
fun EventRow(ev: GuardEvent, vm: MainViewModel, onImageClick: (Bitmap) -> Unit) {
    val isThief = ev.eventType == "thief_alert"
    var bmp by remember(ev.snapshotFilename) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(ev.snapshotFilename) {
        val name = ev.snapshotFilename
        if (!name.isNullOrBlank()) {
            bmp = vm.loadSnapshot(name)
        }
    }

    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    val dateStr = fmt.format(Date((ev.createdAt * 1000).toLong()))

    GuardCard(
        containerColor = if (isThief) Color(0xFF3F1219) else SurfaceCard,
        borderColor = if (isThief) AccentDanger else BorderVisible
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                imageVector = if (isThief) Icons.Rounded.Warning else Icons.Rounded.Info,
                contentDescription = null,
                tint = if (isThief) AccentDanger else AccentCyan,
                modifier = Modifier.size(18.dp)
            )
            Text(ev.message, fontWeight = FontWeight.Bold, color = TextHigh, fontSize = 14.sp)
        }
        Text(dateStr, fontSize = 12.sp, color = TextSecondary)
        bmp?.let { img ->
            Image(
                bitmap = img.asImageBitmap(),
                contentDescription = "لقطة الحدث",
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onImageClick(img) },
                contentScale = ContentScale.Crop
            )
            Text("اضغط على الصورة للتكبير", fontSize = 11.sp, color = TextSecondary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CameraSetupAndSettingsTab(vm: MainViewModel) {
    val presets by vm.cameraPresets.collectAsState()
    val testResult by vm.cameraTestResult.collectAsState()
    val isTesting by vm.testingCamera.collectAsState()
    val localSaved by vm.localUrl.collectAsState()
    val remoteSaved by vm.remoteUrl.collectAsState()
    val modeSaved by vm.mode.collectAsState()
    val status by vm.status.collectAsState()

    val fallbackPresets = remember {
        listOf(
            CameraPreset("hikvision", "Hikvision / HiLook (الجزائر)", 554, "admin", true, "أدخل IP الجهاز وكلمة مرور admin ورقم القناة (1، 2...)"),
            CameraPreset("dahua_imou", "Dahua / IMOU", 554, "admin", true, "في كاميرات IMOU كلمة المرور هي Safety Code أسفل الكاميرا"),
            CameraPreset("ezviz", "EZVIZ (C6N / H8c)", 554, "admin", false, "فعّل RTSP في تطبيق EZVIZ، وكلمة المرور هي Verification Code على الملصق"),
            CameraPreset("tapo", "TP-Link Tapo", 554, "", false, "أنشئ Camera Account من تطبيق Tapo ثم أدخله هنا"),
            CameraPreset("yoosee_onvif", "Yoosee / ONVIF العام", 554, "admin", false, "فعّل RTSP/ONVIF من تطبيق الكاميرا"),
            CameraPreset("ip_webcam", "هاتف قديم (IP Webcam)", 8080, "", false, "شغّل Start server داخل IP Webcam وضع عنوان IP الهاتف")
        )
    }
    val activePresets = presets.ifEmpty { fallbackPresets }

    var selectedPreset by remember(activePresets) { mutableStateOf(activePresets.first()) }
    var targetCamId by remember { mutableStateOf("NEW") }
    var camIp by remember { mutableStateOf("192.168.1.64") }
    var camPort by remember(selectedPreset) { mutableStateOf(selectedPreset.defaultPort.toString()) }
    var camUser by remember(selectedPreset) { mutableStateOf(selectedPreset.defaultUser) }
    var camPass by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var camChannel by remember { mutableStateOf("1") }
    var camQuality by remember { mutableStateOf("main") }
    var camName by remember { mutableStateOf("كاميرا جديدة") }
    var camRole by remember { mutableStateOf("count") }

    var localInput by remember(localSaved) { mutableStateOf(localSaved) }
    var remoteInput by remember(remoteSaved) { mutableStateOf(remoteSaved) }
    var selectedMode by remember(modeSaved) { mutableStateOf(modeSaved) }
    var manualSource by remember(status.videoSource) { mutableStateOf(status.videoSource) }
    var ntfyInput by remember { mutableStateOf("") }

    val mediaUploadLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            val cid = if (targetCamId == "NEW") status.cameras.firstOrNull()?.id else targetCamId
            vm.uploadMediaFromPhoneUri(cid, uri)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Section 1: Algeria Camera Wizard
        GuardCard {
            SectionHeader(icon = Icons.Rounded.PhotoCamera, title = "معالج ربط الكاميرات (الجزائر)")
            Text("اختر الكاميرا المستهدفة ونوعها ليتم تجهيز رابط البث تلقائياً:", fontSize = 12.sp, color = TextSecondary)

            Text("الكاميرا المستهدفة:", fontSize = 12.sp, color = TextHigh)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = targetCamId == "NEW",
                    onClick = {
                        targetCamId = "NEW"
                        camName = "كاميرا ${status.cameras.size + 1}"
                    },
                    label = { Text("+ إضافة كاميرا جديدة", fontSize = 12.sp) }
                )
                status.cameras.forEach { cam ->
                    FilterChip(
                        selected = targetCamId == cam.id,
                        onClick = {
                            targetCamId = cam.id
                            camName = cam.name
                            camRole = cam.role
                        },
                        label = { Text("تحديث: ${cam.name}", fontSize = 12.sp) }
                    )
                }
            }

            Text("نوع الكاميرا / DVR:", fontSize = 12.sp, color = TextHigh)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                activePresets.forEach { preset ->
                    FilterChip(
                        selected = selectedPreset.id == preset.id,
                        onClick = {
                            selectedPreset = preset
                            camPort = preset.defaultPort.toString()
                            camUser = preset.defaultUser
                        },
                        label = { Text(preset.name.substringBefore(" ("), fontSize = 12.sp) }
                    )
                }
            }

            Surface(
                color = Color(0xFF0A1221),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF1D3557)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = selectedPreset.guideAr,
                    modifier = Modifier.padding(12.dp),
                    fontSize = 12.sp,
                    color = Color(0xFFBAE6FD)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = camIp,
                    onValueChange = { camIp = it },
                    label = { Text("عنوان IP") },
                    modifier = Modifier.weight(2f),
                    singleLine = true
                )
                OutlinedTextField(
                    value = camPort,
                    onValueChange = { camPort = it },
                    label = { Text("المنفذ") },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
            }

            if (selectedPreset.id != "ip_webcam") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = camUser,
                        onValueChange = { camUser = it },
                        label = { Text("المستخدم") },
                        modifier = Modifier.weight(1f),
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
                        modifier = Modifier.weight(1.4f),
                        singleLine = true
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (selectedPreset.needsChannel) {
                    OutlinedTextField(
                        value = camChannel,
                        onValueChange = { camChannel = it },
                        label = { Text("القناة") },
                        modifier = Modifier.width(88.dp),
                        singleLine = true
                    )
                }
                FilterChip(
                    selected = camQuality == "main",
                    onClick = { camQuality = "main" },
                    label = { Text("جودة عالية (للعدّ)", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = camQuality == "sub",
                    onClick = { camQuality = "sub" },
                    label = { Text("خفيفة (Sub)", fontSize = 12.sp) }
                )
            }

            OutlinedTextField(
                value = camName,
                onValueChange = { camName = it },
                label = { Text("اسم الكاميرا") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            Text("دور هذه الكاميرا:", fontSize = 12.sp, color = TextHigh)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = camRole == "count",
                    onClick = { camRole = "count" },
                    label = { Text("عدّ الأغنام (عند الطلب)", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = camRole == "thief",
                    onClick = { camRole = "thief" },
                    label = { Text("حراسة وسرقة فقط (24/7)", fontSize = 12.sp) }
                )
                FilterChip(
                    selected = camRole == "both",
                    onClick = { camRole = "both" },
                    label = { Text("كلاهما (اختياري)", fontSize = 12.sp) }
                )
            }

            Button(
                onClick = {
                    vm.testAndConnectCamera(
                        brand = selectedPreset.id,
                        ip = camIp,
                        port = camPort.toIntOrNull() ?: selectedPreset.defaultPort,
                        username = camUser,
                        password = camPass,
                        channel = camChannel.toIntOrNull() ?: 1,
                        quality = camQuality,
                        applyImmediately = true,
                        role = camRole,
                        cameraName = camName,
                        createNew = (targetCamId == "NEW"),
                        cameraId = if (targetCamId == "NEW") "" else targetCamId
                    )
                },
                enabled = !isTesting,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (isTesting) "جاري فحص الاتصال..." else "اختبار الكاميرا والربط الآن", fontWeight = FontWeight.Bold)
            }

            testResult?.let { res ->
                Surface(
                    color = if (res.ok) Color(0xFF052E16) else Color(0xFF450A0A),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(res.message, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = TextHigh)
                        if (res.url.isNotBlank()) {
                            Text(res.url, fontSize = 11.sp, color = TextSecondary)
                        }
                    }
                }
            }
        }

        // Section 2: Manual source / upload from phone / ntfy alerts
        GuardCard {
            SectionHeader(icon = Icons.Rounded.Link, title = "رابط يدوي أو ملف من الهاتف")
            OutlinedTextField(
                value = manualSource,
                onValueChange = { manualSource = it },
                label = { Text("مسار فيديو أو رابط RTSP/HTTP") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = ntfyInput,
                onValueChange = { ntfyInput = it },
                label = { Text("قناة تنبيهات الخلفية ntfy.sh (اختياري)") },
                placeholder = { Text("https://ntfy.sh/my_farm_dz") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { vm.updateServerSource(manualSource, ntfyInput) },
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Text("تشغيل الرابط", fontSize = 12.sp)
                }
                FilledTonalButton(
                    onClick = { mediaUploadLauncher.launch("*/*") },
                    modifier = Modifier.weight(1.2f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("رفع صورة/فيديو", fontSize = 12.sp)
                }
            }
        }

        // Section 3: Server Connection (Local vs Internet)
        GuardCard {
            SectionHeader(icon = Icons.Rounded.Dns, title = "عنوان السيرفر (محلي أو Render)")
            OutlinedTextField(
                value = localInput,
                onValueChange = { localInput = it },
                label = { Text("العنوان المحلي (Wi-Fi)") },
                placeholder = { Text("http://192.168.8.103:8000") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = remoteInput,
                onValueChange = { remoteInput = it },
                label = { Text("رابط الإنترنت (Render.com / VPS)") },
                placeholder = { Text("https://smart-barn-guard.onrender.com") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedMode == ConnectionMode.LOCAL,
                    onClick = { selectedMode = ConnectionMode.LOCAL },
                    label = { Text("محلي Wi-Fi") }
                )
                FilterChip(
                    selected = selectedMode == ConnectionMode.REMOTE,
                    onClick = { selectedMode = ConnectionMode.REMOTE },
                    label = { Text("عبر الإنترنت (Render)") }
                )
            }
            Button(
                onClick = { vm.saveConnection(localInput, remoteInput, selectedMode) },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("حفظ عنوان السيرفر والاتصال", fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
