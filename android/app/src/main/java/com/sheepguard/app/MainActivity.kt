package com.sheepguard.app

import android.Manifest
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.sheepguard.app.data.CameraPreset
import com.sheepguard.app.data.ConnectionMode
import com.sheepguard.app.data.GuardEvent
import com.sheepguard.app.data.ServerStatus
import com.sheepguard.app.ui.MainViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(
                    colorScheme = darkColorScheme(
                        primary = Color(0xFF38BDF8),
                        secondary = Color(0xFF22C55E),
                        background = Color(0xFF0B1120),
                        surface = Color(0xFF162033),
                        surfaceVariant = Color(0xFF1E293B),
                        error = Color(0xFFEF4444)
                    )
                ) {
                    SheepGuardApp(vm)
                }
            }
        }
    }
}

private fun translateStatus(raw: String): String = when (raw) {
    "running" -> "الكاميرا تعمل وتراقب الآن"
    "on_demand_ready" -> "جاهزة للعدّ عند الطلب (Modal GPU)"
    "counted_on_demand" -> "تم العدّ عند الطلب"
    "disabled" -> "متوقفة مؤقتاً"
    "no_source" -> "لم يتم اختيار كاميرا بعد"
    "connecting" -> "جاري الاتصال بالكاميرا..."
    "reconnecting" -> "انقطع البث، جاري إعادة الاتصال..."
    "source_error" -> "تعذّر فتح الكاميرا — تأكد من الرابط"
    "idle" -> "السيرفر في وضع الاستعداد"
    else -> raw
}

private fun translateRole(role: String): String = when (role.lowercase()) {
    "count", "barn" -> "عدّ فقط (عند الطلب)"
    "thief", "gate" -> "حراسة وسرقة (24/7)"
    "off" -> "معطّلة"
    else -> "عدّ + حراسة"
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

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF111A2E)),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(if (connected) Color(0xFF22C55E) else Color(0xFFF59E0B))
                        )
                        Column {
                            Text("حارس الزريبة الذكي", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Text(
                                text = if (connected) {
                                    if (mode == ConnectionMode.LOCAL) "متصل بالشبكة المحلية (Wi-Fi)" else "متصل عن بُعد (عبر الإنترنت)"
                                } else {
                                    "غير متصل بالسيرفر — جاري المحاولة"
                                },
                                fontSize = 12.sp,
                                color = if (connected) Color(0xFF86EFAC) else Color(0xFFFCD34D)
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
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(if (mode == ConnectionMode.LOCAL) "للإنترنت" else "للمحلي", fontSize = 12.sp)
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF111A2E)) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Text("📊", fontSize = 18.sp) },
                    label = { Text("الرئيسية") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Text("📹", fontSize = 18.sp) },
                    label = { Text("الكاميرا") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2; vm.refreshEvents() },
                    icon = { Text("🚨", fontSize = 18.sp) },
                    label = { Text("الإنذارات") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Text("📷", fontSize = 18.sp) },
                    label = { Text("ربط كاميرا") }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .padding(14.dp)
        ) {
            when (selectedTab) {
                0 -> DashboardTab(
                    status = status,
                    countingOnDemand = countingOnDemand,
                    onCountNow = { camId -> vm.triggerOnDemandCount(camId, true) },
                    onSetCameraRole = { camId, role -> vm.setCameraRole(camId, role) },
                    onToggleArmed = { vm.toggleArmed() },
                    onResetCounts = { vm.resetCounts() },
                    onReconnect = { vm.reconnect() },
                    onOpenCameraSetup = { selectedTab = 3 },
                    onOpenLive = { camId ->
                        if (camId != null) vm.selectCamera(camId)
                        selectedTab = 1
                    },
                    onSetMode = { backend, dense, pt -> vm.setCountingMode(backend, dense, pt) }
                )
                1 -> LiveCameraTab(vm, status)
                2 -> EventsTab(events, vm)
                3 -> CameraSetupAndSettingsTab(vm)
            }
        }
    }
}

