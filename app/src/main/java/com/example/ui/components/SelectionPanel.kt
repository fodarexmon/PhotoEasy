package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ExpandMore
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
import com.example.data.model.SelectionMode
import com.example.data.model.SelectionToolType
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.IndigoPrimary
import com.example.ui.theme.PinkAccent
import com.example.ui.theme.StudioSurface
import com.example.ui.theme.StudioSurfaceVariant

@Composable
fun SelectionPanel(
    selectedTool: SelectionToolType,
    selectionMode: SelectionMode,
    brushSizeDp: Float,
    tolerance: Int,
    isContiguous: Boolean = true,
    wandOptions: com.example.engine.WandOptions = com.example.engine.WandOptions(),
    onWandOptionsChange: (com.example.engine.WandOptions) -> Unit = {},
    isQuickAutoEnhance: Boolean = true,
    onToggleQuickAutoEnhance: (Boolean) -> Unit = {},
    isQuickSampleAll: Boolean = false,
    onToggleQuickSampleAll: (Boolean) -> Unit = {},
    /** Quick Selection has its own colour tolerance and edge sensitivity. */
    quickTolerance: Int = 35,
    onQuickToleranceChange: (Int) -> Unit = {},
    quickEdgeSensitivity: Int = 60,
    onQuickEdgeSensitivityChange: (Int) -> Unit = {},
    quickHardness: Int = 60,
    quickSpacing: Int = 25,
    onQuickBrushChange: (Int, Int) -> Unit = { _, _ -> },
    /** Photoshop's Select › Similar and Select › Grow (by colour); null hides them. */
    onSelectSimilar: (() -> Unit)? = null,
    onGrowByColour: (() -> Unit)? = null,
    canUndoSelection: Boolean,
    canRedoSelection: Boolean,
    onToolSelect: (SelectionToolType) -> Unit,
    onModeSelect: (SelectionMode) -> Unit,
    onBrushSizeChange: (Float) -> Unit,
    onToleranceChange: (Int) -> Unit,
    onToggleContiguous: (Boolean) -> Unit = {},
    onSelectAllClick: () -> Unit,
    onInvertClick: () -> Unit,
    onClearClick: () -> Unit,
    onCopyLayerClick: () -> Unit,
    /** Pixel commands on the selection (null hides them). */
    onCutLayerClick: (() -> Unit)? = null,
    onDeletePixelsClick: (() -> Unit)? = null,
    onFillClick: (() -> Unit)? = null,
    onStrokeClick: (() -> Unit)? = null,
    onUndoSelection: () -> Unit,
    onRedoSelection: () -> Unit,
    onSelectSubject: () -> Unit = {},
    onRemoveBackground: () -> Unit = {},
    onReplaceSky: () -> Unit = {},
    onOpenRefineEdgeDialog: () -> Unit = {},
    isMagneticSnap: Boolean = false,
    onToggleMagneticSnap: () -> Unit = {},
    isQuickMaskView: Boolean = false,
    onToggleQuickMask: () -> Unit = {},
    shapeFromCenter: Boolean = false,
    onToggleShapeFromCenter: (Boolean) -> Unit = {},
    shapeLockSquare: Boolean = false,
    onToggleShapeLockSquare: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .background(StudioSurface)
            .padding(vertical = 10.dp)
    ) {
        // --- 1. Intelligent AI Selection & Hair Refine Super Bar ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // One-Tap Intelligent Subject Detection
            Button(
                onClick = onSelectSubject,
                colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .testTag("btn_select_subject")
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.select_subject),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // Professional Edge & Hair Matting Dialog trigger
            Button(
                onClick = onOpenRefineEdgeDialog,
                colors = ButtonDefaults.buttonColors(containerColor = PinkAccent),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .testTag("btn_open_refine_edge")
            ) {
                Icon(Icons.Default.ContentCut, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.select_refine_advanced),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // One tap: subject kept, background removed / replaced; or a new sky.
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onRemoveBackground,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).heightIn(min = 44.dp).testTag("btn_remove_background")
            ) {
                Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.remove_bg_button), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = onReplaceSky,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f).heightIn(min = 44.dp).testTag("btn_replace_sky")
            ) {
                Icon(Icons.Default.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.sky_replace_button), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }

        Spacer(Modifier.height(8.dp))

        // --- 2. Tool Type Selection Bar ---
        LazyToolRow {
            SelectionToolChip(stringResource(R.string.select_quick_selection_short), selectedTool == SelectionToolType.QUICK_SELECTION) { onToolSelect(SelectionToolType.QUICK_SELECTION) }
            SelectionToolChip(stringResource(R.string.select_brush), selectedTool == SelectionToolType.QUICK_BRUSH) { onToolSelect(SelectionToolType.QUICK_BRUSH) }
            SelectionToolChip(stringResource(R.string.select_rectangle), selectedTool == SelectionToolType.RECTANGLE) { onToolSelect(SelectionToolType.RECTANGLE) }
            SelectionToolChip(stringResource(R.string.select_ellipse), selectedTool == SelectionToolType.ELLIPSE) { onToolSelect(SelectionToolType.ELLIPSE) }
            SelectionToolChip(stringResource(R.string.select_lasso_short), selectedTool == SelectionToolType.LASSO) { onToolSelect(SelectionToolType.LASSO) }
            SelectionToolChip(stringResource(R.string.select_polygon_short), selectedTool == SelectionToolType.POLYGON) { onToolSelect(SelectionToolType.POLYGON) }
            SelectionToolChip(stringResource(R.string.select_wand_short), selectedTool == SelectionToolType.MAGIC_WAND) { onToolSelect(SelectionToolType.MAGIC_WAND) }
            SelectionToolChip(stringResource(R.string.select_move_selection), selectedTool == SelectionToolType.MOVE_SELECTION) { onToolSelect(SelectionToolType.MOVE_SELECTION) }
        }

        Spacer(Modifier.height(6.dp))

        // --- 3. Selection Mode (Replace, Add, Subtract, Intersect) ---
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SelectionMode.values().forEach { mode ->
                FilterChip(
                    selected = mode == selectionMode,
                    onClick = { onModeSelect(mode) },
                    label = {
                        Text(
                            text = when (mode) {
                                SelectionMode.REPLACE -> stringResource(R.string.select_mode_replace)
                                SelectionMode.ADD -> stringResource(R.string.select_mode_add)
                                SelectionMode.SUBTRACT -> stringResource(R.string.select_mode_subtract)
                                SelectionMode.INTERSECT -> stringResource(R.string.select_mode_intersect)
                            },
                            fontSize = 12.sp
                        )
                    }
                )
            }
        }

        // --- 4. Tool-Specific Controls ---
        if (selectedTool == SelectionToolType.QUICK_SELECTION) {
            Text(
                stringResource(R.string.select_quick_mode_hint),
                color = Color.LightGray,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
            )
            SelectionSlider(
                label = stringResource(R.string.select_brush_size),
                valueLabel = brushSizeDp.toInt().toString(),
                value = brushSizeDp,
                valueRange = 8f..140f,
                onValueChange = onBrushSizeChange
            )
            SelectionSlider(
                label = stringResource(R.string.select_tolerance),
                valueLabel = quickTolerance.toString(),
                value = quickTolerance.toFloat(),
                valueRange = 5f..100f,
                onValueChange = { onQuickToleranceChange(it.toInt()) }
            )
            SelectionSlider(
                label = stringResource(R.string.select_quick_edge_sensitivity),
                valueLabel = "${quickEdgeSensitivity}%",
                value = quickEdgeSensitivity.toFloat(),
                valueRange = 0f..100f,
                onValueChange = { onQuickEdgeSensitivityChange(it.toInt()) }
            )
            SelectionSlider(
                label = stringResource(R.string.select_brush_hardness),
                valueLabel = "${quickHardness}%",
                value = quickHardness.toFloat(),
                valueRange = 10f..100f,
                onValueChange = { onQuickBrushChange(it.toInt(), quickSpacing) }
            )
            SelectionSlider(
                label = stringResource(R.string.select_brush_spacing),
                valueLabel = "${quickSpacing}%",
                value = quickSpacing.toFloat(),
                valueRange = 1f..100f,
                onValueChange = { onQuickBrushChange(quickHardness, it.toInt()) }
            )
            Text(
                stringResource(R.string.select_quick_subtract_hint),
                color = Color.Gray,
                fontSize = 10.sp,
                modifier = Modifier.padding(horizontal = 14.dp)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = isQuickAutoEnhance,
                    onClick = { onToggleQuickAutoEnhance(!isQuickAutoEnhance) },
                    label = { Text(stringResource(R.string.select_auto_enhance), fontSize = 12.sp) }
                )
                FilterChip(
                    selected = isQuickSampleAll,
                    onClick = { onToggleQuickSampleAll(!isQuickSampleAll) },
                    label = { Text(stringResource(R.string.select_sample_all_layers), fontSize = 12.sp) }
                )
            }
        }

        if (selectedTool == SelectionToolType.QUICK_BRUSH) {
            SelectionSlider(
                label = stringResource(R.string.select_brush_size),
                valueLabel = brushSizeDp.toInt().toString(),
                value = brushSizeDp,
                valueRange = 4f..120f,
                onValueChange = onBrushSizeChange
            )
        }

        if (selectedTool == SelectionToolType.RECTANGLE || selectedTool == SelectionToolType.ELLIPSE) {
            Text(
                stringResource(R.string.select_shape_hint),
                color = Color.LightGray,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = shapeFromCenter,
                    onClick = { onToggleShapeFromCenter(!shapeFromCenter) },
                    label = { Text(stringResource(R.string.select_shape_from_center), fontSize = 12.sp) }
                )
                FilterChip(
                    selected = shapeLockSquare,
                    onClick = { onToggleShapeLockSquare(!shapeLockSquare) },
                    label = {
                        Text(
                            stringResource(if (selectedTool == SelectionToolType.ELLIPSE) R.string.select_shape_circle else R.string.select_shape_square),
                            fontSize = 12.sp
                        )
                    }
                )
            }
        }

        if (selectedTool == SelectionToolType.POLYGON) {
            Text(
                stringResource(R.string.select_polygon_hint),
                color = Color.LightGray,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
            )
        }

        if (selectedTool == SelectionToolType.MOVE_SELECTION) {
            Text(
                stringResource(R.string.select_move_hint),
                color = Color.LightGray,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
            )
        }

        if (selectedTool == SelectionToolType.LASSO || selectedTool == SelectionToolType.POLYGON) {
            // Magnetic Edge Snap toggle (points snap live to nearby edges while drawing)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.refine_magnetic_snap), color = Color.White, fontSize = 12.sp)
                Switch(
                    checked = isMagneticSnap,
                    onCheckedChange = { onToggleMagneticSnap() },
                    colors = SwitchDefaults.colors(checkedThumbColor = CyanAccent)
                )
            }
        }

        if (selectedTool == SelectionToolType.MAGIC_WAND) {
            Text(
                stringResource(R.string.select_wand_drag_hint),
                color = Color.LightGray,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
            )
            // Photoshop's tolerance (0..255 per RGB channel) or the perceptual one (1..100).
            val psTol = wandOptions.photoshopTolerance
            SelectionSlider(
                label = stringResource(if (psTol) R.string.select_tolerance_ps else R.string.select_tolerance),
                valueLabel = tolerance.toString(),
                value = tolerance.toFloat(),
                valueRange = if (psTol) 0f..255f else 1f..100f,
                onValueChange = { onToleranceChange(it.toInt()) }
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !psTol,
                    onClick = { onWandOptionsChange(wandOptions.copy(photoshopTolerance = false)) },
                    label = { Text(stringResource(R.string.select_wand_tol_perceptual), fontSize = 12.sp) }
                )
                FilterChip(
                    selected = psTol,
                    onClick = { onWandOptionsChange(wandOptions.copy(photoshopTolerance = true)) },
                    label = { Text(stringResource(R.string.select_wand_tol_photoshop), fontSize = 12.sp) },
                    modifier = Modifier.testTag("chip_wand_ps_tolerance")
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = isContiguous,
                    onClick = { onToggleContiguous(true) },
                    label = { Text(stringResource(R.string.select_wand_contiguous), fontSize = 12.sp) }
                )
                FilterChip(
                    selected = !isContiguous,
                    onClick = { onToggleContiguous(false) },
                    label = { Text(stringResource(R.string.select_wand_all_colors), fontSize = 12.sp) }
                )
            }
            // Sample size: the tapped colour is averaged over this square (less sensitive to noise).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.select_wand_sample), color = Color.LightGray, fontSize = 12.sp)
                listOf(
                    1 to R.string.select_wand_sample_point,
                    3 to R.string.select_wand_sample_3,
                    5 to R.string.select_wand_sample_5
                ).forEach { (size, res) ->
                    FilterChip(
                        selected = wandOptions.sampleSize == size,
                        onClick = { onWandOptionsChange(wandOptions.copy(sampleSize = size)) },
                        label = { Text(stringResource(res), fontSize = 12.sp) }
                    )
                }
                // Photoshop's larger averages (noisy photos, patterned fabric).
                listOf(11, 31, 51, 101).forEach { size ->
                    FilterChip(
                        selected = wandOptions.sampleSize == size,
                        onClick = { onWandOptionsChange(wandOptions.copy(sampleSize = size)) },
                        label = { Text("${size}×$size", fontSize = 12.sp) },
                        modifier = Modifier.testTag("chip_wand_sample_$size")
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = wandOptions.smartGradient,
                    onClick = { onWandOptionsChange(wandOptions.copy(smartGradient = !wandOptions.smartGradient)) },
                    label = { Text(stringResource(R.string.select_wand_smart_gradient), fontSize = 12.sp) }
                )
                FilterChip(
                    selected = wandOptions.cleanNoise,
                    onClick = { onWandOptionsChange(wandOptions.copy(cleanNoise = !wandOptions.cleanNoise)) },
                    label = { Text(stringResource(R.string.select_wand_clean_noise), fontSize = 12.sp) }
                )
                FilterChip(
                    selected = wandOptions.softEdges,
                    onClick = { onWandOptionsChange(wandOptions.copy(softEdges = !wandOptions.softEdges)) },
                    label = { Text(stringResource(R.string.select_wand_soft_edges), fontSize = 12.sp) }
                )
                FilterChip(
                    selected = wandOptions.sampleAllLayers,
                    onClick = { onWandOptionsChange(wandOptions.copy(sampleAllLayers = !wandOptions.sampleAllLayers)) },
                    label = { Text(stringResource(R.string.select_sample_all_layers), fontSize = 12.sp) }
                )
            }
        }

        // Selection undo / redo. All refinement lives in one place: Refine Edge & Hair.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.select_refine_moved_hint),
                color = Color.Gray,
                fontSize = 11.sp,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onUndoSelection, enabled = canUndoSelection, modifier = Modifier.size(44.dp)) {
                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.selection_undo))
            }
            IconButton(onClick = onRedoSelection, enabled = canRedoSelection, modifier = Modifier.size(44.dp)) {
                Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.selection_redo))
            }
        }

        // Output and Mask Management Buttons
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = isQuickMaskView,
                onClick = onToggleQuickMask,
                label = { Text(stringResource(R.string.select_quick_mask_view), fontSize = 12.sp) },
                modifier = Modifier.heightIn(min = 44.dp).testTag("chip_quick_mask")
            )
            OutlinedButton(onClick = onSelectAllClick, modifier = Modifier.heightIn(min = 44.dp)) { Text(stringResource(R.string.select_all), fontSize = 12.sp) }
            OutlinedButton(onClick = onInvertClick, modifier = Modifier.heightIn(min = 44.dp)) { Text(stringResource(R.string.select_invert), fontSize = 12.sp) }
            onGrowByColour?.let {
                OutlinedButton(onClick = it, modifier = Modifier.heightIn(min = 44.dp).testTag("btn_sel_grow_colour")) { Text(stringResource(R.string.select_grow_colour), fontSize = 12.sp) }
            }
            onSelectSimilar?.let {
                OutlinedButton(onClick = it, modifier = Modifier.heightIn(min = 44.dp).testTag("btn_sel_similar")) { Text(stringResource(R.string.select_similar), fontSize = 12.sp) }
            }
            OutlinedButton(onClick = onClearClick, modifier = Modifier.heightIn(min = 44.dp)) { Text(stringResource(R.string.select_clear), fontSize = 12.sp) }
            Button(
                onClick = onCopyLayerClick,
                colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                modifier = Modifier.heightIn(min = 44.dp)
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.select_copy_layer), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        // Edit commands on the selected pixels of the layer (Photoshop's Edit menu).
        if (onCutLayerClick != null || onDeletePixelsClick != null || onFillClick != null || onStrokeClick != null) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                onCutLayerClick?.let {
                    OutlinedButton(onClick = it, modifier = Modifier.heightIn(min = 44.dp).testTag("btn_sel_cut_layer")) {
                        Icon(Icons.Default.ContentCut, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.select_cut_layer), fontSize = 12.sp)
                    }
                }
                onDeletePixelsClick?.let {
                    OutlinedButton(onClick = it, modifier = Modifier.heightIn(min = 44.dp).testTag("btn_sel_delete")) {
                        Text(stringResource(R.string.select_delete_pixels), fontSize = 12.sp)
                    }
                }
                onFillClick?.let {
                    OutlinedButton(onClick = it, modifier = Modifier.heightIn(min = 44.dp).testTag("btn_sel_fill")) {
                        Text(stringResource(R.string.sel_fill_more), fontSize = 12.sp)
                    }
                }
                onStrokeClick?.let {
                    OutlinedButton(onClick = it, modifier = Modifier.heightIn(min = 44.dp).testTag("btn_sel_stroke")) {
                        Text(stringResource(R.string.sel_stroke_more), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun LazyToolRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content
    )
}

@Composable
private fun SelectionToolChip(text: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text, fontSize = 12.sp) },
        modifier = Modifier.heightIn(min = 44.dp)
    )
}

@Composable
private fun SelectionSlider(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null
) {
    Column(Modifier.padding(horizontal = 14.dp, vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = Color.White, fontSize = 12.sp)
            Text(valueLabel, color = IndigoPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Slider(value = value, onValueChange = onValueChange, valueRange = valueRange, onValueChangeFinished = onValueChangeFinished)
    }
}

@Composable
private fun RefineButton(text: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 44.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
    ) { Text(text, fontSize = 12.sp) }
}
