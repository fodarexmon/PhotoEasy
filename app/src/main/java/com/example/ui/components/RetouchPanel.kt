package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.engine.RetouchBrush
import com.example.engine.RetouchTool
import com.example.engine.ToneRange
import com.example.engine.BrushTip
import com.example.engine.FillMode
import com.example.engine.FillPattern
import com.example.engine.GradientType
import com.example.ui.theme.AmberAccent
import com.example.ui.theme.IndigoPrimary
import com.example.ui.theme.StudioSurface
import com.example.ui.theme.StudioSurfaceVariant
import kotlin.math.roundToInt

private fun retouchIcon(t: RetouchTool): ImageVector = when (t) {
    RetouchTool.BRUSH -> Icons.Default.Brush
    RetouchTool.ERASER -> Icons.Default.AutoFixNormal
    RetouchTool.HEAL -> Icons.Default.AutoFixHigh
    RetouchTool.BLUR -> Icons.Default.BlurOn
    RetouchTool.SHARPEN -> Icons.Default.Details
    RetouchTool.SMUDGE -> Icons.Default.Fingerprint
    RetouchTool.DODGE -> Icons.Default.Brightness7
    RetouchTool.BURN -> Icons.Default.Brightness4
    RetouchTool.CLONE -> Icons.Default.ContentCopy
    RetouchTool.PATCH -> Icons.Default.Healing
    RetouchTool.FILL -> Icons.Default.FormatColorFill
    RetouchTool.RED_EYE -> Icons.Default.RemoveRedEye
}

private fun retouchLabel(t: RetouchTool): Int = when (t) {
    RetouchTool.BRUSH -> R.string.tool_brush
    RetouchTool.ERASER -> R.string.tool_eraser
    RetouchTool.HEAL -> R.string.tool_heal
    RetouchTool.BLUR -> R.string.retouch_blur
    RetouchTool.SHARPEN -> R.string.retouch_sharpen
    RetouchTool.SMUDGE -> R.string.retouch_smudge
    RetouchTool.DODGE -> R.string.retouch_dodge
    RetouchTool.BURN -> R.string.retouch_burn
    RetouchTool.CLONE -> R.string.retouch_clone
    RetouchTool.PATCH -> R.string.retouch_patch
    RetouchTool.FILL -> R.string.retouch_fill
    RetouchTool.RED_EYE -> R.string.retouch_red_eye
}