@Composable
fun DashboardTab(
    status: ServerStatus,
    countingOnDemand: Boolean,
    onCountNow: (String?) -> Unit,
    onSetCameraRole: (String, String) -> Unit,
    onToggleArmed: () -> Unit,
    onResetCounts: () -> Unit,
    onReconnect: () -> Unit,
    onOpenCameraSetup: () -> Unit,
    onOpenLive: (String?) -> Unit,
    onSetMode: (String?, Boolean?, Boolean?) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (status.intruderActive) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF991B1B))) {
                Text(
                    "🚨 تنبيه عاجل: تم رصد شخص داخل الحظيرة الآن!",
                    modifier = Modifier.padding(16.dp),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
            }
        }

        // Hero Sheep Count Card
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF16243D)),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("الغنم الظاهرة أمام الكاميرا", fontSize = 14.sp, color = Color(0xFF94A3B8))
                        Text(
                            text = "${status.liveSheep} رأس",
                            fontSize = 34.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color(0xFF38BDF8)
                        )
                    }
                    Button(
                        onClick = { onOpenLive(null) },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("عرض البث")
                    }
                }
                Button(
                    onClick = { onCountNow(null) },
                    enabled = !countingOnDemand,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0EA5E9))
                ) {
                    Text(
                        if (countingOnDemand) "جاري عدّ الأغنام عبر Modal GPU..." else "🐑 عدّ الأغنام الآن (عند الطلب - SAHI GPU)",
                        color = Color(0xFF090F1D),
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = translateStatus(status.status) + if (status.lastInferenceMs > 0) " • سرعة التحليل: ${status.lastInferenceMs.toInt()} ms" else "",
                    fontSize = 12.sp,
                    color = Color(0xFFCBD5E1)
                )
                if (status.status == "no_source") {
                    OutlinedButton(onClick = onOpenCameraSetup, modifier = Modifier.fillMaxWidth()) {
                        Text("اضغط هنا لربط كاميرا الحظيرة الآن")
                    }
                }
            }
        }

        if (status.cameras.isNotEmpty()) {
            Text("الكاميرات المربوطة وأدوارها (${status.cameras.size})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFFCBD5E1))
            status.cameras.forEach { cam ->
                Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(cam.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text("${translateRole(cam.role)} • ${translateStatus(cam.status)}", fontSize = 11.sp, color = Color(0xFF94A3B8))
                            }
                            Text("${cam.liveSheep} رأس", fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            FilterChip(selected = cam.role == "count", onClick = { onSetCameraRole(cam.id, "count") }, label = { Text("عدّ فقط (طلب)", fontSize = 11.sp) })
                            FilterChip(selected = cam.role == "thief", onClick = { onSetCameraRole(cam.id, "thief") }, label = { Text("سرقة فقط", fontSize = 11.sp) })
                            FilterChip(selected = cam.role == "both", onClick = { onSetCameraRole(cam.id, "both") }, label = { Text("كلاهما", fontSize = 11.sp) })
                            if (cam.role != "thief") {
                                OutlinedButton(onClick = { onCountNow(cam.id) }, enabled = !countingOnDemand) {
                                    Text("عدّ الآن", fontSize = 11.sp)
                                }
                            }
                            OutlinedButton(onClick = { onOpenLive(cam.id) }) {
                                Text("بث", fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }

        // Gate Balance Row
        Text("حساب البوابة اليومي (الداخل − الخارج)", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFFCBD5E1))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatBox("دخلوا", "${status.sheepIn}", Color(0xFF22C55E), Modifier.weight(1f))
            StatBox("خرجوا", "${status.sheepOut}", Color(0xFFF59E0B), Modifier.weight(1f))
            StatBox("الرصيد بالزريبة", "${status.barnBalance}", Color(0xFF38BDF8), Modifier.weight(1f))
        }

        // Armed Mode Card
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (status.armed) Color(0xFF3B1219) else Color(0xFF1E293B)
            ),
            shape = RoundedCornerShape(14.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (status.armed) "🛡️ الحماية من السارق: مفعّلة" else "🛡️ الحماية من السارق: متوقفة",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = if (status.armed) Color(0xFFFCA5A5) else Color(0xFFCBD5E1)
                )
                Text(
                    "عند تفعيلها، يصلك تنبيه فوري مع لقطة صورة بمجرد دخول أي شخص للمنطقة المحمية.",
                    fontSize = 12.sp,
                    color = Color(0xFF94A3B8)
                )
                Button(
                    onClick = onToggleArmed,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (status.armed) Color(0xFFEF4444) else Color(0xFF22C55E)
                    )
                ) {
                    Text(
                        if (status.armed) "إيقاف الحراسة مؤقتاً" else "تفعيل الحراسة الآن",
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Counting Mode & AI Accuracy Controls
        Card(shape = RoundedCornerShape(14.dp)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("إعدادات ذكاء العدّ وطريقة العرض", fontWeight = FontWeight.Bold, fontSize = 15.sp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("العدّ النقطي (نقطة على كل خروف)", fontWeight = FontWeight.Medium)
                        Text("أوضح للعين في القطعان الكبيرة بدل المربعات المتداخلة", fontSize = 11.sp, color = Color(0xFF94A3B8))
                    }
                    Switch(
                        checked = status.pointMode,
                        onCheckedChange = { onSetMode(null, null, it) }
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("عدّ القطيع الكثيف جداً (SAHI)", fontWeight = FontWeight.Medium)
                        Text("يقطّع الصورة لشرائح لعدّ الغنم البعيدة والصغيرة بدقة أعلى", fontSize = 11.sp, color = Color(0xFF94A3B8))
                    }
                    Switch(
                        checked = status.denseFlockMode,
                        onCheckedChange = { onSetMode(null, it, null) }
                    )
                }

                HorizontalDivider()
                Text("نموذج الذكاء المستخدم:", fontSize = 13.sp, color = Color(0xFFCBD5E1))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = status.detectorBackend == "gpu_rtdetr",
                        onClick = { onSetMode("gpu_rtdetr", null, null) },
                        label = { Text("RT-DETR", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = status.detectorBackend == "gpu_yolo11m",
                        onClick = { onSetMode("gpu_yolo11m", null, null) },
                        label = { Text("YOLO11m", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = status.detectorBackend == "onnx_cpu",
                        onClick = { onSetMode("onnx_cpu", null, null) },
                        label = { Text("CPU خفيف", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onResetCounts, modifier = Modifier.weight(1f)) {
                Text("تصفير عدّاد البوابة")
            }
            OutlinedButton(onClick = onReconnect, modifier = Modifier.weight(1f)) {
                Text("تحديث الاتصال")
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
fun StatBox(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Card(modifier = modifier, shape = RoundedCornerShape(12.dp)) {
        Column(modifier = Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 12.sp, color = Color(0xFF94A3B8))
            Spacer(Modifier.height(4.dp))
            Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = color)
        }
    }
}

@Composable
fun LiveCameraTab(vm: MainViewModel, status: ServerStatus) {
    val frame by vm.liveFrame.collectAsState()
    val err by vm.streamError.collectAsState()
    val selectedCamId by vm.selectedCamId.collectAsState()
    val countingOnDemand by vm.countingOnDemand.collectAsState()

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (status.cameras.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                status.cameras.forEach { cam ->
                    FilterChip(
                        selected = cam.id == selectedCamId,
                        onClick = { vm.selectCamera(cam.id) },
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
                "المرصود الآن: ${status.liveSheep} رأس",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = Color(0xFF38BDF8)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = status.pointMode,
                    onClick = { vm.setCountingMode(pointMode = !status.pointMode) },
                    label = { Text(if (status.pointMode) "عرض نقطي ●" else "مربعات ▢", fontSize = 11.sp) }
                )
                Button(
                    onClick = { vm.triggerOnDemandCount(selectedCamId, true) },
                    enabled = !countingOnDemand
                ) {
                    Text(if (countingOnDemand) "عدّ..." else "عدّ الآن (SAHI)", fontSize = 11.sp)
                }
            }
        }

        Text(
            "يعمل البث فقط أثناء بقائك في هذه الشاشة لتوفير الإنترنت والبطارية.",
            fontSize = 12.sp,
            color = Color(0xFF94A3B8)
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            val bmp = frame
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Live stream",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
            } else {
                Text(err ?: "جاري تحميل البث من السيرفر...", color = Color.White)
            }
        }

        Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("الداخل: ${status.sheepIn} | الخارج: ${status.sheepOut}", fontSize = 13.sp, color = Color(0xFFCBD5E1))
                Text(if (status.armed) "🛡️ الحراسة مفعّلة" else "الحراسة متوقفة", fontSize = 13.sp, color = if (status.armed) Color(0xFFFCA5A5) else Color(0xFF94A3B8))
            }
        }

        Button(
            onClick = { vm.stopLiveStream(); vm.startLiveStream() },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("إعادة تحديث البث المباشر")
        }
    }
}

@Composable
fun EventsTab(events: List<GuardEvent>, vm: MainViewModel) {
    var filter by remember { mutableStateOf("ALL") }
    var zoomedBitmap by remember { mutableStateOf<Bitmap?>(null) }

    val filtered = remember(events, filter) {
        when (filter) {
            "THIEF" -> events.filter { it.eventType == "thief_alert" }
            "SHEEP" -> events.filter { it.eventType == "sheep_in" || it.eventType == "sheep_out" }
            else -> events
        }
    }

    zoomedBitmap?.let { bmp ->
        Dialog(onDismissRequest = { zoomedBitmap = null }) {
            Card(shape = RoundedCornerShape(12.dp)) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Zoomed snapshot",
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                        contentScale = ContentScale.Fit
                    )
                    TextButton(onClick = { zoomedBitmap = null }, modifier = Modifier.align(Alignment.End)) {
                        Text("إغلاق")
                    }
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = filter == "ALL", onClick = { filter = "ALL" }, label = { Text("الكل") })
            FilterChip(selected = filter == "THIEF", onClick = { filter = "THIEF" }, label = { Text("إنذارات السرقة 🚨") })
            FilterChip(selected = filter == "SHEEP", onClick = { filter = "SHEEP" }, label = { Text("حركة الغنم 🐑") })
        }

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("لا توجد أحداث في هذا القسم بعد", color = Color(0xFF94A3B8))
            }
            return
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(filtered, key = { it.id }) { ev ->
                EventRow(ev, vm, onImageClick = { zoomedBitmap = it })
            }
        }
    }
}

