package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.example.R
import com.example.data.model.LayerStyle
import com.example.data.model.StrokePosition
import com.example.ui.theme.IndigoPrimary
import com.example.ui.theme.StudioSurface
import kotlin.math.roundToInt

/**
 * Layer Style (Photoshop's fx): Drop Shadow, Outer Glow, Inner Glow and Stroke for any layer.
 * Changes show live on the canvas ([onChange]); the panel leaves the canvas visible.
 */
@Composable
fun LayerStyleDialog(
    initial: LayerStyle,
    onChange: (LayerStyle) -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit
) {
    var st by remember { mutableStateOf(initial) }
    fun set(n: LayerStyle) { st = n; onChange(n) }
    // Which section is open (one at a time keeps the panel short).
    var open by remember {
        mutableIntStateOf(when { initial.shadowOn -> 0; initial.glowOn -> 1; initial.innerGlowOn -> 2; initial.strokeOn -> 3; else -> 0 })
    }
    var picking by remember { mutableIntStateOf(-1) }
    // The app window's bar sizes (Compose in a Dialog gets none: see rememberHostBarsPadding).
    val bars = rememberHostBarsPadding()
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        fullScreenUndimmed(LocalView.current)
        // The window is edge to edge: keep clear of the status and navigation bars, and use at
        // most 60% of what is left so the canvas stays visible.
        BoxWithConstraints(Modifier.fillMaxSize().padding(bars), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.fillMaxWidth().widthIn(max = 560.dp).heightIn(max = maxHeight * 0.6f).padding(8.dp)
                    .clip(RoundedCornerShape(16.dp)).background(StudioSurface).padding(14.dp)
            ) {
                Text(stringResource(R.string.layer_style_title), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Spacer(Modifier.height(6.dp))
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Section(0, R.string.fx_drop_shadow, st.shadowOn, open, { open = it }, { set(st.copy(shadowOn = it)) }) {
                        ColorLine(st.shadowColor) { picking = 0 }
                        Pct(R.string.fx_opacity, st.shadowOpacity) { set(st.copy(shadowOpacity = it)) }
                        Num(R.string.fx_angle, st.shadowAngle, -180f, 180f, "°") { set(st.copy(shadowAngle = it)) }
                        Num(R.string.fx_distance, st.shadowDistance, 0f, 200f, "px") { set(st.copy(shadowDistance = it)) }
                        Pct(R.string.fx_spread, st.shadowSpread) { set(st.copy(shadowSpread = it)) }
                        Num(R.string.fx_size, st.shadowSize, 0f, 150f, "px") { set(st.copy(shadowSize = it)) }
                    }
                    Section(1, R.string.fx_outer_glow, st.glowOn, open, { open = it }, { set(st.copy(glowOn = it)) }) {
                        ColorLine(st.glowColor) { picking = 1 }
                        Pct(R.string.fx_opacity, st.glowOpacity) { set(st.copy(glowOpacity = it)) }
                        Pct(R.string.fx_spread, st.glowSpread) { set(st.copy(glowSpread = it)) }
                        Num(R.string.fx_size, st.glowSize, 0f, 150f, "px") { set(st.copy(glowSize = it)) }
                    }
                    Section(2, R.string.fx_inner_glow, st.innerGlowOn, open, { open = it }, { set(st.copy(innerGlowOn = it)) }) {
                        ColorLine(st.innerGlowColor) { picking = 2 }
                        Pct(R.string.fx_opacity, st.innerGlowOpacity) { set(st.copy(innerGlowOpacity = it)) }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.fx_source), color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.width(76.dp))
                            FilterChip(selected = !st.innerGlowCenter, onClick = { set(st.copy(innerGlowCenter = false)) },
                                label = { Text(stringResource(R.string.fx_source_edge), fontSize = 12.sp) })
                            FilterChip(selected = st.innerGlowCenter, onClick = { set(st.copy(innerGlowCenter = true)) },
                                label = { Text(stringResource(R.string.fx_source_center), fontSize = 12.sp) })
                        }
                        Pct(R.string.fx_choke, st.innerGlowChoke) { set(st.copy(innerGlowChoke = it)) }
                        Num(R.string.fx_size, st.innerGlowSize, 0f, 150f, "px") { set(st.copy(innerGlowSize = it)) }
                    }
                    Section(3, R.string.fx_stroke, st.strokeOn, open, { open = it }, { set(st.copy(strokeOn = it)) }) {
                        ColorLine(st.strokeColor) { picking = 3 }
                        Num(R.string.fx_size, st.strokeSize, 1f, 100f, "px") { set(st.copy(strokeSize = it)) }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.fx_position), color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.width(76.dp))
                            listOf(StrokePosition.OUTSIDE to R.string.fx_pos_outside, StrokePosition.INSIDE to R.string.fx_pos_inside,
                                StrokePosition.CENTER to R.string.fx_pos_center).forEach { (v, l) ->
                                FilterChip(selected = st.strokePosition == v, onClick = { set(st.copy(strokePosition = v)) },
                                    label = { Text(stringResource(l), fontSize = 12.sp) }, modifier = Modifier.testTag("fx_stroke_pos_$v"))
                            }
                        }
                        Pct(R.string.fx_opacity, st.strokeOpacity) { set(st.copy(strokeOpacity = it)) }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { set(LayerStyle()) }, modifier = Modifier.testTag("fx_clear")) { Text(stringResource(R.string.fx_clear)) }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                    Button(onClick = onApply, colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                        modifier = Modifier.testTag("fx_apply")) { Text(stringResource(R.string.action_apply)) }
                }
            }
        }
    }
    if (picking >= 0) {
        val current = when (picking) { 0 -> st.shadowColor; 1 -> st.glowColor; 2 -> st.innerGlowColor; else -> st.strokeColor }
        CustomColorPickerDialog(
            initialColorHex = current,
            onDismiss = { picking = -1 },
            onColorConfirmed = { c ->
                set(when (picking) {
                    0 -> st.copy(shadowColor = c); 1 -> st.copy(glowColor = c); 2 -> st.copy(innerGlowColor = c); else -> st.copy(strokeColor = c)
                })
                picking = -1
            }
        )
    }
}

