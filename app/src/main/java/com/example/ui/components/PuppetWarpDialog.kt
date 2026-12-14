package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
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
import com.example.engine.PuppetWarp
import com.example.ui.theme.IndigoPrimary
import com.example.ui.theme.StudioSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Puppet Warp: tap to pin the image, drag a pin to bend it; the other pins hold their places.
 * [onApply] gets the pins as (source x, source y, target x, target y) fractions of the image.
 */
@Composable
fun PuppetWarpDialog(source: Bitmap, onDismiss: () -> Unit, onApply: (List<FloatArray>, Boolean) -> Unit) {
    val work by produceState<Bitmap?>(null, source) {
        value = withContext(Dispatchers.Default) {
            val s = min(1f, 1024f / maxOf(source.width, source.height))
            if (s < 1f) Bitmap.createScaledBitmap(source, (source.width * s).roundToInt().coerceAtLeast(1), (source.height * s).roundToInt().coerceAtLeast(1), true)
            else source
        }
    }
    val pins = remember { mutableStateListOf<PuppetWarp.Pin>() }
    var selected by remember { mutableIntStateOf(-1) }
    var rigid by remember { mutableStateOf(true) }
    var version by remember { mutableIntStateOf(0) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val grabRadius = with(density) { 24.dp.toPx() }

    fun layout(): Triple<Float, Float, Float>? {
        val w = work ?: return null
        if (box.width == 0 || box.height == 0) return null
        val s = min(box.width * 0.8f / w.width, box.height * 0.8f / w.height)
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
                    Text(stringResource(R.string.puppet_title), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { pins.clear(); selected = -1; version++ }) { Text(stringResource(R.string.warp_reset), fontSize = 12.sp) }
                    Button(
                        onClick = {
                            val w = work ?: return@Button
                            onApply(pins.map { floatArrayOf(it.sx / w.width, it.sy / w.height, it.tx / w.width, it.ty / w.height) }, rigid)
                        },
                        enabled = pins.any { it.sx != it.tx || it.sy != it.ty },
                        colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                        modifier = Modifier.testTag("btn_puppet_apply")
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
                                var hit = -1; var best = grabRadius
                                for ((k, p) in pins.withIndex()) {
                                    val d = hypot(ox + p.tx * s - down.position.x, oy + p.ty * s - down.position.y)
                                    if (d < best) { best = d; hit = k }
                                }
                                if (hit < 0) {
                                    // A new pin where the image is, at its current (warped) place.
                                    val ix = (down.position.x - ox) / s; val iy = (down.position.y - oy) / s
                                    if (ix < 0 || iy < 0 || ix > w.width || iy > w.height) return@awaitEachGesture
                                    // The pin's source point: undo the current warp near it (pins move little).
                                    val o = FloatArray(2)
                                    var sx = ix; var sy = iy
                                    repeat(8) {
                                        PuppetWarp.map(sx, sy, pins, rigid, out = o)
                                        sx += ix - o[0]; sy += iy - o[1]
                                    }
                                    pins.add(PuppetWarp.Pin(sx, sy, ix, iy))
                                    hit = pins.size - 1
                                }
                                selected = hit
                                version++
                                down.consume()
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) break
                                    val d = ch.positionChange()
                                    if (d != Offset.Zero) {
                                        val p = pins[hit]
                                        p.tx += d.x / s; p.ty += d.y / s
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
                            val grid = 28
                            val (verts, _) = PuppetWarp.mesh(w.width.toFloat(), w.height.toFloat(), pins.toList(), rigid, grid)
                            for (k in verts.indices step 2) { verts[k] = ox + verts[k] * s; verts[k + 1] = oy + verts[k + 1] * s }
                            drawContext.canvas.nativeCanvas.drawBitmapMesh(w, grid, grid, verts, 0, null, 0,
                                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG))
                            // The mesh, faintly.
                            val line = Color.White.copy(alpha = 0.18f)
                            for (j in 0..grid step 2) for (i in 0 until grid) {
                                val a = (j * (grid + 1) + i) * 2; val b = a + 2
                                drawLine(line, Offset(verts[a], verts[a + 1]), Offset(verts[b], verts[b + 1]), strokeWidth = 1f)
                            }
                            for (i in 0..grid step 2) for (j in 0 until grid) {
                                val a = (j * (grid + 1) + i) * 2; val b = ((j + 1) * (grid + 1) + i) * 2
                                drawLine(line, Offset(verts[a], verts[a + 1]), Offset(verts[b], verts[b + 1]), strokeWidth = 1f)
                            }
                            for ((k, p) in pins.withIndex()) {
                                val c = Offset(ox + p.tx * s, oy + p.ty * s)
                                drawCircle(Color.Black, radius = 9f, center = c)
                                drawCircle(if (k == selected) Color(0xFFFFC857) else Color.White, radius = 7f, center = c)
                            }
                        }
                    }
                }
                Text(stringResource(R.string.puppet_hint), color = Color.Gray, fontSize = 11.sp, modifier = Modifier.padding(vertical = 4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = rigid, onClick = { rigid = true; version++ }, label = { Text(stringResource(R.string.puppet_rigid), fontSize = 12.sp) }, modifier = Modifier.testTag("chip_puppet_rigid"))
                    FilterChip(selected = !rigid, onClick = { rigid = false; version++ }, label = { Text(stringResource(R.string.puppet_normal), fontSize = 12.sp) }, modifier = Modifier.testTag("chip_puppet_normal"))
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(
                        onClick = { if (selected in pins.indices) { pins.removeAt(selected); selected = -1; version++ } },
                        enabled = selected in pins.indices,
                        modifier = Modifier.testTag("btn_puppet_remove")
                    ) { Text(stringResource(R.string.puppet_remove_pin), fontSize = 12.sp) }
                }
            }
        }
    }
}

/** Content-Aware Scale: new width and height (%), what to protect, and whether the canvas follows. */
@Composable
fun ContentAwareScaleDialog(onDismiss: () -> Unit, onApply: (Float, Float, Boolean, Boolean) -> Unit) {
    var wPct by remember { mutableFloatStateOf(100f) }
    var hPct by remember { mutableFloatStateOf(100f) }
    var protect by remember { mutableStateOf(true) }
    var canvas by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioSurface,
        title = { Text(stringResource(R.string.cas_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.cas_info), color = Color.LightGray, fontSize = 12.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.cas_width), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text("${wPct.roundToInt()}%", color = Color.LightGray, fontSize = 12.sp)
                }
                Slider(value = wPct, onValueChange = { wPct = it }, valueRange = 40f..200f, modifier = Modifier.testTag("slider_cas_width"))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.cas_height), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text("${hPct.roundToInt()}%", color = Color.LightGray, fontSize = 12.sp)
                }
                Slider(value = hPct, onValueChange = { hPct = it }, valueRange = 40f..200f, modifier = Modifier.testTag("slider_cas_height"))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.cas_protect_subject), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Switch(checked = protect, onCheckedChange = { protect = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.cas_resize_canvas), color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Switch(checked = canvas, onCheckedChange = { canvas = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onApply(wPct, hPct, protect, canvas) },
                enabled = wPct.roundToInt() != 100 || hPct.roundToInt() != 100,
                colors = ButtonDefaults.buttonColors(containerColor = IndigoPrimary),
                modifier = Modifier.testTag("btn_cas_apply")
            ) { Text(stringResource(R.string.action_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } }
    )
}
