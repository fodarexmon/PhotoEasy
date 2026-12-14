package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.ShapeConfig
import com.example.data.model.ShapeKind
import com.example.ui.theme.IndigoPrimary
import com.example.ui.theme.StudioSurface
import kotlin.math.roundToInt

private val shapeSwatches = listOf(
    0xFF6366F1.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFE53935.toInt(), 0xFFFB8C00.toInt(),
    0xFFFDD835.toInt(), 0xFF43A047.toInt(), 0xFF1E88E5.toInt(), 0xFF8E24AA.toInt()
)

private fun kindIcon(k: ShapeKind): ImageVector = when (k) {
    ShapeKind.RECTANGLE -> Icons.Default.CropSquare
    ShapeKind.ROUNDED_RECT -> Icons.Default.CropDin
    ShapeKind.ELLIPSE -> Icons.Default.RadioButtonUnchecked
    ShapeKind.POLYGON -> Icons.Default.ChangeHistory
    ShapeKind.STAR -> Icons.Default.StarBorder
    ShapeKind.LINE -> Icons.Default.HorizontalRule
    ShapeKind.ARROW -> Icons.AutoMirrored.Filled.ArrowForward
    ShapeKind.HEART -> Icons.Default.FavoriteBorder
    ShapeKind.PATH -> Icons.Default.Gesture
}

private fun kindLabel(k: ShapeKind): Int = when (k) {
    ShapeKind.RECTANGLE -> R.string.shape_rectangle
    ShapeKind.ROUNDED_RECT -> R.string.shape_rounded
    ShapeKind.ELLIPSE -> R.string.shape_ellipse
    ShapeKind.POLYGON -> R.string.shape_polygon
    ShapeKind.STAR -> R.string.shape_star
    ShapeKind.LINE -> R.string.shape_line
    ShapeKind.ARROW -> R.string.shape_arrow
    ShapeKind.HEART -> R.string.shape_heart
    ShapeKind.PATH -> R.string.shape_pen
}

