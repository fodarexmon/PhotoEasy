package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.engine.WarpMesh
import com.example.ui.theme.IndigoPrimary
import com.example.ui.theme.StudioSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private val WARP_STYLES = listOf(
    WarpMesh.Style.ARC to R.string.warp_arc, WarpMesh.Style.ARC_LOWER to R.string.warp_arc_lower,
    WarpMesh.Style.ARC_UPPER to R.string.warp_arc_upper, WarpMesh.Style.ARCH to R.string.warp_arch,
    WarpMesh.Style.BULGE to R.string.warp_bulge, WarpMesh.Style.SHELL_LOWER to R.string.warp_shell_lower,
    WarpMesh.Style.SHELL_UPPER to R.string.warp_shell_upper, WarpMesh.Style.FLAG to R.string.warp_flag,
    WarpMesh.Style.WAVE to R.string.warp_wave, WarpMesh.Style.RISE to R.string.warp_rise,
    WarpMesh.Style.FISHEYE to R.string.warp_fisheye, WarpMesh.Style.INFLATE to R.string.warp_inflate,
    WarpMesh.Style.SQUEEZE to R.string.warp_squeeze, WarpMesh.Style.TWIST to R.string.warp_twist
)

/**
 * Warp (Photoshop's Edit > Transform > Warp): drag the grid's 16 points, or start from a shape
 * with a bend. [onApply] gets the mesh in units of the layer's size.
 */
