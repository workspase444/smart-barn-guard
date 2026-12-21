package com.sheepguard.app.ui.dialogs

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sheepguard.app.data.GateJobStatus
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.BarnCard
import com.sheepguard.app.ui.components.StatusBadgeChip
import com.sheepguard.app.ui.theme.LocalBarnColors

@Composable
fun GateReplayDialog(
    job: GateJobStatus,
    vm: MainViewModel
) {
    val c = LocalBarnColors.current
    val frame by vm.replayFrame.collectAsState()
    val paused by vm.replayPaused.collectAsState()
    val slow by vm.replaySlow.collectAsState()
    val saving by vm.savingReplay.collectAsState()

    Dialog(
        onDismissRequest = { vm.closeGateReplay() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BarnCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            containerColor = c.card,
            borderColor = c.primary
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("إعادة عرض طريقة العدّ", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = c.textPrimary)
                    Text(
                        "المدة ${job.elapsedSec} ث • المربع الذهبي والنقطة = تم احتسابه",
                        fontSize = 11.sp,
                        color = c.textMuted
                    )
                }
                StatusBadgeChip(
                    text = "دخل ${job.netEntered}",
                    tint = c.successTint,
                    ink = c.successInk
                )
            }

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
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), color = c.primary, strokeWidth = 2.dp)
                        Text("جاري تشغيل الفيديو المؤشّر...", fontSize = 12.sp, color = Color.White)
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

            OutlinedButton(
                onClick = { vm.saveGateReplayToGallery(job.jobId) },
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 46.dp)
            ) {
                if (saving) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    when {
                        saving -> "جاري الحفظ..."
                        job.onDevice -> "حفظ لقطة النتيجة في المعرض"
                        else -> "حفظ الفيديو في المعرض (MP4)"
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Button(
                onClick = { vm.closeGateReplay() },
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = c.primary, contentColor = c.onPrimary)
            ) {
                Text("إغلاق", fontWeight = FontWeight.Bold)
            }
        }
    }
}
