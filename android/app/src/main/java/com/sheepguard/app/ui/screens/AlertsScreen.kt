package com.sheepguard.app.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.BarnCard
import com.sheepguard.app.ui.theme.LocalBarnColors
import com.sheepguard.app.ui.theme.tabular
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AlertsScreen(events: List<GuardEvent>, vm: MainViewModel) {
    val c = LocalBarnColors.current
    var filter by remember { mutableStateOf("ALL") }
    var zoomed by remember { mutableStateOf<Pair<Bitmap, String>?>(null) }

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
                Icon(Icons.Rounded.Refresh, contentDescription = "تحديث الأحداث", tint = c.sky)
            }
        }

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.NotificationsNone, contentDescription = null, tint = c.textMuted, modifier = Modifier.size(40.dp))
                    Text("لا توجد إنذارات أو عمليات مسجلة بعد.", color = c.textMuted)
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(filtered, key = { it.id }) { ev ->
                    AlertEventCard(ev, vm) { img -> zoomed = img to ev.message }
                }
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
                TextButton(
                    onClick = { zoomed = null },
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 44.dp)
                ) {
                    Text("إغلاق")
                }
            }
        }
    }
}

@Composable
private fun AlertEventCard(ev: GuardEvent, vm: MainViewModel, onZoom: (Bitmap) -> Unit) {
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
                    .height(185.dp)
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