/** Options of the Tools tab (Photoshop's Blur, Sharpen, Smudge, Dodge, Burn, Clone Stamp, Patch, Paint Bucket). */
@Composable
fun RetouchPanel(
    tool: RetouchTool,
    sizeDp: Float,
    brush: RetouchBrush,
    hasCloneSource: Boolean,
    isPickingSource: Boolean,
    hasSelection: Boolean,
    onToolChange: (RetouchTool) -> Unit,
    onSizeChange: (Float) -> Unit,
    onBrushChange: (RetouchBrush) -> Unit,
    onPickSourceChange: (Boolean) -> Unit,
    /** Clone Source panel: saved sources (5 slots) and the one in use. */
    cloneSources: List<Boolean> = List(5) { false },
    cloneSlot: Int = 0,
    onCloneSlot: (Int) -> Unit = {},
    onSelectArea: () -> Unit,
    patchSelecting: Boolean = true,
    onPatchSelectingChange: (Boolean) -> Unit = {},
    isFillPicking: Boolean = false,
    onFillPickingChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    // 1 = main colour, 2 = second colour (gradients and patterns), 0 = closed.
    var customColor by remember { mutableIntStateOf(0) }
    if (customColor != 0) {
        CustomColorPickerDialog(
            initialColorHex = if (customColor == 1) brush.fillColor else brush.fillColor2,
            onDismiss = { customColor = 0 },
            onColorConfirmed = {
                val c = it or 0xFF000000.toInt()
                onBrushChange(if (customColor == 1) brush.copy(fillColor = c) else brush.copy(fillColor2 = c)); customColor = 0
            }
        )
    }
    Column(
        modifier
            .fillMaxWidth()
            .background(StudioSurface)
            .verticalScroll(rememberScrollState())
            .padding(12.dp)
    ) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RetouchTool.values().forEach { t ->
                val sel = t == tool
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .width(72.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (sel) IndigoPrimary.copy(alpha = 0.35f) else StudioSurfaceVariant)
                        .clickable { onToolChange(t) }
                        .padding(vertical = 8.dp)
                        .testTag("retouch_${t.name.lowercase()}")
                ) {
                    Icon(retouchIcon(t), contentDescription = null, tint = if (sel) Color.White else Color.LightGray, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.height(2.dp))
                    Text(stringResource(retouchLabel(t)), color = if (sel) Color.White else Color.LightGray, fontSize = 10.sp, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        if (tool == RetouchTool.PATCH) {
            Text(stringResource(R.string.retouch_patch_info), color = Color.LightGray, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            // Step 1: draw the area (built-in Lasso); step 2: drag it onto a clean area.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = patchSelecting,
                    onClick = { onPatchSelectingChange(true) },
                    label = { Text(stringResource(R.string.retouch_patch_mode_lasso), fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Default.Gesture, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.weight(1f).testTag("patch_mode_lasso")
                )
                FilterChip(
                    selected = !patchSelecting,
                    enabled = hasSelection,
                    onClick = { onPatchSelectingChange(false) },
                    label = { Text(stringResource(R.string.retouch_patch_mode_drag), fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Default.OpenWith, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.weight(1f).testTag("patch_mode_drag")
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(
                    when {
                        patchSelecting -> R.string.retouch_patch_lasso_hint
                        hasSelection -> R.string.retouch_patch_ready
                        else -> R.string.retouch_patch_needs_selection
                    }
                ),
                color = AmberAccent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
            )
            TextButton(onClick = onSelectArea) {
                Icon(Icons.Default.SelectAll, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.retouch_select_area), fontSize = 12.sp)
            }
            PatchOptionsSection(brush.patch) { onBrushChange(brush.copy(patch = it)) }
        } else if (tool == RetouchTool.BRUSH || tool == RetouchTool.ERASER) {
            if (tool == RetouchTool.BRUSH) {
                ColorPickRow(brush.fillColor, isFillPicking, onFillPickingChange, { customColor = 1 }) { onBrushChange(brush.copy(fillColor = it)) }
            } else {
                Text(stringResource(R.string.brush_eraser_info), color = Color.LightGray, fontSize = 12.sp)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    BrushTip.ROUND to R.string.brush_tip_round, BrushTip.CALLIGRAPHY to R.string.brush_tip_calligraphy,
                    BrushTip.SPRAY to R.string.brush_tip_spray, BrushTip.CHALK to R.string.brush_tip_chalk
                ).forEach { (tip, label) ->
                    FilterChip(selected = brush.brushTip == tip, onClick = { onBrushChange(brush.copy(brushTip = tip)) }, label = { Text(stringResource(label), fontSize = 12.sp) })
                }
            }
            RSlider(R.string.retouch_size, sizeDp, 1f..400f, "${sizeDp.roundToInt()} dp", onSizeChange)
            RSlider(R.string.retouch_hardness, brush.hardness * 100f, 0f..100f, "${(brush.hardness * 100).roundToInt()}%") { onBrushChange(brush.copy(hardness = it / 100f)) }
            RSlider(R.string.retouch_opacity, brush.brushOpacity * 100f, 1f..100f, "${(brush.brushOpacity * 100).roundToInt()}%") { onBrushChange(brush.copy(brushOpacity = it / 100f)) }
            RSlider(R.string.brush_flow, brush.brushFlow * 100f, 1f..100f, "${(brush.brushFlow * 100).roundToInt()}%") { onBrushChange(brush.copy(brushFlow = it / 100f)) }
            RSlider(R.string.brush_spacing, brush.brushSpacing * 100f, 2f..100f, "${(brush.brushSpacing * 100).roundToInt()}%") { onBrushChange(brush.copy(brushSpacing = it / 100f)) }
            RSlider(R.string.brush_smoothing, brush.brushSmoothing * 100f, 0f..95f, "${(brush.brushSmoothing * 100).roundToInt()}%") { onBrushChange(brush.copy(brushSmoothing = it / 100f)) }
        } else if (tool == RetouchTool.HEAL) {
            Text(stringResource(R.string.heal_info), color = Color.LightGray, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            RSlider(R.string.retouch_size, sizeDp, 4f..200f, "${sizeDp.roundToInt()} dp", onSizeChange)
            HealOptionsSection(brush.heal) { onBrushChange(brush.copy(heal = it)) }
        } else if (tool == RetouchTool.FILL) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(FillMode.COLOR to R.string.fill_mode_color, FillMode.GRADIENT to R.string.fill_mode_gradient, FillMode.PATTERN to R.string.fill_mode_pattern)
                    .forEach { (m, label) ->
                        FilterChip(selected = brush.fillMode == m, onClick = { onBrushChange(brush.copy(fillMode = m)) },
                            label = { Text(stringResource(label), fontSize = 12.sp) }, modifier = Modifier.weight(1f))
                    }
            }
            Text(
                stringResource(
                    when (brush.fillMode) {
                        FillMode.COLOR -> R.string.retouch_fill_info
                        FillMode.GRADIENT -> R.string.fill_gradient_info
                        FillMode.PATTERN -> R.string.fill_pattern_info
                    }
                ),
                color = Color.LightGray, fontSize = 12.sp
            )
            Spacer(Modifier.height(6.dp))
            ColorPickRow(brush.fillColor, isFillPicking, onFillPickingChange, { customColor = 1 }) { onBrushChange(brush.copy(fillColor = it)) }
            if (brush.fillMode != FillMode.COLOR) {
                val second = !(brush.fillMode == FillMode.GRADIENT && brush.gradientToTransparent)
                if (second) {
                    Text(stringResource(R.string.fill_second_color), color = Color.LightGray, fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)).background(Color(brush.fillColor2)))
                        TextButton(onClick = { customColor = 2 }) { Text(stringResource(R.string.text_custom_color), fontSize = 12.sp) }
                        TextButton(onClick = { onBrushChange(brush.copy(fillColor = brush.fillColor2, fillColor2 = brush.fillColor)) }) {
                            Icon(Icons.Default.SwapHoriz, contentDescription = stringResource(R.string.fill_swap_colors), modifier = Modifier.size(18.dp))
                        }
                    }
                    ColorSwatchesRow(selectedColorHex = brush.fillColor2, onColorSelect = { onBrushChange(brush.copy(fillColor2 = it or 0xFF000000.toInt())) })
                }
            }
            if (brush.fillMode == FillMode.GRADIENT) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(GradientType.LINEAR to R.string.gradient_linear, GradientType.RADIAL to R.string.gradient_radial, GradientType.REFLECTED to R.string.gradient_reflected)
                        .forEach { (g, label) ->
                            FilterChip(selected = brush.gradientType == g, onClick = { onBrushChange(brush.copy(gradientType = g)) },
                                label = { Text(stringResource(label), fontSize = 12.sp) }, modifier = Modifier.weight(1f))
                        }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.gradient_to_transparent), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Switch(checked = brush.gradientToTransparent, onCheckedChange = { onBrushChange(brush.copy(gradientToTransparent = it)) })
                }
            }
            if (brush.fillMode == FillMode.PATTERN) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        FillPattern.CHECKER to R.string.pattern_checker, FillPattern.STRIPES to R.string.pattern_stripes,
                        FillPattern.DOTS to R.string.pattern_dots, FillPattern.GRID to R.string.pattern_grid,
                        FillPattern.BRICKS to R.string.pattern_bricks, FillPattern.WAVES to R.string.pattern_waves,
                        FillPattern.NOISE to R.string.pattern_noise, FillPattern.MARBLE to R.string.pattern_marble
                    ).forEach { (pt, label) ->
                        FilterChip(selected = brush.pattern == pt, onClick = { onBrushChange(brush.copy(pattern = pt)) }, label = { Text(stringResource(label), fontSize = 12.sp) })
                    }
                }
                RSlider(R.string.pattern_scale, brush.patternScale, 10f..400f, "${brush.patternScale.roundToInt()}%") { onBrushChange(brush.copy(patternScale = it)) }
            }
            RSlider(R.string.retouch_opacity, brush.fillOpacity * 100f, 1f..100f, "${(brush.fillOpacity * 100).roundToInt()}%") { onBrushChange(brush.copy(fillOpacity = it / 100f)) }
            RSlider(R.string.fill_tolerance, brush.fillTolerance.toFloat(), 0f..255f, "${brush.fillTolerance}") { onBrushChange(brush.copy(fillTolerance = it.roundToInt())) }
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.fill_contiguous), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = brush.fillContiguous, onCheckedChange = { onBrushChange(brush.copy(fillContiguous = it)) })
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.fill_anti_alias), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = brush.fillAntiAlias, onCheckedChange = { onBrushChange(brush.copy(fillAntiAlias = it)) })
            }
        } else {
            if (tool == RetouchTool.RED_EYE) Text(stringResource(R.string.red_eye_info), color = Color.LightGray, fontSize = 12.sp)
            RSlider(R.string.retouch_size, sizeDp, 4f..400f, "${sizeDp.roundToInt()} dp", onSizeChange)
            RSlider(R.string.retouch_hardness, brush.hardness * 100f, 0f..100f, "${(brush.hardness * 100).roundToInt()}%") { onBrushChange(brush.copy(hardness = it / 100f)) }
            val strengthLabel = when (tool) {
                RetouchTool.DODGE, RetouchTool.BURN -> R.string.retouch_exposure
                RetouchTool.CLONE -> R.string.retouch_opacity
                RetouchTool.RED_EYE -> R.string.red_eye_darken
                else -> R.string.retouch_strength
            }
            RSlider(strengthLabel, brush.strength * 100f, 1f..100f, "${(brush.strength * 100).roundToInt()}%") { onBrushChange(brush.copy(strength = it / 100f)) }

            if (tool == RetouchTool.DODGE || tool == RetouchTool.BURN) {
                Text(stringResource(R.string.retouch_range), color = Color.LightGray, fontSize = 12.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(ToneRange.SHADOWS to R.string.adjk_tone_shadows, ToneRange.MIDTONES to R.string.adjk_tone_midtones, ToneRange.HIGHLIGHTS to R.string.adjk_tone_highlights)
                        .forEach { (r, label) ->
                            FilterChip(
                                selected = brush.range == r,
                                onClick = { onBrushChange(brush.copy(range = r)) },
                                label = { Text(stringResource(label), fontSize = 12.sp) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.retouch_protect_tones), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Switch(checked = brush.protectTones, onCheckedChange = { onBrushChange(brush.copy(protectTones = it)) })
                }
            }

            if (tool == RetouchTool.CLONE) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = isPickingSource,
                        onClick = { onPickSourceChange(!isPickingSource) },
                        label = { Text(stringResource(R.string.retouch_set_source), fontSize = 12.sp) },
                        leadingIcon = { Icon(Icons.Default.AddLocation, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("retouch_set_source")
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            when {
                                isPickingSource -> R.string.retouch_tap_source
                                hasCloneSource -> R.string.retouch_clone_ready
                                else -> R.string.retouch_set_source_first
                            }
                        ),
                        color = if (isPickingSource) AmberAccent else Color.LightGray,
                        fontSize = 11.sp
                    )
                }
                CloneOptionsSection(brush.clone, cloneSources, cloneSlot, onCloneSlot) { onBrushChange(brush.copy(clone = it)) }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (tool != RetouchTool.FILL) Text(stringResource(R.string.retouch_hint), color = Color.Gray, fontSize = 11.sp)
    }
}

