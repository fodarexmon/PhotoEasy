package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** View > Grid, rulers and guides. */
@Composable
fun ViewOptionsDialog(
    gridMode: Int,
    gridDivisions: Int,
    showRulers: Boolean,
    showGuides: Boolean,
    snapToGuides: Boolean,
    guideCount: Int,
    onChange: (gridMode: Int, gridDivisions: Int, showRulers: Boolean, showGuides: Boolean, snapToGuides: Boolean) -> Unit,
    onAddGuide: (vertical: Boolean) -> Unit,
    onClearGuides: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurface,
        title = { Text(stringResource(R.string.view_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.view_grid), color = Color.LightGray, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to R.string.view_grid_none, 1 to R.string.view_grid_thirds, 2 to R.string.view_grid_cells).forEach { (m, label) ->
                        FilterChip(
                            selected = gridMode == m,
                            onClick = { onChange(m, gridDivisions, showRulers, showGuides, snapToGuides) },
                            label = { Text(stringResource(label), fontSize = 12.sp) },
                            modifier = Modifier.heightIn(min = 44.dp).testTag("chip_grid_$m")
                        )
                    }
                }
                if (gridMode == 2) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.view_grid_cells_count), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Text("$gridDivisions", color = Color.LightGray, fontSize = 12.sp)
                    }
                    Slider(
                        value = gridDivisions.toFloat(), valueRange = 2f..32f, steps = 29,
                        onValueChange = { onChange(gridMode, it.roundToInt(), showRulers, showGuides, snapToGuides) },
                        modifier = Modifier.testTag("slider_grid_cells")
                    )
                }
                ViewSwitch(R.string.view_rulers, showRulers, "switch_rulers") { onChange(gridMode, gridDivisions, it, showGuides, snapToGuides) }
                ViewSwitch(R.string.view_guides, showGuides, "switch_guides") { onChange(gridMode, gridDivisions, showRulers, it, snapToGuides) }
                ViewSwitch(R.string.view_snap_guides, snapToGuides, "switch_snap_guides") { onChange(gridMode, gridDivisions, showRulers, showGuides, it) }
                Text(stringResource(R.string.view_guides_hint), color = Color.Gray, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { onAddGuide(true) }, modifier = Modifier.weight(1f).heightIn(min = 44.dp)) { Text(stringResource(R.string.view_add_vguide), fontSize = 11.sp) }
                    OutlinedButton(onClick = { onAddGuide(false) }, modifier = Modifier.weight(1f).heightIn(min = 44.dp)) { Text(stringResource(R.string.view_add_hguide), fontSize = 11.sp) }
                }
                TextButton(onClick = onClearGuides, enabled = guideCount > 0) { Text(stringResource(R.string.view_clear_guides), fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss, colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary)) { Text(stringResource(R.string.action_done)) }
        }
    )
}

@Composable
private fun ViewSwitch(label: Int, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.testTag(tag))
    }
}