/** Shapes tool: kinds (the Pen last), fill, stroke and the kind's options; Pen actions. */
@Composable
fun ShapesPanel(
    style: ShapeConfig,
    editingLayer: Boolean,
    penPoints: Int,
    penClosed: Boolean,
    onKind: (ShapeKind) -> Unit,
    onStyle: (commit: Boolean, change: (ShapeConfig) -> ShapeConfig) -> Unit,
    onPenUndo: () -> Unit,
    onPenClear: () -> Unit,
    onPenClose: (Boolean) -> Unit,
    onPenToSelection: () -> Unit,
    onPenToShape: () -> Unit,
    onRasterize: () -> Unit
) {
    var customFor by remember { mutableIntStateOf(0) } // 1 fill, 2 stroke
    if (customFor != 0) {
        CustomColorPickerDialog(
            initialColorHex = if (customFor == 1) style.fillColor else style.strokeColor,
            onDismiss = { customFor = 0 },
            onColorConfirmed = { c ->
                val col = c or (0xFF shl 24)
                if (customFor == 1) onStyle(true) { it.copy(fillColor = col, fillEnabled = true) }
                else onStyle(true) { it.copy(strokeColor = col, strokeEnabled = true) }
                customFor = 0
            }
        )
    }
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.42f).dp
    Column(
        Modifier.fillMaxWidth().background(StudioSurface).heightIn(max = maxH).verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(ShapeKind.values().toList(), key = { it.name }) { k ->
                FilterChip(
                    selected = style.kind == k,
                    onClick = { onKind(k) },
                    leadingIcon = { Icon(kindIcon(k), contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(kindLabel(k)), fontSize = 12.sp) },
                    modifier = Modifier.heightIn(min = 44.dp).testTag("chip_shape_${k.name}")
                )
            }
        }
        val pen = style.kind == ShapeKind.PATH
        Text(
            stringResource(if (pen) R.string.pen_hint else if (editingLayer) R.string.shape_hint_editing else R.string.shape_hint),
            color = Color.LightGray, fontSize = 12.sp
        )
        if (pen) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onPenUndo, enabled = penPoints > 0, modifier = Modifier.heightIn(min = 44.dp).testTag("btn_pen_undo")) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.pen_undo_point), modifier = Modifier.size(16.dp))
                }
                OutlinedButton(onClick = onPenClear, enabled = penPoints > 0, modifier = Modifier.heightIn(min = 44.dp).testTag("btn_pen_clear")) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = stringResource(R.string.pen_clear), modifier = Modifier.size(16.dp))
                }
                FilterChip(
                    selected = penClosed,
                    onClick = { onPenClose(!penClosed) },
                    enabled = penPoints >= 3,
                    label = { Text(stringResource(R.string.pen_close), fontSize = 12.sp) },
                    modifier = Modifier.heightIn(min = 44.dp).testTag("chip_pen_close")
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = onPenToSelection, enabled = penPoints >= 3,
                    colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp).testTag("btn_pen_selection")
                ) { Text(stringResource(R.string.pen_to_selection), fontSize = 12.sp) }
                Button(
                    onClick = onPenToShape, enabled = penPoints >= 2,
                    colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp).testTag("btn_pen_shape")
                ) { Text(stringResource(R.string.pen_to_shape), fontSize = 12.sp) }
            }
        }
        val line = style.kind == ShapeKind.LINE || style.kind == ShapeKind.ARROW
        if (!line) {
            ColorRow(
                label = stringResource(R.string.shape_fill), enabled = style.fillEnabled, color = style.fillColor, tag = "fill",
                onToggle = { on -> onStyle(true) { it.copy(fillEnabled = on) } },
                onPick = { c -> onStyle(true) { it.copy(fillColor = c, fillEnabled = true) } },
                onCustom = { customFor = 1 }
            )
        }
        ColorRow(
            label = stringResource(if (line) R.string.shape_line_color else R.string.shape_stroke), enabled = line || style.strokeEnabled,
            color = if (line && !style.strokeEnabled) style.fillColor else style.strokeColor, tag = "stroke",
            onToggle = { on -> onStyle(true) { it.copy(strokeEnabled = on) } },
            onPick = { c -> onStyle(true) { it.copy(strokeColor = c, strokeEnabled = true) } },
            onCustom = { customFor = 2 },
            canToggle = !line
        )
        if (line || style.strokeEnabled) {
            ShapeSlider(stringResource(R.string.shape_stroke_width), style.strokeWidth, 1f..200f, "${style.strokeWidth.roundToInt()} px",
                { v -> onStyle(false) { it.copy(strokeWidth = v) } }, { onStyle(true) { it } })
        }
        when (style.kind) {
            ShapeKind.ROUNDED_RECT -> ShapeSlider(stringResource(R.string.shape_corner), style.cornerRadius * 100f, 0f..100f, "${(style.cornerRadius * 100).roundToInt()}%",
                { v -> onStyle(false) { it.copy(cornerRadius = v / 100f) } }, { onStyle(true) { it } })
            ShapeKind.POLYGON, ShapeKind.STAR -> {
                ShapeSlider(stringResource(if (style.kind == ShapeKind.STAR) R.string.shape_points else R.string.shape_sides), style.sides.toFloat(), 3f..24f, "${style.sides}",
                    { v -> onStyle(false) { it.copy(sides = v.roundToInt()) } }, { onStyle(true) { it } })
                if (style.kind == ShapeKind.STAR) ShapeSlider(stringResource(R.string.shape_inner), style.innerRatio * 100f, 5f..95f, "${(style.innerRatio * 100).roundToInt()}%",
                    { v -> onStyle(false) { it.copy(innerRatio = v / 100f) } }, { onStyle(true) { it } })
            }
            else -> {}
        }
        if (editingLayer) {
            TextButton(onClick = onRasterize, modifier = Modifier.testTag("btn_shape_rasterize")) { Text(stringResource(R.string.shape_rasterize), fontSize = 12.sp) }
        }
    }
}

@Composable
private fun ColorRow(
    label: String, enabled: Boolean, color: Int, tag: String,
    onToggle: (Boolean) -> Unit, onPick: (Int) -> Unit, onCustom: () -> Unit, canToggle: Boolean = true
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
            if (canToggle) Switch(checked = enabled, onCheckedChange = onToggle, modifier = Modifier.testTag("switch_shape_$tag"))
        }
        if (enabled) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                items(shapeSwatches) { c ->
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).background(Color(c))
                            .border(BorderStroke(if (c == color) 3.dp else 1.dp, if (c == color) IndigoPrimary else Color.Gray), CircleShape)
                            .clickable { onPick(c) }
                    )
                }
                item {
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).background(Color(0xFF2A2B36)).border(1.dp, Color.Gray, CircleShape).clickable { onCustom() },
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Palette, contentDescription = stringResource(R.string.text_custom_color), tint = Color.LightGray, modifier = Modifier.size(16.dp)) }
                }
            }
        }
    }
}

@Composable
private fun ShapeSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, onChange: (Float) -> Unit, onDone: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(shown, color = Color.LightGray, fontSize = 12.sp)
    }
    Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, onValueChangeFinished = onDone, valueRange = range)
}