/** Current colour, eyedropper and custom colour, then the preset swatches. */
@Composable
private fun ColorPickRow(color: Int, picking: Boolean, onPicking: (Boolean) -> Unit, onCustom: () -> Unit, onColor: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(Color(color)))
        Spacer(Modifier.width(8.dp))
        FilterChip(
            selected = picking,
            onClick = { onPicking(!picking) },
            label = { Text(stringResource(R.string.fill_eyedropper), fontSize = 12.sp) },
            leadingIcon = { Icon(Icons.Default.Colorize, contentDescription = null, modifier = Modifier.size(16.dp)) },
            modifier = Modifier.testTag("fill_eyedropper")
        )
        Spacer(Modifier.width(6.dp))
        TextButton(onClick = onCustom) { Text(stringResource(R.string.text_custom_color), fontSize = 12.sp) }
    }
    if (picking) Text(stringResource(R.string.fill_pick_hint), color = AmberAccent, fontSize = 11.sp)
    ColorSwatchesRow(selectedColorHex = color, onColorSelect = { onColor(it or 0xFF000000.toInt()) })
}

@Composable
private fun RSlider(label: Int, value: Float, range: ClosedFloatingPointRange<Float>, valueText: String, onValue: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(label), color = Color.LightGray, fontSize = 12.sp)
        Text(valueText, color = IndigoPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
    Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onValue, valueRange = range)
}


