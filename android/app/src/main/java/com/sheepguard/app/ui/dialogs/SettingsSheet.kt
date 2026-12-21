package com.sheepguard.app.ui.dialogs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sheepguard.app.data.AppThemeMode
import com.sheepguard.app.data.ConnectionMode
import com.sheepguard.app.data.ServerStatus
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.theme.LocalBarnColors
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    vm: MainViewModel,
    status: ServerStatus,
    onOpenLiveWizard: () -> Unit,
    onDismiss: () -> Unit
) {
    val c = LocalBarnColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val themeMode by vm.themeMode.collectAsState()
    val useOnDeviceGate by vm.useOnDeviceGate.collectAsState()
    val flockTarget by vm.flockTarget.collectAsState()
    val localSaved by vm.localUrl.collectAsState()
    val remoteSaved by vm.remoteUrl.collectAsState()
    val modeSaved by vm.mode.collectAsState()
    val autoRefresh by vm.autoRefreshEnabled.collectAsState()

    var targetText by remember(flockTarget) { mutableStateOf(if (flockTarget > 0) flockTarget.toString() else "") }
    var showExternalCam by remember { mutableStateOf(false) }
    var localInput by remember(localSaved) { mutableStateOf(localSaved) }
    var remoteInput by remember(remoteSaved) { mutableStateOf(remoteSaved) }
    var selectedMode by remember(modeSaved) { mutableStateOf(modeSaved) }
    var manualSource by remember(status.videoSource) { mutableStateOf(status.videoSource) }
    var roiSlider by remember(status.roiYMin) { mutableFloatStateOf(status.roiYMin.toFloat()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.card
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("إعدادات التطبيق والذكاء", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = c.textPrimary)

            // 1) Gate Engine Selector (On-Device vs Cloud Render)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("تحليل الفيديو على الهاتف مباشرة", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = c.textPrimary)
                    Text("يعمل بالذكاء الاصطناعي داخل هاتفك (أوفلاين وبدون انتظار Render)", fontSize = 11.sp, color = c.textMuted)
                }
                Switch(checked = useOnDeviceGate, onCheckedChange = { vm.setUseOnDeviceGate(it) })
            }

            HorizontalDivider(color = c.border)

            // 2) Theme Mode
            Text("مظهر التطبيق (نهاري للشمس / ليلي للزريبة):", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.textPrimary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = themeMode == AppThemeMode.AUTO, onClick = { vm.setThemeMode(AppThemeMode.AUTO) }, label = { Text("تلقائي", fontSize = 12.sp) })
                FilterChip(selected = themeMode == AppThemeMode.LIGHT, onClick = { vm.setThemeMode(AppThemeMode.LIGHT) }, label = { Text("نهاري", fontSize = 12.sp) })
                FilterChip(selected = themeMode == AppThemeMode.DARK, onClick = { vm.setThemeMode(AppThemeMode.DARK) }, label = { Text("ليلي", fontSize = 12.sp) })
            }

            HorizontalDivider(color = c.border)

            // 3) Target Flock Size
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = targetText,
                    onValueChange = { ch -> targetText = ch.filter { it.isDigit() } },
                    label = { Text("العدد الإجمالي للقطيع (الهدف)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = { vm.setFlockTarget(targetText.toIntOrNull() ?: 0) },
                    modifier = Modifier.defaultMinSize(minHeight = 52.dp)
                ) {
                    Text("حفظ")
                }
            }

            HorizontalDivider(color = c.border)

            // 4) Cloud vs Local Connection
            Text("الاتصال بالسيرفر:", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.textPrimary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = selectedMode == ConnectionMode.REMOTE, onClick = { selectedMode = ConnectionMode.REMOTE }, label = { Text("عبر الإنترنت (Render)") })
                FilterChip(selected = selectedMode == ConnectionMode.LOCAL, onClick = { selectedMode = ConnectionMode.LOCAL }, label = { Text("محلي Wi-Fi") })
            }
            OutlinedTextField(
                value = remoteInput,
                onValueChange = { remoteInput = it },
                label = { Text("رابط الإنترنت (Render)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            OutlinedTextField(
                value = localInput,
                onValueChange = { localInput = it },
                label = { Text("العنوان المحلي (اختياري)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Button(
                onClick = { vm.saveConnection(localInput, remoteInput, selectedMode) },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 46.dp)
            ) {
                Text("حفظ إعدادات السيرفر")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("تحديث تلقائي كل 10 ثوانٍ", fontSize = 13.sp, color = c.textPrimary)
                Switch(checked = autoRefresh, onCheckedChange = { vm.toggleAutoRefresh(it) })
            }

            HorizontalDivider(color = c.border)

            // 5) Optional Collapsible External RTSP / Advanced Controls (No clutter on Home!)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 44.dp)
                    .clickable { showExternalCam = !showExternalCam },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Videocam, contentDescription = null, tint = c.textMuted)
                    Text("إعدادات متقدمة (ربط كاميرا RTSP خارجية)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = c.textPrimary)
                }
                Icon(
                    imageVector = if (showExternalCam) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = c.textMuted
                )
            }

            AnimatedVisibility(visible = showExternalCam) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onOpenLiveWizard()
                        },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 46.dp)
                    ) {
                        Text("فتح معالج الكاميرات والبث المباشر")
                    }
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
                        Text("تطبيق الرابط اليدوي")
                    }
                    Text("تجاهل أعلى الصورة (السماء): ${(roiSlider * 100).roundToInt()}%", fontSize = 12.sp, color = c.textMuted)
                    Slider(
                        value = roiSlider,
                        onValueChange = { roiSlider = it },
                        onValueChangeFinished = { vm.setCountingMode(roiYMin = roiSlider.toDouble()) },
                        valueRange = 0f..0.6f
                    )
                }
            }
        }
    }
}
