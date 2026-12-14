package com.example.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.engine.RawDevelopOptions
import com.example.ui.theme.IndigoPrimary
import com.example.ui.theme.StudioSurface
import com.example.ui.viewmodel.RawDevelopUi
import java.util.Locale
import kotlin.math.roundToInt

/** RAW (DNG) develop: a live preview with white balance, exposure and tone, then import. */
@Composable
fun RawDevelopDialog(
    state: RawDevelopUi,
    onOptions: (RawDevelopOptions) -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit
) {
    val o = state.options
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = StudioSurface,
        title = { Text(stringResource(R.string.raw_develop_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = state.preview
                    if (bmp != null && !bmp.isRecycled) {
                        val img = remember(bmp) { bmp.asImageBitmap() }
                        Image(img, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    }
                    if (state.busy) CircularProgressIndicator(modifier = Modifier.size(32.dp))
                }
                state.info?.let { Text(it, color = Color.Gray, fontSize = 11.sp) }
                RawSlider(R.string.raw_exposure, o.exposure, -4f..4f, String.format(Locale.US, "%+.2f EV", o.exposure)) { onOptions(o.copy(exposure = it)) }
                RawSlider(R.string.raw_temperature, o.temperature, -100f..100f, "${o.temperature.roundToInt()}") { onOptions(o.copy(temperature = it)) }
                RawSlider(R.string.raw_tint, o.tint, -100f..100f, "${o.tint.roundToInt()}") { onOptions(o.copy(tint = it)) }
                RawSlider(R.string.raw_highlights, o.highlights, 0f..100f, "${o.highlights.roundToInt()}") { onOptions(o.copy(highlights = it)) }
                RawSlider(R.string.raw_shadows, o.shadows, 0f..100f, "${o.shadows.roundToInt()}") { onOptions(o.copy(shadows = it)) }
                RawSlider(R.string.raw_contrast, o.contrast, -100f..100f, "${o.contrast.roundToInt()}") { onOptions(o.copy(contrast = it)) }
                RawSlider(R.string.raw_saturation, o.saturation, -100f..100f, "${o.saturation.roundToInt()}") { onOptions(o.copy(saturation = it)) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.raw_half_size), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Switch(checked = o.halfSize, onCheckedChange = { onOptions(o.copy(halfSize = it)) }, modifier = Modifier.testTag("switch_raw_half"))
                }
                TextButton(onClick = { onOptions(RawDevelopOptions(halfSize = o.halfSize)) }) { Text(stringResource(R.string.raw_reset), fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(
                onClick = onApply,
                enabled = !state.busy,
                colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                modifier = Modifier.testTag("btn_raw_apply")
            ) { Text(stringResource(R.string.raw_open)) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) } }
    )
}

@Composable
private fun RawSlider(label: Int, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(shown, color = Color.LightGray, fontSize = 12.sp)
    }
    Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range, modifier = Modifier.height(32.dp))
}