@Composable
fun WarpDialog(source: Bitmap, onDismiss: () -> Unit, onApply: (WarpMesh) -> Unit) {
    val work by produceState<Bitmap?>(null, source) {
        value = withContext(Dispatchers.Default) {
            val s = min(1f, 1024f / maxOf(source.width, source.height))
            if (s < 1f) Bitmap.createScaledBitmap(source, (source.width * s).roundToInt().coerceAtLeast(1), (source.height * s).roundToInt().coerceAtLeast(1), true)
            else source
        }
    }
    var mesh by remember { mutableStateOf(WarpMesh()) }
    var version by remember { mutableIntStateOf(0) }
    var style by remember { mutableStateOf<WarpMesh.Style?>(null) }
    var bend by remember { mutableFloatStateOf(50f) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val grabRadius = with(density) { 28.dp.toPx() }

    fun usePreset(s: WarpMesh.Style?, b: Float) {
        val w = work ?: return
        mesh = if (s == null) WarpMesh() else WarpMesh.preset(s, b / 100f, w.height / w.width.toFloat().coerceAtLeast(1f))
        version++
    }

    // The layer fits in the middle 64 % of the view, leaving room for warps that grow outwards.
    fun layout(): Triple<Float, Float, Float>? {
        val w = work ?: return null
        if (box.width == 0 || box.height == 0) return null
        val s = min(box.width * 0.64f / w.width, box.height * 0.64f / w.height)
        return Triple(s, (box.width - w.width * s) / 2f, (box.height - w.height * s) / 2f)
    }

    val barsPadding = hostSystemBarsPadding()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(
            shape = RoundedCornerShape(16.dp), color = StudioSurface,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
            modifier = Modifier.padding(barsPadding).fillMaxSize().padding(6.dp)
        ) {
            Column(Modifier.fillMaxSize().padding(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.action_cancel), tint = Color.LightGray) }
                    Text(stringResource(R.string.warp_title), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { style = null; usePreset(null, bend) }) { Text(stringResource(R.string.warp_reset), fontSize = 12.sp) }
                    Button(
                        onClick = { onApply(mesh.copy()) },
                        enabled = !mesh.isIdentity,
                        colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                        modifier = Modifier.testTag("btn_warp_apply")
                    ) { Text(stringResource(R.string.filter_apply), fontWeight = FontWeight.Bold) }
                }

                Box(
                    Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.4f))
                        .onSizeChanged { box = it }
                        .pointerInput(work) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                val (s, ox, oy) = layout() ?: return@awaitEachGesture
                                val w = work ?: return@awaitEachGesture
                                // Nearest control point under the finger.
                                var hit = -1; var best = grabRadius
                                for (k in 0 until 16) {
                                    val px = ox + mesh.pts[k * 2] * w.width * s
                                    val py = oy + mesh.pts[k * 2 + 1] * w.height * s
                                    val d = hypot(px - down.position.x, py - down.position.y)
                                    if (d < best) { best = d; hit = k }
                                }
                                if (hit < 0) return@awaitEachGesture
                                down.consume()
                                style = null
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) break
                                    val d = ch.positionChange()
                                    if (d != Offset.Zero) {
                                        mesh.pts[hit * 2] += d.x / (w.width * s)
                                        mesh.pts[hit * 2 + 1] += d.y / (w.height * s)
                                        version++
                                        ch.consume()
                                    }
                                }
                            }
                        }
                ) {
                    val w = work
                    if (w == null) {
                        CircularProgressIndicator(color = IndigoPrimary, modifier = Modifier.align(Alignment.Center))
                    } else {
                        Canvas(Modifier.fillMaxSize()) {
                            val redraw = version; if (redraw < 0) return@Canvas
                            val (s, ox, oy) = layout() ?: return@Canvas
                            val grid = 32
                            val verts = FloatArray((grid + 1) * (grid + 1) * 2)
                            val o = FloatArray(2)
                            var k = 0
                            for (j in 0..grid) for (i in 0..grid) {
                                mesh.eval(i / grid.toFloat(), j / grid.toFloat(), o)
                                verts[k++] = ox + o[0] * w.width * s
                                verts[k++] = oy + o[1] * w.height * s
                            }
                            drawContext.canvas.nativeCanvas.drawBitmapMesh(w, grid, grid, verts, 0, null, 0,
                                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG))
                            // Grid lines at the thirds, along the warp.
                            val line = Color.White.copy(alpha = 0.75f)
                            for (q in 0..3) {
                                val pu = Path(); val pv = Path()
                                for (t in 0..24) {
                                    val f = t / 24f
                                    mesh.eval(f, q / 3f, o)
                                    val ax = ox + o[0] * w.width * s; val ay = oy + o[1] * w.height * s
                                    if (t == 0) pu.moveTo(ax, ay) else pu.lineTo(ax, ay)
                                    mesh.eval(q / 3f, f, o)
                                    val bx = ox + o[0] * w.width * s; val by = oy + o[1] * w.height * s
                                    if (t == 0) pv.moveTo(bx, by) else pv.lineTo(bx, by)
                                }
                                drawPath(pu, line, style = Stroke(1.5f))
                                drawPath(pv, line, style = Stroke(1.5f))
                            }
                            // Control points: corners larger.
                            for (jj in 0..3) for (ii in 0..3) {
                                val p = Offset(ox + mesh.x(ii, jj) * w.width * s, oy + mesh.y(ii, jj) * w.height * s)
                                val corner = (ii == 0 || ii == 3) && (jj == 0 || jj == 3)
                                drawCircle(Color.White, radius = if (corner) 9f else 7f, center = p)
                                drawCircle(IndigoPrimary, radius = if (corner) 6f else 4.5f, center = p)
                            }
                        }
                    }
                }

                Text(stringResource(R.string.warp_hint), color = Color.Gray, fontSize = 11.sp, modifier = Modifier.padding(vertical = 4.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    WARP_STYLES.forEach { (st, label) ->
                        FilterChip(
                            selected = style == st,
                            onClick = { style = st; usePreset(st, bend) },
                            label = { Text(stringResource(label), fontSize = 11.sp) },
                            modifier = Modifier.testTag("warp_${st.name.lowercase()}")
                        )
                    }
                }
                if (style != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.warp_bend), color = Color.White, fontSize = 12.sp)
                        Slider(
                            value = bend, onValueChange = { bend = it; usePreset(style, it) }, valueRange = -100f..100f,
                            colors = SliderDefaults.colors(thumbColor = IndigoPrimary, activeTrackColor = IndigoPrimary),
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).testTag("slider_warp_bend")
                        )
                        Text("${bend.roundToInt()}", color = IndigoPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
