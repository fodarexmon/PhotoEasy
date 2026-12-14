package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.engine.CollageTemplates
import com.example.ui.theme.IndigoPrimary
import com.example.ui.theme.StudioSurface
import kotlin.math.roundToInt

private val collageAspects = listOf(1f to "1:1", 0.8f to "4:5", 1.5f to "3:2", 16f / 9f to "16:9", 9f / 16f to "9:16")
private val collageColors = listOf(0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFF5F0E6.toInt(), 0xFF1F2937.toInt(), 0xFFFDE68A.toInt(), 0xFFFBCFE8.toInt())

/** New collage: a layout for the picked photos, the canvas shape, spacing, corners and background. */
@Composable
fun CollageDialog(
    count: Int,
    onDismiss: () -> Unit,
    onCreate: (cells: List<FloatArray>, aspect: Float, gap: Float, radius: Float, background: Int) -> Unit
) {
    val templates = remember(count) { CollageTemplates.forCount(count) }
    var t by remember { mutableIntStateOf(0) }
    var aspect by remember { mutableFloatStateOf(1f) }
    var gap by remember { mutableFloatStateOf(2f) }
    var radius by remember { mutableFloatStateOf(0f) }
    var bg by remember { mutableIntStateOf(0xFFFFFFFF.toInt()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurface,
        title = { Text(stringResource(R.string.collage_title, count), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    templates.forEachIndexed { i, cells ->
                        val sel = i == t
                        Box(
                            Modifier.size(72.dp).clip(RoundedCornerShape(8.dp))
                                .border(BorderStroke(if (sel) 2.dp else 1.dp, if (sel) IndigoPrimary else Color.DarkGray), RoundedCornerShape(8.dp))
                                .clickable { t = i }.padding(6.dp).testTag("collage_template_$i")
                        ) {
                            Canvas(Modifier.fillMaxSize()) {
                                // Preview in the chosen shape, centred.
                                val pw = if (aspect >= 1f) size.width else size.height * aspect
                                val ph = if (aspect >= 1f) size.width / aspect else size.height
                                val ox = (size.width - pw) / 2f; val oy = (size.height - ph) / 2f
                                drawRect(Color(bg), Offset(ox, oy), Size(pw, ph))
                                for (c in cells) {
                                    val r = CollageTemplates.cellRect(c, 1000, (1000 / aspect).roundToInt(), gap / 100f)
                                    val sx = pw / 1000f; val sy = ph / (1000f / aspect)
                                    drawRoundRect(
                                        Color(0xFF6366F1), Offset(ox + r[0] * sx, oy + r[1] * sy), Size((r[2] - r[0]) * sx, (r[3] - r[1]) * sy),
                                        cornerRadius = CornerRadius(radius / 100f * minOf(pw, ph))
                                    )
                                }
                            }
                        }
                    }
                }
                Text(stringResource(R.string.collage_shape), color = Color.LightGray, fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    collageAspects.forEach { (a, label) ->
                        FilterChip(selected = aspect == a, onClick = { aspect = a }, label = { Text(label, fontSize = 12.sp) })
                    }
                }
                Text(stringResource(R.string.collage_spacing, gap.roundToInt()), color = Color.LightGray, fontSize = 12.sp)
                Slider(value = gap, onValueChange = { gap = it }, valueRange = 0f..8f, modifier = Modifier.testTag("slider_collage_gap"))
                Text(stringResource(R.string.collage_corners, radius.roundToInt()), color = Color.LightGray, fontSize = 12.sp)
                Slider(value = radius, onValueChange = { radius = it }, valueRange = 0f..12f)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    collageColors.forEach { c ->
                        Box(
                            Modifier.size(28.dp).clip(CircleShape).background(Color(c))
                                .border(if (bg == c) 3.dp else 1.dp, if (bg == c) IndigoPrimary else Color.Gray, CircleShape)
                                .clickable { bg = c }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(templates[t.coerceIn(0, templates.size - 1)], aspect, gap / 100f, radius / 100f, bg) },
                colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                modifier = Modifier.testTag("btn_collage_create")
            ) { Text(stringResource(R.string.collage_create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } }
    )
}