@Composable
fun EventRow(ev: GuardEvent, vm: MainViewModel, onImageClick: (Bitmap) -> Unit) {
    val isThief = ev.eventType == "thief_alert"
    var bmp by remember(ev.snapshotFilename) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(ev.snapshotFilename) {
        ev.snapshotFilename?.let { bmp = vm.loadSnapshot(it) }
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isThief) Color(0xFF450A0A) else MaterialTheme.colorScheme.surface
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(ev.message, fontWeight = FontWeight.Bold)
            val dateStr = remember(ev.createdAt) {
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                    .format(Date((ev.createdAt * 1000).toLong()))
            }
            Text(dateStr, fontSize = 12.sp, color = Color(0xFF94A3B8))
            bmp?.let { b ->
                Image(
                    bitmap = b.asImageBitmap(),
                    contentDescription = "Snapshot",
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onImageClick(b) },
                    contentScale = ContentScale.Crop
                )
                Text("اضغط على الصورة للتكبير", fontSize = 11.sp, color = Color(0xFFCBD5E1))
            }
        }
    }
}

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
    var camIp by remember { mutableStateOf("192.168.1.64") }
    var camPort by remember(selectedPreset) { mutableStateOf(selectedPreset.defaultPort.toString()) }
    var camUser by remember(selectedPreset) { mutableStateOf(selectedPreset.defaultUser) }
    var camPass by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var camChannel by remember { mutableStateOf("1") }
    var camQuality by remember { mutableStateOf("main") }
    var camName by remember { mutableStateOf("كاميرا القطيع") }
    var camRole by remember { mutableStateOf("count") }
    var createNewCam by remember { mutableStateOf(true) }

    var localInput by remember(localSaved) { mutableStateOf(localSaved) }
    var remoteInput by remember(remoteSaved) { mutableStateOf(remoteSaved) }
    var selectedMode by remember(modeSaved) { mutableStateOf(modeSaved) }
    var manualSource by remember(status.videoSource) { mutableStateOf(status.videoSource) }
    var ntfyInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Section 1: Algeria Camera Wizard
        Card(shape = RoundedCornerShape(14.dp)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("📷 معالج ربط كاميرات المراقبة (الجزائر)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("اختر نوع الكاميرا أو جهاز التسجيل DVR ليتم تجهيز رابط البث تلقائياً:", fontSize = 12.sp, color = Color(0xFF94A3B8))

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    activePresets.forEach { preset ->
                        FilterChip(
                            selected = selectedPreset.id == preset.id,
                            onClick = {
                                selectedPreset = preset
                                camPort = preset.defaultPort.toString()
                                camUser = preset.defaultUser
                            },
                            label = { Text(preset.name.substringBefore(" (")) }
                        )
                    }
                }

                // Helpful Arabic Instructions for selected camera
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A))) {
                    Text(
                        text = selectedPreset.guideAr,
                        modifier = Modifier.padding(10.dp),
                        fontSize = 12.sp,
                        color = Color(0xFFBAE6FD)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = camIp,
                        onValueChange = { camIp = it },
                        label = { Text("عنوان IP الكاميرا") },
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
                            label = { Text("كلمة المرور / الرمز") },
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

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (selectedPreset.needsChannel) {
                        OutlinedTextField(
                            value = camChannel,
                            onValueChange = { camChannel = it },
                            label = { Text("القناة") },
                            modifier = Modifier.width(90.dp),
                            singleLine = true
                        )
                    }
                    FilterChip(
                        selected = camQuality == "main",
                        onClick = { camQuality = "main" },
                        label = { Text("جودة عالية (للعدّ)") }
                    )
                    FilterChip(
                        selected = camQuality == "sub",
                        onClick = { camQuality = "sub" },
                        label = { Text("خفيفة (Sub)") }
                    )
                }

                OutlinedTextField(
                    value = camName,
                    onValueChange = { camName = it },
                    label = { Text("اسم الكاميرا") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Text("دور هذه الكاميرا:", fontSize = 12.sp, color = Color(0xFFCBD5E1))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = camRole == "count",
                        onClick = { camRole = "count" },
                        label = { Text("عدّ الأغنام (عند الطلب)") }
                    )
                    FilterChip(
                        selected = camRole == "thief",
                        onClick = { camRole = "thief" },
                        label = { Text("حراسة وسرقة فقط (24/7)") }
                    )
                    FilterChip(
                        selected = camRole == "both",
                        onClick = { camRole = "both" },
                        label = { Text("كلاهما (اختياري)") }
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = createNewCam,
                        onClick = { createNewCam = true },
                        label = { Text("+ إضافة كاميرا جديدة") }
                    )
                    FilterChip(
                        selected = !createNewCam,
                        onClick = { createNewCam = false },
                        label = { Text("تحديث الأساسية") }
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
                            createNew = createNewCam
                        )
                    },
                    enabled = !isTesting,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isTesting) "جاري فحص الاتصال بالكاميرا..." else "اختبار الكاميرا والربط الآن")
                }

                testResult?.let { res ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (res.ok) Color(0xFF052E16) else Color(0xFF450A0A)
                        )
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(res.message, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            if (res.url.isNotBlank()) {
                                Text(res.url, fontSize = 11.sp, color = Color(0xFFCBD5E1))
                            }
                        }
                    }
                }
            }
        }

        // Section 2: Manual source / local file / ntfy alerts
        Card(shape = RoundedCornerShape(14.dp)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("🔗 إدخال رابط يدوي أو ملف تجربة", fontWeight = FontWeight.Bold, fontSize = 15.sp)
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
                OutlinedButton(
                    onClick = { vm.updateServerSource(manualSource, ntfyInput) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("تشغيل هذا المصدر")
                }
            }
        }

        // Section 3: Server Connection (Local vs Internet)
        Card(shape = RoundedCornerShape(14.dp)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("🌐 عنوان السيرفر (حاسوبك أو VPS)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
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
                    label = { Text("رابط الإنترنت (Render.com / VPS)") },
                    placeholder = { Text("https://smart-barn-guard.onrender.com") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(
                        selected = selectedMode == ConnectionMode.LOCAL,
                        onClick = { selectedMode = ConnectionMode.LOCAL },
                        label = { Text("محلي Wi-Fi") }
                    )
                    FilterChip(
                        selected = selectedMode == ConnectionMode.REMOTE,
                        onClick = { selectedMode = ConnectionMode.REMOTE },
                        label = { Text("عبر الإنترنت") }
                    )
                }
                Button(
                    onClick = { vm.saveConnection(localInput, remoteInput, selectedMode) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("حفظ عنوان السيرفر والاتصال")
                }
            }
        }
    }
}