/** Patch options (Photoshop's options bar): Normal or Content-Aware, and their settings. */
@Composable
private fun PatchOptionsSection(o: com.example.engine.PatchOptions, onChange: (com.example.engine.PatchOptions) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = !o.contentAware, onClick = { onChange(o.copy(contentAware = false)) },
                label = { Text(stringResource(R.string.patch_mode_normal), fontSize = 12.sp) },
                modifier = Modifier.weight(1f).testTag("patch_normal")
            )
            FilterChip(
                selected = o.contentAware, onClick = { onChange(o.copy(contentAware = true)) },
                label = { Text(stringResource(R.string.patch_mode_content_aware), fontSize = 12.sp) },
                modifier = Modifier.weight(1f).testTag("patch_content_aware")
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = !o.destination, onClick = { onChange(o.copy(destination = false)) },
                label = { Text(stringResource(R.string.patch_source), fontSize = 12.sp) },
                modifier = Modifier.weight(1f).testTag("patch_source")
            )
            FilterChip(
                selected = o.destination, onClick = { onChange(o.copy(destination = true)) },
                label = { Text(stringResource(R.string.patch_destination), fontSize = 12.sp) },
                modifier = Modifier.weight(1f).testTag("patch_destination")
            )
        }
        Text(
            stringResource(if (o.destination) R.string.patch_destination_hint else R.string.patch_source_hint),
            color = Color.Gray, fontSize = 11.sp
        )
        if (!o.contentAware) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.patch_transparent), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = o.transparent, onCheckedChange = { onChange(o.copy(transparent = it)) }, modifier = Modifier.testTag("patch_transparent"))
            }
            PatchStepSlider(R.string.patch_diffusion, o.diffusion, 1..7) { onChange(o.copy(diffusion = it)) }
        } else {
            PatchStepSlider(R.string.patch_structure, o.structure, 1..7) { onChange(o.copy(structure = it)) }
            PatchStepSlider(R.string.patch_color, o.color, 0..10) { onChange(o.copy(color = it)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.patch_sample_all), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Switch(checked = o.sampleAllLayers, onCheckedChange = { onChange(o.copy(sampleAllLayers = it)) }, modifier = Modifier.testTag("patch_sample_all"))
        }
        if (o.sampleAllLayers) Text(stringResource(R.string.patch_sample_all_hint), color = Color.Gray, fontSize = 11.sp)
    }
}

