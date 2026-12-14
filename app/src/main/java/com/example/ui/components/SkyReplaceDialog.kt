package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.engine.SkyEngine
import com.example.engine.SkyPreset
import com.example.ui.theme.IndigoPrimary
import com.example.ui.theme.StudioSurface
import kotlin.math.roundToInt

private fun skyLabel(p: SkyPreset) = when (p) {
    SkyPreset.CLEAR -> R.string.sky_clear
    SkyPreset.CLOUDS -> R.string.sky_clouds
    SkyPreset.SUNSET -> R.string.sky_sunset
    SkyPreset.GOLDEN -> R.string.sky_golden
    SkyPreset.DUSK -> R.string.sky_dusk
    SkyPreset.NIGHT -> R.string.sky_night
    SkyPreset.OVERCAST -> R.string.sky_overcast
    SkyPreset.DRAMATIC -> R.string.sky_dramatic
}

/** Replace Sky: a built-in sky or a photo, and how much the land takes on the sky's light. */
@Composable
fun SkyReplaceDialog(
    onDismiss: () -> Unit,
    onApply: (preset: SkyPreset, harmonize: Float) -> Unit,
    onPickPhoto: (harmonize: Float) -> Unit
) {
    var preset by remember { mutableStateOf<SkyPreset?>(SkyPreset.CLOUDS) }
    var harmonize by remember { mutableFloatStateOf(50f) }
    val thumbs: Map<SkyPreset, ImageBitmap> = remember {
        SkyPreset.values().associateWith { p ->
            val w = 120; val h = 72
            Bitmap.createBitmap(SkyEngine.render(p, w, h, 1f), w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurface,
        title = { Text(stringResource(R.string.sky_replace_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.sky_replace_info), color = Color.LightGray, fontSize = 12.sp)
                val items: List<SkyPreset?> = SkyPreset.values().toList() + listOf(null)
                items.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { p ->
                            val sel = preset == p
                            Column(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(BorderStroke(if (sel) 2.dp else 1.dp, if (sel) IndigoPrimary else Color.DarkGray), RoundedCornerShape(8.dp))
                                    .clickable { preset = p }
                                    .padding(4.dp)
                                    .testTag("sky_${p?.name ?: "PHOTO"}"),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                if (p != null) {
                                    Image(thumbs.getValue(p), contentDescription = null, contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxWidth().aspectRatio(1.6f).clip(RoundedCornerShape(6.dp)))
                                } else {
                                    Box(Modifier.fillMaxWidth().aspectRatio(1.6f).clip(RoundedCornerShape(6.dp)).background(Color(0xFF2A2B36)), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = Color.LightGray)
                                    }
                                }
                                Text(stringResource(if (p != null) skyLabel(p) else R.string.sky_from_photo), fontSize = 11.sp, color = Color.White, maxLines = 1)
                            }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.sky_harmonize), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text("${harmonize.roundToInt()}%", color = Color.LightGray, fontSize = 12.sp)
                }
                Slider(value = harmonize, onValueChange = { harmonize = it }, valueRange = 0f..100f, modifier = Modifier.testTag("slider_sky_harmonize"))
            }
        },
        confirmButton = {
            Button(
                onClick = { val p = preset; if (p == null) onPickPhoto(harmonize) else onApply(p, harmonize) },
                colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                modifier = Modifier.testTag("btn_sky_apply")
            ) { Text(stringResource(if (preset == null) R.string.remove_bg_choose_photo else R.string.action_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } }
    )
}