@Composable
private fun Section(
    index: Int, title: Int, on: Boolean, open: Int, onOpen: (Int) -> Unit, onToggle: (Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onOpen(if (open == index) -1 else index) }
            .padding(vertical = 2.dp).testTag("fx_section_$index"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = on, onCheckedChange = { onToggle(it); if (it) onOpen(index) }, modifier = Modifier.testTag("fx_on_$index"))
        Text(stringResource(title), color = Color.White, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f))
        Text(if (open == index) "▾" else "▸", color = Color.Gray, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 8.dp))
    }
    if (open == index) {
        Column(Modifier.padding(start = 12.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
    }
}

@Composable
private fun ColorLine(color: Int, onPick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.fx_color), color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.width(76.dp))
        Box(
            Modifier.size(30.dp).clip(CircleShape).background(Color(color)).border(2.dp, Color.White, CircleShape)
                .clickable(onClick = onPick).testTag("fx_color")
        )
    }
}

@Composable
private fun Pct(label: Int, value: Float, onValue: (Float) -> Unit) =
    Num(label, value * 100f, 0f, 100f, "%") { onValue(it / 100f) }

@Composable
private fun Num(label: Int, value: Float, min: Float, max: Float, unit: String, onValue: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(label), color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.width(76.dp))
        Slider(value = value.coerceIn(min, max), onValueChange = { onValue(it.roundToInt().toFloat()) }, valueRange = min..max,
            modifier = Modifier.weight(1f).height(32.dp))
        Text("${value.roundToInt()}$unit", color = IndigoPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(48.dp))
    }
}