@Composable
private fun PatchStepSlider(label: Int, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Text(stringResource(label), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text("$value", color = IndigoPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value.toFloat(), onValueChange = { onChange(it.roundToInt().coerceIn(range)) },
            valueRange = range.first.toFloat()..range.last.toFloat(), steps = (range.last - range.first - 1).coerceAtLeast(0),
            colors = SliderDefaults.colors(thumbColor = IndigoPrimary, activeTrackColor = IndigoPrimary),
            modifier = Modifier.height(32.dp)
        )
    }
}


/** Spot Healing options: type, blend mode, brush hardness, Sample All Layers. */
@Composable
private fun HealOptionsSection(o: com.example.engine.HealOptions, onChange: (com.example.engine.HealOptions) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.heal_type), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                com.example.engine.HealType.CONTENT_AWARE to R.string.heal_type_content_aware,
                com.example.engine.HealType.PROXIMITY to R.string.heal_type_proximity,
                com.example.engine.HealType.CREATE_TEXTURE to R.string.heal_type_texture
            ).forEach { (t, label) ->
                FilterChip(selected = o.type == t, onClick = { onChange(o.copy(type = t)) },
                    label = { Text(stringResource(label), fontSize = 11.sp, maxLines = 2) },
                    modifier = Modifier.weight(1f).heightIn(min = 40.dp).testTag("heal_type_${t.name.lowercase()}"))
            }
        }
        Text(
            stringResource(when (o.type) {
                com.example.engine.HealType.CONTENT_AWARE -> R.string.heal_type_content_aware_hint
                com.example.engine.HealType.PROXIMITY -> R.string.heal_type_proximity_hint
                com.example.engine.HealType.CREATE_TEXTURE -> R.string.heal_type_texture_hint
            }),
            color = Color.Gray, fontSize = 11.sp
        )
        Text(stringResource(R.string.heal_mode), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                com.example.engine.HealBlend.NORMAL to R.string.heal_mode_normal, com.example.engine.HealBlend.REPLACE to R.string.heal_mode_replace,
                com.example.engine.HealBlend.MULTIPLY to R.string.heal_mode_multiply, com.example.engine.HealBlend.SCREEN to R.string.heal_mode_screen,
                com.example.engine.HealBlend.DARKEN to R.string.heal_mode_darken, com.example.engine.HealBlend.LIGHTEN to R.string.heal_mode_lighten,
                com.example.engine.HealBlend.COLOR to R.string.heal_mode_color, com.example.engine.HealBlend.LUMINOSITY to R.string.heal_mode_luminosity
            ).forEach { (md, label) ->
                FilterChip(selected = o.mode == md, onClick = { onChange(o.copy(mode = md)) },
                    label = { Text(stringResource(label), fontSize = 11.sp) }, modifier = Modifier.testTag("heal_mode_${md.name.lowercase()}"))
            }
        }
        if (o.mode != com.example.engine.HealBlend.REPLACE) {
            Row(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.heal_hardness), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text("${(o.hardness * 100).roundToInt()}%", color = IndigoPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Slider(value = o.hardness, onValueChange = { onChange(o.copy(hardness = it)) },
                colors = SliderDefaults.colors(thumbColor = IndigoPrimary, activeTrackColor = IndigoPrimary), modifier = Modifier.height(32.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.patch_sample_all), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Switch(checked = o.sampleAllLayers, onCheckedChange = { onChange(o.copy(sampleAllLayers = it)) }, modifier = Modifier.testTag("heal_sample_all"))
        }
        if (o.sampleAllLayers) Text(stringResource(R.string.patch_sample_all_hint), color = Color.Gray, fontSize = 11.sp)
    }
}


