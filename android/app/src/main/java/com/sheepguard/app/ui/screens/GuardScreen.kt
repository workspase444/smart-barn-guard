package com.sheepguard.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.sheepguard.app.data.GuardEvent
import com.sheepguard.app.data.ServerStatus
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.BarnCard
import com.sheepguard.app.ui.components.StatusBadgeChip
import com.sheepguard.app.ui.theme.LocalBarnColors
import com.sheepguard.app.ui.theme.tabular
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

@Composable
fun GuardScreen(
    vm: MainViewModel,
    status: ServerStatus,
    events: List<GuardEvent>
) {
    val c = LocalBarnColors.current
    val ctx = LocalContext.current
    val watchdogActive by vm.watchdogActive.collectAsState()
    val watchdogPersons by vm.watchdogPersonCount.collectAsState()
    val watchdogLastUpload by vm.watchdogLastUploadAt.collectAsState()

    var filter by remember { mutableStateOf("ALL") }
    var zoomed by remember { mutableStateOf<Pair<Bitmap, String>?>(null) }

    val camPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) vm.setWatchdogActive(true)
    }

    val filtered = remember(events, filter) {
        if (filter == "THIEF") events.filter { it.eventType == "thief_alert" } else events
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        // 1) Guard Shield & Quick Siren Control Card
        item {
            BarnCard(
                containerColor = if (status.armed) c.successTint else c.card,
                borderColor = if (status.armed) c.primary.copy(alpha = 0.6f) else c.border
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(
                            imageVector = if (status.armed) Icons.Rounded.VerifiedUser else Icons.Rounded.GppMaybe,
                            contentDescription = null,
                            tint = if (status.armed) c.primary else c.amber,
                            modifier = Modifier.size(26.dp)
                        )
                        Column {
                            Text(
                                if (status.armed) "الحراسة الليلية مفعّلة" else "الحراسة متوقفة",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = c.textPrimary
                            )
                            Text("إرسال تنبيه فوري عند اكتشاف متسلل", fontSize = 11.sp, color = c.textMuted)
                        }
                    }
                    Switch(checked = status.armed, onCheckedChange = { vm.toggleArmed() })
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { vm.playQuickSirenBeep() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp),
                        border = BorderStroke(1.dp, c.danger.copy(alpha = 0.65f))
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, tint = c.danger, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("تجربة الصفارة", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.dangerInk)
                    }
                    OutlinedButton(
                        onClick = { vm.refreshEvents() },
                        modifier = Modifier.weight(0.9f).defaultMinSize(minHeight = 46.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("تحديث السجل", fontSize = 12.sp)
                    }
                }
            }
        }

        // 2) Edge Phone Watchdog Mode (No RTSP / No PC needed!)
        item {
            BarnCard(
                containerColor = if (watchdogActive) c.cardAccent else c.card,
                borderColor = if (watchdogActive) c.sky else c.border
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.PhonelinkLock, contentDescription = null, tint = c.sky, modifier = Modifier.size(20.dp))
                            Text("تشغيل هذا الهاتف ككاميرا حراسة", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = c.textPrimary)
                        }
                        Text(
                            "ضع هاتفاً قديماً داخل الزريبة — يراقب بالذكاء الاصطناعي ويرفع أي صورة متسلل لهاتفك الآخر عبر الإنترنت بدون RTSP.",
                            fontSize = 11.sp,
                            color = c.textMuted
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = watchdogActive,
                        onCheckedChange = { enable ->
                            if (!enable) {
                                vm.setWatchdogActive(false)
                            } else {
                                val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                                if (granted) vm.setWatchdogActive(true) else camPermLauncher.launch(Manifest.permission.CAMERA)
                            }
                        }
                    )
                }

                AnimatedVisibility(visible = watchdogActive) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        WatchdogCameraPreview(vm = vm)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusBadgeChip(
                                text = if (watchdogPersons > 0) "مرصود شخص ($watchdogPersons)" else "المكان آمن الآن",
                                tint = if (watchdogPersons > 0) c.dangerTint else c.successTint,
                                ink = if (watchdogPersons > 0) c.dangerInk else c.successInk
                            )
                            if (watchdogLastUpload.isNotEmpty()) {
                                Text("آخر إرسال: $watchdogLastUpload", fontSize = 11.sp, color = c.sky)
                            }
                        }
                    }
                }
            }
        }

        // 3) Events Filter Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("سجل الإنذارات والأحداث", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = c.textPrimary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = filter == "ALL", onClick = { filter = "ALL" }, label = { Text("الكل", fontSize = 12.sp) })
                    FilterChip(selected = filter == "THIEF", onClick = { filter = "THIEF" }, label = { Text("السارق فقط", fontSize = 12.sp) })
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                BarnCard {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                        Text("لا توجد إنذارات أو عمليات مسجلة بعد.", color = c.textMuted, fontSize = 13.sp)
                    }
                }
            }
        } else {
            items(filtered, key = { it.id }) { ev ->
                GuardEventCard(ev, vm) { img -> zoomed = img to ev.message }
            }
        }
    }

    zoomed?.let { (bmp, caption) ->
        Dialog(
            onDismissRequest = { zoomed = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            BarnCard(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                containerColor = c.card
            ) {
                Text(caption, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = c.textPrimary)
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "صورة الإنذار",
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .clip(RoundedCornerShape(14.dp)),
                    contentScale = ContentScale.Fit
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { vm.saveSnapshotToGallery(bmp, "alert") },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("حفظ", fontSize = 12.sp)
                    }
                    Button(
                        onClick = { vm.shareSnapshotBitmap(bmp, caption) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 46.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = c.primary, contentColor = c.onPrimary)
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("مشاركة", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                TextButton(onClick = { zoomed = null }, modifier = Modifier.fillMaxWidth()) {
                    Text("إغلاق")
                }
            }
        }
    }
}

@Composable
private fun WatchdogCameraPreview(vm: MainViewModel) {
    val ctx = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose { executor.shutdown() }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black)
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                val previewView = PreviewView(context)
                val future = ProcessCameraProvider.getInstance(context)
                future.addListener({
                    runCatching {
                        val provider = future.get()
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        var lastAnalyzedMs = 0L
                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                            .also { ia ->
                                ia.setAnalyzer(executor) { imageProxy ->
                                    val now = System.currentTimeMillis()
                                    if (now - lastAnalyzedMs >= 750L) {
                                        lastAnalyzedMs = now
                                        runCatching {
                                            val raw = imageProxy.toBitmap()
                                            val rot = imageProxy.imageInfo.rotationDegrees
                                            val oriented = if (rot != 0) {
                                                val mat = Matrix().apply { postRotate(rot.toFloat()) }
                                                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, mat, true).also { raw.recycle() }
                                            } else raw
                                            vm.analyzeWatchdogBitmap(oriented)
                                        }
                                    }
                                    imageProxy.close()
                                }
                            }
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    }
                }, ContextCompat.getMainExecutor(context))
                previewView
            }
        )
    }
}

@Composable
private fun GuardEventCard(ev: GuardEvent, vm: MainViewModel, onZoom: (Bitmap) -> Unit) {
    val c = LocalBarnColors.current
    val isThief = ev.eventType == "thief_alert"
    var bmp by remember(ev.snapshotFilename) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(ev.snapshotFilename) {
        val name = ev.snapshotFilename
        if (!name.isNullOrBlank()) bmp = vm.loadSnapshot(name)
    }

    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    val dateStr = fmt.format(Date((ev.createdAt * 1000).toLong()))

    BarnCard(
        containerColor = if (isThief) c.dangerTint else c.card,
        borderColor = if (isThief) c.danger else c.border
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                imageVector = if (isThief) Icons.Rounded.Warning else Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = if (isThief) c.danger else c.primary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                ev.message,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = if (isThief) c.dangerInk else c.textPrimary
            )
        }
        Text(dateStr, fontSize = 12.sp, color = c.textMuted, style = LocalTextStyle.current.tabular())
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
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { vm.shareSnapshotBitmap(img, ev.message) }) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp), tint = c.sky)
                    Spacer(Modifier.width(4.dp))
                    Text("مشاركة فورية", fontSize = 12.sp, color = c.sky)
                }
            }
        }
    }
}
