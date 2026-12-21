package com.sheepguard.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sheepguard.app.data.AppThemeMode
import com.sheepguard.app.data.CameraPreset
import com.sheepguard.app.data.ConnectionMode
import com.sheepguard.app.data.ServerStatus
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.BarnCard
import com.sheepguard.app.ui.components.StatusBadgeChip
import com.sheepguard.app.ui.theme.LocalBarnColors
import kotlin.math.roundToInt

@Composable
fun CamerasScreen(
    vm: MainViewModel,
    status: ServerStatus,
    onDoneGoLive: () -> Unit
) {
    val c = LocalBarnColors.current
    val haptic = LocalHapticFeedback.current
    val presets by vm.cameraPresets.collectAsState()
    val testResult by vm.cameraTestResult.collectAsState()
    val isTesting by vm.testingCamera.collectAsState()
    val v380Cfg by vm.v380Config.collectAsState()
    val v380Discovering by vm.v380Discovering.collectAsState()
    val v380Discovered by vm.v380Discovered.collectAsState()

    var wizardStep by remember { mutableIntStateOf(1) }
    var chosenRole by remember { mutableStateOf("gate") }
    var camSourceType by remember { mutableStateOf("cctv") }
    var chosenBrandId by remember { mutableStateOf("v380_bulb") }

    var camIp by remember { mutableStateOf(v380Cfg.ip.ifBlank { "192.168.8.106" }) }
    var camV380Id by remember { mutableStateOf(if (v380Cfg.deviceId > 0L) v380Cfg.deviceId.toString() else "") }
    var camPass by remember { mutableStateOf(v380Cfg.password) }
    var showPass by remember { mutableStateOf(false) }
    var showExtraCctv by remember { mutableStateOf(false) }
    var camName by remember { mutableStateOf(v380Cfg.name.ifBlank { "كاميرا الزريبة" }) }
    var camUser by remember { mutableStateOf(v380Cfg.username.ifBlank { "admin" }) }
    var camPort by remember { mutableStateOf(if (v380Cfg.port > 0) v380Cfg.port.toString() else "8800") }
    var camChannel by remember { mutableStateOf("1") }
    var createNew by remember { mutableStateOf(true) }

    LaunchedEffect(v380Discovered) {
        val first = v380Discovered.firstOrNull()
        if (first != null) {
            camIp = first.ip
            camV380Id = first.deviceId.toString()
        }
    }

    val mediaUploadLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val cid = status.cameras.firstOrNull()?.id ?: "cam_1"
            vm.uploadMediaFromPhoneUri(cid, uri)
            onDoneGoLive()
        }
    }

    val fallbackBrands = remember {
        listOf(
            CameraPreset("v380_bulb", "كاميرا لمبة V380 Pro", 8800, "admin", false, "اتصل مباشرة عبر Wi-Fi على المنفذ 8800 بمعرف الكاميرا"),
            CameraPreset("hikvision", "Hikvision / HiLook", 554, "admin", true, "أدخل عنوان IP الجهاز وكلمة المرور"),
            CameraPreset("dahua_imou", "Dahua / IMOU", 554, "admin", true, "كلمة المرور في IMOU مكتوبة على ملصق الكاميرا"),
            CameraPreset("ezviz", "EZVIZ", 554, "admin", false, "فعّل RTSP في تطبيق EZVIZ ثم ضع رمز التحقق"),
            CameraPreset("tapo", "TP-Link Tapo", 554, "", false, "استعمل حساب الكاميرا المنشأ من تطبيق Tapo"),
            CameraPreset("yoosee_onvif", "كاميرا صينية / Yoosee", 554, "admin", false, "فعّل ONVIF/RTSP في إعدادات الكاميرا")
        )
    }
    val cctvBrands = remember(presets) {
        val list = presets.filter { it.id != "ip_webcam" }.toMutableList()
        if (list.isNotEmpty() && list.none { it.id == "v380_bulb" }) {
            list.add(0, fallbackBrands.first())
        }
        list.ifEmpty { fallbackBrands }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("ربط كاميرا جديدة", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = c.textPrimary)
            StatusBadgeChip(
                text = "الخطوة $wizardStep من 3",
                tint = c.sky.copy(alpha = 0.16f),
                ink = c.sky
            )
        }

        AnimatedContent(targetState = wizardStep, label = "wizardStep") { step ->
            when (step) {
                1 -> {
                    BarnCard {
                        Text("1. ماذا تريد أن تفعل هذه الكاميرا؟", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = c.textPrimary)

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
                                    if (selected) Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = c.primary)
                                }
                            }
                        }

                        Button(
                            onClick = { wizardStep = 2 },
                            modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 50.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = c.primary, contentColor = c.onPrimary)
                        ) {
                            Text("التالي", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                    }
                }

                2 -> {
                    BarnCard {
                        Text("2. اختر نوع الكاميرا أو التجربة", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = c.textPrimary)

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = camSourceType == "cctv",
                                onClick = {
                                    camSourceType = "cctv"
                                    camPort = if (chosenBrandId == "v380_bulb") "8800" else "554"
                                },
                                modifier = Modifier.weight(1f),
                                label = { Text("كاميرا Wi-Fi / RTSP", fontSize = 12.sp) }
                            )
                            FilterChip(
                                selected = camSourceType == "media",
                                onClick = { camSourceType = "media" },
                                modifier = Modifier.weight(1f),
                                label = { Text("صورة / فيديو", fontSize = 12.sp) }
                            )
                        }

                        if (camSourceType == "cctv") {
                            Text("ماركة الكاميرا:", fontSize = 12.sp, color = c.textMuted)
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

                            if (chosenBrandId == "v380_bulb") {
                                OutlinedButton(
                                    onClick = { vm.discoverV380Cameras() },
                                    enabled = !v380Discovering,
                                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 46.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, c.sky.copy(alpha = 0.7f))
                                ) {
                                    if (v380Discovering) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                        Spacer(Modifier.width(8.dp))
                                        Text("جاري البحث عن كاميرات V380...", fontSize = 12.sp, color = c.sky)
                                    } else {
                                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp), tint = c.sky)
                                        Spacer(Modifier.width(6.dp))
                                        Text("بحث تلقائي عن كاميرا V380 بالواي فاي", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.sky)
                                    }
                                }
                                OutlinedTextField(
                                    value = camV380Id,
                                    onValueChange = { ch -> camV380Id = ch.filter { it.isDigit() } },
                                    label = { Text("معرف الجهاز (ID) - مثال: 88251109") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                            }

                            OutlinedTextField(
                                value = camIp,
                                onValueChange = { camIp = it },
                                label = { Text(if (chosenBrandId == "v380_bulb") "عنوان IP الكاميرا (مثال: 192.168.8.106)" else "عنوان IP الكاميرا (مثال: 192.168.1.64)") },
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
                                            port = camPort.toIntOrNull() ?: if (chosenBrandId == "v380_bulb") 8800 else 554,
                                            username = camUser,
                                            password = camPass,
                                            channel = camChannel.toIntOrNull() ?: 1,
                                            quality = "main",
                                            applyImmediately = true,
                                            role = chosenRole,
                                            cameraName = camName,
                                            createNew = createNew,
                                            v380DeviceId = camV380Id.toLongOrNull() ?: 0L
                                        )
                                        wizardStep = 3
                                    },
                                    enabled = !isTesting,
                                    modifier = Modifier.weight(1.4f).defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(if (isTesting) "جاري الفحص..." else "ربط الكاميرا الآن", fontWeight = FontWeight.Bold)
                                }
                            }
                        } else {
                            Text(
                                "اختر صورة أو فيديو من هاتفك لتجربة العدّ أو الحراسة فوراً بدون أي كاميرا خارجية:",
                                fontSize = 13.sp,
                                color = c.textMuted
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

                else -> {
                    BarnCard(
                        containerColor = when {
                            isTesting -> c.card
                            testResult?.ok == true -> c.successTint
                            else -> c.dangerTint
                        },
                        borderColor = when {
                            isTesting -> c.border
                            testResult?.ok == true -> c.primary
                            else -> c.danger
                        }
                    ) {
                        Text("3. نتيجة فحص الكاميرا", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = c.textPrimary)
                        when {
                            isTesting -> {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                                    Text("جاري الاتصال بالكاميرا والتحقق من البث...", fontSize = 14.sp, color = c.textMuted)
                                }
                            }
                            testResult != null -> {
                                Text(
                                    testResult!!.message,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (testResult!!.ok) c.successInk else c.dangerInk
                                )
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
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