/** Clone Stamp options and the Clone Source panel (slots, source transform, overlay). */
@Composable
private fun CloneOptionsSection(
    o: com.example.engine.CloneOptions, slots: List<Boolean>, slot: Int, onSlot: (Int) -> Unit,
    onChange: (com.example.engine.CloneOptions) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        // Sources.
        Text(stringResource(R.string.clone_sources), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (0 until 5).forEach { i ->
                FilterChip(
                    selected = slot == i, onClick = { onSlot(i) },
                    label = { Text("${i + 1}" + if (slots.getOrNull(i) == true) " ●" else "", fontSize = 12.sp) },
                    modifier = Modifier.weight(1f).testTag("clone_slot_$i")
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.clone_aligned), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Switch(checked = o.aligned, onCheckedChange = { onChange(o.copy(aligned = it)) }, modifier = Modifier.testTag("clone_aligned"))
        }
        Text(stringResource(if (o.aligned) R.string.clone_aligned_hint else R.string.clone_not_aligned_hint), color = Color.Gray, fontSize = 11.sp)
        // Sample.
        Text(stringResource(R.string.clone_sample), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                com.example.engine.CloneSample.CURRENT to R.string.clone_sample_current,
                com.example.engine.CloneSample.CURRENT_AND_BELOW to R.string.clone_sample_below,
                com.example.engine.CloneSample.ALL to R.string.clone_sample_all
            ).forEach { (sm, label) ->
                FilterChip(selected = o.sample == sm, onClick = { onChange(o.copy(sample = sm)) },
                    label = { Text(stringResource(label), fontSize = 11.sp, maxLines = 2) },
                    modifier = Modifier.weight(1f).heightIn(min = 40.dp).testTag("clone_sample_${sm.name.lowercase()}"))
            }
        }
        // Flow and mode.
        Row(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.clone_flow), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text("${(o.flow * 100).roundToInt()}%", color = IndigoPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Slider(value = o.flow, onValueChange = { onChange(o.copy(flow = it.coerceAtLeast(0.01f))) },
            colors = SliderDefaults.colors(thumbColor = IndigoPrimary, activeTrackColor = IndigoPrimary), modifier = Modifier.height(32.dp))
        Text(stringResource(R.string.heal_mode), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                com.example.engine.HealBlend.NORMAL to R.string.heal_mode_normal,
                com.example.engine.HealBlend.DARKEN to R.string.heal_mode_darken, com.example.engine.HealBlend.LIGHTEN to R.string.heal_mode_lighten,
                com.example.engine.HealBlend.MULTIPLY to R.string.heal_mode_multiply, com.example.engine.HealBlend.SCREEN to R.string.heal_mode_screen,
                com.example.engine.HealBlend.COLOR to R.string.heal_mode_color, com.example.engine.HealBlend.LUMINOSITY to R.string.heal_mode_luminosity
            ).forEach { (md, label) ->
                FilterChip(selected = o.mode == md, onClick = { onChange(o.copy(mode = md)) },
                    label = { Text(stringResource(label), fontSize = 11.sp) }, modifier = Modifier.testTag("clone_mode_${md.name.lowercase()}"))
            }
        }
        // Source transform.
        Text(stringResource(R.string.clone_transform), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
        CloneNumberSlider(R.string.clone_scale, o.scaleX, 10f..400f, "%") { v -> onChange(o.copy(scaleX = v, scaleY = v)) }
        CloneNumberSlider(R.string.clone_rotation, o.rotation, -180f..180f, "°") { v -> onChange(o.copy(rotation = v)) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = o.flipH, onClick = { onChange(o.copy(flipH = !o.flipH)) },
                label = { Text(stringResource(R.string.clone_flip_h), fontSize = 11.sp) }, modifier = Modifier.weight(1f).testTag("clone_flip_h"))
            FilterChip(selected = o.flipV, onClick = { onChange(o.copy(flipV = !o.flipV)) },
                label = { Text(stringResource(R.string.clone_flip_v), fontSize = 11.sp) }, modifier = Modifier.weight(1f).testTag("clone_flip_v"))
            TextButton(onClick = { onChange(o.copy(scaleX = 100f, scaleY = 100f, rotation = 0f, flipH = false, flipV = false)) }) {
                Text(stringResource(R.string.warp_reset), fontSize = 11.sp)
            }
        }
        // Overlay.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.clone_overlay), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Switch(checked = o.overlay, onCheckedChange = { onChange(o.copy(overlay = it)) }, modifier = Modifier.testTag("clone_overlay"))
        }
        if (o.overlay) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.clone_overlay_clipped), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = o.overlayClipped, onCheckedChange = { onChange(o.copy(overlayClipped = it)) })
            }
            CloneNumberSlider(R.string.clone_overlay_opacity, o.overlayOpacity * 100f, 10f..90f, "%") { v -> onChange(o.copy(overlayOpacity = v / 100f)) }
            Text(stringResource(R.string.clone_overlay_hint), color = Color.Gray, fontSize = 11.sp)
        }
    }
}

@Composable
private fun CloneNumberSlider(label: Int, value: Float, range: ClosedFloatingPointRange<Float>, unit: String, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Text(stringResource(label), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text("${value.roundToInt()}$unit", color = IndigoPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Slider(value = value.coerceIn(range), onValueChange = onChange, valueRange = range,
            colors = SliderDefaults.colors(thumbColor = IndigoPrimary, activeTrackColor = IndigoPrimary), modifier = Modifier.height(32.dp))
    }
}
