package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.IndigoPrimary
import com.example.ui.theme.StudioSurface
import kotlin.math.roundToInt

private val bgSwatches = listOf(
    0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFF5F5F5.toInt(), 0xFF1E88E5.toInt(), 0xFF43A047.toInt(),
    0xFFE53935.toInt(), 0xFFFDD835.toInt(), 0xFF8E24AA.toInt()
)

/**
 * Remove Background: the subject of the selected layer stays (as a mask), and behind it goes
 * nothing, a colour, a photo or the blurred original background.
 */
@Composable
fun RemoveBackgroundDialog(
    onDismiss: () -> Unit,
    onApply: (mode: Int, color: Int, blur: Float) -> Unit,
    onPickPhoto: () -> Unit
) {
    var mode by remember { mutableIntStateOf(0) }
    var color by remember { mutableIntStateOf(0xFFFFFFFF.toInt()) }
    var blur by remember { mutableFloatStateOf(50f) }
    var custom by remember { mutableStateOf(false) }
    if (custom) {
        CustomColorPickerDialog(initialColorHex = color, onDismiss = { custom = false },
            onColorConfirmed = { color = it or (0xFF shl 24); custom = false })
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurface,
        title = { Text(stringResource(R.string.remove_bg_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.remove_bg_info), color = Color.LightGray, fontSize = 12.sp)
                val modes = listOf(
                    0 to R.string.remove_bg_transparent, 1 to R.string.remove_bg_color,
                    2 to R.string.remove_bg_photo, 3 to R.string.remove_bg_blur
                )
                modes.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { (m, label) ->
                            FilterChip(
                                selected = mode == m,
                                onClick = { mode = m },
                                label = { Text(stringResource(label), fontSize = 12.sp) },
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp).testTag("chip_remove_bg_$m")
                            )
                        }
                    }
                }
                when (mode) {
                    1 -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            bgSwatches.forEach { c ->
                                Box(
                                    Modifier.size(28.dp).clip(CircleShape).background(Color(c))
                                        .border(BorderStroke(if (c == color) 3.dp else 1.dp, if (c == color) IndigoPrimary else Color.Gray), CircleShape)
                                        .clickable { color = c }
                                )
                            }
                        }
                        TextButton(onClick = { custom = true }) { Text(stringResource(R.string.text_custom_color), fontSize = 12.sp) }
                    }
                    2 -> Text(stringResource(R.string.remove_bg_photo_info), color = Color.LightGray, fontSize = 12.sp)
                    3 -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.remove_bg_blur_amount), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            Text("${blur.roundToInt()}%", color = Color.LightGray, fontSize = 12.sp)
                        }
                        Slider(value = blur, onValueChange = { blur = it }, valueRange = 0f..100f, modifier = Modifier.testTag("slider_remove_bg_blur"))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { if (mode == 2) onPickPhoto() else onApply(mode, color, blur) },
                colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                modifier = Modifier.testTag("btn_remove_bg_apply")
            ) { Text(stringResource(if (mode == 2) R.string.remove_bg_choose_photo else R.string.action_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } }
    )
}
