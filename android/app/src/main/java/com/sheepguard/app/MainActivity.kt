package com.sheepguard.app

import android.Manifest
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
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.sheepguard.app.data.AppThemeMode
import com.sheepguard.app.data.ConnectionMode
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.BarnCard
import com.sheepguard.app.ui.dialogs.SettingsBottomSheet
import com.sheepguard.app.ui.screens.CamerasScreen
import com.sheepguard.app.ui.screens.GuardScreen
import com.sheepguard.app.ui.screens.HomeScreen
import com.sheepguard.app.ui.screens.LiveScreen
import com.sheepguard.app.ui.theme.BarnGuardTheme
import com.sheepguard.app.ui.theme.LocalBarnColors
import com.sheepguard.app.ui.theme.LocalReducedMotion
import com.sheepguard.app.ui.theme.tabular

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val themeMode by vm.themeMode.collectAsState()
            val sysDark = isSystemInDarkTheme()
            val isDark = when (themeMode) {
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.AUTO -> sysDark
            }
            SideEffect {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                    }
                )
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                BarnGuardTheme(themeMode = themeMode) {
                    SheepGuardApp(vm = vm, themeMode = themeMode)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheepGuardApp(vm: MainViewModel, themeMode: AppThemeMode) {
    val c = LocalBarnColors.current
    val reducedMotion = LocalReducedMotion.current
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    val status by vm.status.collectAsState()
    val connected by vm.connected.collectAsState()
    val mode by vm.mode.collectAsState()
    val events by vm.events.collectAsState()
    val unreadAlerts by vm.unreadAlertsCount.collectAsState()
    val toastMsg by vm.toastMessage.collectAsState()
    val counting by vm.countingOnDemand.collectAsState()
    val lastSyncTimeText by vm.lastSyncTimeText.collectAsState()

    // 2 focused core tabs: 0 = العدّ (Counting), 1 = الحراسة والإنذار (Guard & Alerts)
    var selectedTab by remember { mutableIntStateOf(0) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var externalModalMode by remember { mutableStateOf<String?>(null) } // "live" | "wizard" | null

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    vm.refreshNow()
                    if (externalModalMode == "live") vm.startLiveStream()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    vm.stopLiveStream()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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

    LaunchedEffect(externalModalMode) {
        if (externalModalMode == "live") vm.startLiveStream() else vm.stopLiveStream()
    }

    val dotColor by animateColorAsState(
        targetValue = if (connected) c.primary else c.amber,
        animationSpec = tween(if (reducedMotion) 0 else 220),
        label = "connDot"
    )

    Scaffold(
        containerColor = c.canvas,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = c.navBg),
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
                                color = c.textPrimary,
                                maxLines = 1
                            )
                            val connText = if (connected) {
                                val base = if (mode == ConnectionMode.LOCAL) "متصل (Wi-Fi)" else "متصل بالإنترنت"
                                if (lastSyncTimeText.isNotEmpty()) "$base • $lastSyncTimeText" else base
                            } else {
                                "أوفلاين (ذكاء الهاتف جاهز)"
                            }
                            Text(
                                text = connText,
                                fontSize = 12.sp,
                                color = if (connected) c.primary else c.amber,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = LocalTextStyle.current.tabular()
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            vm.cycleThemeMode()
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = when (themeMode) {
                                AppThemeMode.LIGHT -> Icons.Rounded.LightMode
                                AppThemeMode.DARK -> Icons.Rounded.DarkMode
                                AppThemeMode.AUTO -> Icons.Rounded.BrightnessAuto
                            },
                            contentDescription = "تبديل المظهر النهاري والليلي",
                            tint = c.textMuted
                        )
                    }
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showSettingsSheet = true
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "الإعدادات المتقدمة",
                            tint = c.textPrimary
                        )
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = c.navBg,
                tonalElevation = 0.dp,
                windowInsets = NavigationBarDefaults.windowInsets
            ) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = "العدّ", modifier = Modifier.size(22.dp)) },
                    label = { Text("العدّ", fontSize = 12.sp, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = c.primary,
                        selectedTextColor = c.primary,
                        unselectedIconColor = c.textMuted,
                        unselectedTextColor = c.textMuted,
                        indicatorColor = c.primary.copy(alpha = 0.14f)
                    )
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = {
                        selectedTab = 1
                        vm.markAlertsSeen()
                        vm.refreshEvents()
                    },
                    icon = {
                        if (status.intruderActive) {
                            BadgedBox(badge = { Badge(containerColor = c.danger) { Text("!") } }) {
                                Icon(Icons.Rounded.Shield, contentDescription = "الحراسة", modifier = Modifier.size(22.dp))
                            }
                        } else if (unreadAlerts > 0) {
                            BadgedBox(badge = {
                                Badge(containerColor = c.amber) {
                                    Text(if (unreadAlerts > 9) "9+" else "$unreadAlerts", fontSize = 9.sp)
                                }
                            }) {
                                Icon(Icons.Rounded.Shield, contentDescription = "الحراسة", modifier = Modifier.size(22.dp))
                            }
                        } else {
                            Icon(Icons.Rounded.Shield, contentDescription = "الحراسة", modifier = Modifier.size(22.dp))
                        }
                    },
                    label = { Text("الحراسة والإنذار", fontSize = 12.sp, maxLines = 1) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = c.primary,
                        selectedTextColor = c.primary,
                        unselectedIconColor = c.textMuted,
                        unselectedTextColor = c.textMuted,
                        indicatorColor = c.primary.copy(alpha = 0.14f)
                    )
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            when (selectedTab) {
                0 -> HomeScreen(
                    vm = vm,
                    status = status,
                    counting = counting,
                    onGoToLive = { camId ->
                        if (camId != null) vm.selectCamera(camId)
                        externalModalMode = "live"
                    },
                    onGoToGuard = {
                        vm.markAlertsSeen()
                        vm.refreshEvents()
                        selectedTab = 1
                    },
                    onOpenSettings = { showSettingsSheet = true }
                )
                else -> GuardScreen(
                    vm = vm,
                    status = status,
                    events = events
                )
            }
        }
    }

    if (showSettingsSheet) {
        SettingsBottomSheet(
            vm = vm,
            status = status,
            onOpenLiveWizard = { externalModalMode = "wizard" },
            onDismiss = { showSettingsSheet = false }
        )
    }

    externalModalMode?.let { m ->
        Dialog(
            onDismissRequest = { externalModalMode = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            BarnCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.90f)
                    .padding(horizontal = 12.dp),
                containerColor = c.canvas
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = m == "wizard", onClick = { externalModalMode = "wizard" }, label = { Text("ربط كاميرا") })
                        FilterChip(selected = m == "live", onClick = { externalModalMode = "live" }, label = { Text("البث المباشر") })
                    }
                    IconButton(onClick = { externalModalMode = null }) {
                        Icon(Icons.Rounded.Close, contentDescription = "إغلاق")
                    }
                }
                Box(modifier = Modifier.weight(1f)) {
                    if (m == "live") {
                        LiveScreen(vm = vm, status = status, counting = counting)
                    } else {
                        CamerasScreen(vm = vm, status = status, onDoneGoLive = { externalModalMode = "live" })
                    }
                }
            }
        }
    }
}
