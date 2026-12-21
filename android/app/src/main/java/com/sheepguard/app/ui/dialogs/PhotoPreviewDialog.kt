package com.sheepguard.app.ui.dialogs

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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
import com.sheepguard.app.data.PhotoPreviewResult
import com.sheepguard.app.ui.MainViewModel
import com.sheepguard.app.ui.components.BarnCard
import com.sheepguard.app.ui.components.StatusBadgeChip
import com.sheepguard.app.ui.theme.LocalBarnColors
import com.sheepguard.app.ui.theme.tabular

@Composable
fun PhotoPreviewDialog(
    preview: PhotoPreviewResult,
    vm: MainViewModel
) {
    val c = LocalBarnColors.current
    val shownCount = preview.cloudCount ?: preview.localCount

    Dialog(
        onDismissRequest = { vm.dismissPhotoPreview() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BarnCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            containerColor = c.card,
            borderColor = c.primary
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("نتيجة عدّ الصورة", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = c.textPrimary)
                    Text(
                        if (preview.cloudCount != null) "تحليل سحابي دقيق (RT-DETR + SAHI)"
                        else "فحص أولي سريع على الهاتف (${preview.localCount} رأس)",
                        fontSize = 11.sp,
                        color = if (preview.cloudCount != null) c.primary else c.sky
                    )
                }
                StatusBadgeChip(
                    text = "$shownCount خروف",
                    tint = c.successTint,
                    ink = c.successInk
                )
                IconButton(onClick = { vm.dismissPhotoPreview() }) {
                    Icon(Icons.Rounded.Close, contentDescription = "إغلاق", tint = c.textMuted)
                }
            }

            Image(
                bitmap = preview.annotatedBitmap.asImageBitmap(),
                contentDescription = "نقاط الأغنام المكتشفة",
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 310.dp)
                    .clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.Fit
            )

            if (preview.note.isNotBlank()) {
                Text(preview.note, fontSize = 12.sp, color = c.amber)
            }

            if (preview.upgradingCloud) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)),
                    color = c.primary,
                    trackColor = c.cardAccent
                )
                Text("جاري إرسال الصورة للسحابة (Modal SAHI) لدقة أعلى للقطيع الكبير...", fontSize = 11.sp, color = c.textMuted)
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { vm.upgradePhotoPreviewToCloud() },
                    enabled = !preview.upgradingCloud,
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp), tint = c.amber)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (preview.cloudCount != null) "إعادة فحص السحابة" else "دقة السحابة (+100)",
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
                Button(
                    onClick = { vm.commitPhotoPreviewCount() },
                    enabled = !preview.upgradingCloud,
                    modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = c.primary, contentColor = c.onPrimary)
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "اعتماد ($shownCount)",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        style = LocalTextStyle.current.tabular()
                    )
                }
            }
        }
    }
}
