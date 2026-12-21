package com.sheepguard.app.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sheepguard.app.data.GuardEvent
import com.sheepguard.app.data.ServerStatus
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.BarnCard
import com.sheepguard.app.ui.components.formatRelativeArabicTime
import com.sheepguard.app.ui.theme.LocalBarnColors
import com.sheepguard.app.ui.theme.tabular

@Composable
fun GuardScreen(
    vm: MainViewModel,
    status: ServerStatus,
    events: List<GuardEvent>
) {
    val c = LocalBarnColors.current
    var filter by remember { mutableStateOf("ALL") }
    var zoomed by remember { mutableStateOf<Pair<Bitmap, String>?>(null) }

    val filtered = remember(events, filter) {
        if (filter == "THIEF") events.filter { it.eventType == "thief_alert" } else events
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        // 1) Guard Shield & Quick Siren Control Card (RTSP IP Cameras via Cloud/Server)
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
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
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
                            Text("ترصد كاميرات المراقبة أي متسلل وتُرسل الصورة فوراً", fontSize = 11.sp, color = c.textMuted)
                        }
                    }
                    Switch(checked = status.armed, onCheckedChange = { vm.toggleArmed() })
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { vm.playQuickSirenBeep() },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                        border = BorderStroke(1.dp, c.danger.copy(alpha = 0.65f))
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, tint = c.danger, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("تجربة الصفارة", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = c.dangerInk)
                    }
                    OutlinedButton(
                        onClick = { vm.refreshEvents() },
                        modifier = Modifier.weight(0.9f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("تحديث السجل", fontSize = 12.sp)
                    }
                }
            }
        }

        // 2) Events Filter Header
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
                        Text("لا توجد إنذارات أو أحداث مسجلة بعد.", color = c.textMuted, fontSize = 13.sp)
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
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("حفظ", fontSize = 12.sp)
                    }
                    Button(
                        onClick = { vm.shareSnapshotBitmap(bmp, caption) },
                        modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = c.primary, contentColor = c.onPrimary)
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("مشاركة", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                TextButton(onClick = { zoomed = null }, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp)) {
                    Text("إغلاق")
                }
            }
        }
    }
}

@Composable
private fun GuardEventCard(ev: GuardEvent, vm: MainViewModel, onZoom: (Bitmap) -> Unit) {
    val c = LocalBarnColors.current
    val isThief = ev.eventType == "thief_alert"
    val isCount = ev.eventType == "sheep_in" || ev.eventType == "sheep_count"
    var bmp by remember(ev.snapshotFilename) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(ev.snapshotFilename) {
        val name = ev.snapshotFilename
        if (!name.isNullOrBlank()) bmp = vm.loadSnapshot(name)
    }

    val dateStr = remember(ev.createdAt) {
        formatRelativeArabicTime((ev.createdAt * 1000.0).toLong())
    }

    BarnCard(
        containerColor = if (isThief) c.dangerTint else c.card,
        borderColor = if (isThief) c.danger else c.border
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                imageVector = when {
                    isThief -> Icons.Rounded.Warning
                    isCount -> Icons.Rounded.CheckCircle
                    else -> Icons.Rounded.Info
                },
                contentDescription = null,
                tint = when {
                    isThief -> c.danger
                    isCount -> c.primary
                    else -> c.sky
                },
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
                contentDescription = "صورة الحدث",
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
