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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.sheepguard.app.data.AppThemeMode
import com.sheepguard.app.data.ConnectionMode
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.screens.AlertsScreen
import com.sheepguard.app.ui.screens.CamerasScreen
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

    LaunchedEffect(selectedTab) {
        if (selectedTab == 1) vm.startLiveStream() else vm.stopLiveStream()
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
                                val base = if (mode == ConnectionMode.LOCAL) "متصل بالبيت (Wi-Fi)" else "متصل بالإنترنت"
                                if (lastSyncTimeText.isNotEmpty()) "$base • $lastSyncTimeText" else base
                            } else {
                                "جاري الاتصال..."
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
                containerColor = c.navBg,
                tonalElevation = 0.dp,
                windowInsets = NavigationBarDefaults.windowInsets
            ) {
                val tabs = listOf(
                    Triple(0, Icons.Rounded.Home, "الرئيسية"),
                    Triple(1, Icons.Rounded.Videocam, "البث"),
                    Triple(2, Icons.Rounded.Notifications, "الإنذارات"),
                    Triple(3, Icons.Rounded.AddAPhoto, "الكاميرات")
                )
                val thiefUnread = events.count { it.eventType == "thief_alert" }
                tabs.forEach { (idx, icon, label) ->
                    NavigationBarItem(
                        selected = selectedTab == idx,
                        onClick = {
                            selectedTab = idx
                            if (idx == 2) vm.refreshEvents()
                        },
                        icon = {
                            if (idx == 2 && status.intruderActive) {
                                BadgedBox(badge = { Badge(containerColor = c.danger) { Text("!") } }) {
                                    Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
                                }
                            } else if (idx == 2 && thiefUnread > 0) {
                                BadgedBox(badge = {
                                    Badge(containerColor = c.amber) {
                                        Text(if (thiefUnread > 9) "9+" else "$thiefUnread", fontSize = 9.sp)
                                    }
                                }) {
                                    Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
                                }
                            } else {
                                Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
                            }
                        },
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
                            selectedIconColor = c.primary,
                            selectedTextColor = c.primary,
                            unselectedIconColor = c.textMuted,
                            unselectedTextColor = c.textMuted,
                            indicatorColor = c.primary.copy(alpha = 0.14f)
                        )
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            // Peer tabs switch instantaneously without heavy slide (animate-expo guideline)
            when (selectedTab) {
                0 -> HomeScreen(
                    vm = vm,
                    status = status,
                    counting = counting,
                    onGoToLive = { camId ->
                        if (camId != null) vm.selectCamera(camId)
                        selectedTab = 1
                    },
                    onGoToAlerts = {
                        vm.refreshEvents()
                        selectedTab = 2
                    },
                    onGoToCameras = { selectedTab = 3 }
                )
                1 -> LiveScreen(vm = vm, status = status, counting = counting)
                2 -> AlertsScreen(events = events, vm = vm)
                else -> CamerasScreen(
                    vm = vm,
                    status = status,
                    onDoneGoLive = { selectedTab = 1 }
                )
            }
        }
    }
}
