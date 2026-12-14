package com.example.engine

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.example.data.model.PathNode
import com.example.data.model.ShapeConfig
import com.example.data.model.ShapeKind
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Outlines and drawing of vector shape layers, in the shape's own box units. */
object ShapeRenderer {

    /** Corner points of a regular [n]-gon / star stretched to fill the box exactly. */
    internal fun polygonPoints(n: Int, w: Float, h: Float, star: Boolean, inner: Float): FloatArray {
        val count = if (star) n * 2 else n
        val pts = FloatArray(count * 2)
        for (i in 0 until count) {
            val a = -PI / 2 + i * 2 * PI / count
            val r = if (star && i % 2 == 1) inner.toDouble() else 1.0
            pts[2 * i] = (cos(a) * r).toFloat(); pts[2 * i + 1] = (sin(a) * r).toFloat()
        }
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (i in 0 until count) {
            minX = min(minX, pts[2 * i]); maxX = max(maxX, pts[2 * i]); minY = min(minY, pts[2 * i + 1]); maxY = max(maxY, pts[2 * i + 1])
        }
        val sx = w / (maxX - minX).coerceAtLeast(1e-6f); val sy = h / (maxY - minY).coerceAtLeast(1e-6f)
        for (i in 0 until count) { pts[2 * i] = (pts[2 * i] - minX) * sx; pts[2 * i + 1] = (pts[2 * i + 1] - minY) * sy }
        return pts
    }

    /** Line / arrow end points in the box. */
    internal fun lineEnds(c: ShapeConfig): FloatArray =
        if (c.lineFlip) floatArrayOf(0f, c.height, c.width, 0f) else floatArrayOf(0f, 0f, c.width, c.height)

    /** Cubic Bézier path through Pen anchors. */
    fun nodesPath(nodes: List<PathNode>, closed: Boolean, path: Path = Path()): Path {
        if (nodes.isEmpty()) return path
        path.moveTo(nodes[0].x, nodes[0].y)
        for (i in 1 until nodes.size) {
            val a = nodes[i - 1]; val b = nodes[i]
            path.cubicTo(a.outX, a.outY, b.inX, b.inY, b.x, b.y)
        }
        if (closed && nodes.size > 2) {
            val a = nodes.last(); val b = nodes[0]
            path.cubicTo(a.outX, a.outY, b.inX, b.inY, b.x, b.y)
            path.close()
        }
        return path
    }

    /** The shape's outline (the area that is filled), in box units. Lines have none. */
    fun outline(c: ShapeConfig): Path {
        val w = c.width.coerceAtLeast(1f); val h = c.height.coerceAtLeast(1f)
        val p = Path()
        when (c.kind) {
            ShapeKind.RECTANGLE -> p.addRect(0f, 0f, w, h, Path.Direction.CW)
            ShapeKind.ROUNDED_RECT -> {
                val r = c.cornerRadius.coerceIn(0f, 1f) * min(w, h) / 2f
                p.addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW)
            }
            ShapeKind.ELLIPSE -> p.addOval(RectF(0f, 0f, w, h), Path.Direction.CW)
            ShapeKind.POLYGON, ShapeKind.STAR -> {
                val pts = polygonPoints(c.sides.coerceIn(3, 64), w, h, c.kind == ShapeKind.STAR, c.innerRatio.coerceIn(0.05f, 0.95f))
                p.moveTo(pts[0], pts[1])
                for (i in 1 until pts.size / 2) p.lineTo(pts[2 * i], pts[2 * i + 1])
                p.close()
            }
            ShapeKind.HEART -> {
                p.moveTo(w * 0.5f, h * 0.28f)
                p.cubicTo(w * 0.5f, h * 0.05f, w * 0.05f, h * -0.02f, w * 0.02f, h * 0.3f)
                p.cubicTo(0f, h * 0.55f, w * 0.3f, h * 0.75f, w * 0.5f, h)
                p.cubicTo(w * 0.7f, h * 0.75f, w, h * 0.55f, w * 0.98f, h * 0.3f)
                p.cubicTo(w * 0.95f, h * -0.02f, w * 0.5f, h * 0.05f, w * 0.5f, h * 0.28f)
                p.close()
            }
            ShapeKind.PATH -> nodesPath(c.nodes, c.closed, p)
            ShapeKind.LINE, ShapeKind.ARROW -> {}
        }
        return p
    }

    /** Arrow head (a filled triangle at the end of the line), or null. */
    private fun arrowHead(c: ShapeConfig, sw: Float): Path? {
        if (c.kind != ShapeKind.ARROW) return null
        val e = lineEnds(c)
        val len = hypot(e[2] - e[0], e[3] - e[1])
        if (len < 1f) return null
        val a = atan2((e[3] - e[1]).toDouble(), (e[2] - e[0]).toDouble())
        val head = min(len * 0.45f, max(sw * 4f, len * 0.12f))
        val half = head * 0.55f
        val bx = e[2] - (cos(a) * head).toFloat(); val by = e[3] - (sin(a) * head).toFloat()
        val nx = (-sin(a)).toFloat() * half; val ny = cos(a).toFloat() * half
        return Path().apply { moveTo(e[2], e[3]); lineTo(bx + nx, by + ny); lineTo(bx - nx, by - ny); close() }
    }

    /** Draws the shape in box units on [canvas] (already mapped to the document). */
    fun draw(canvas: Canvas, c: ShapeConfig) {
        val sw = c.strokeWidth.coerceIn(0.5f, 2000f)
        if (c.kind == ShapeKind.LINE || c.kind == ShapeKind.ARROW) {
            val color = if (c.strokeEnabled) c.strokeColor else c.fillColor
            val e = lineEnds(c)
            val head = arrowHead(c, sw)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = sw; strokeCap = Paint.Cap.ROUND; this.color = color
            }
            if (head != null) {
                // The shaft stops inside the head so its round cap does not show at the tip.
                val len = hypot(e[2] - e[0], e[3] - e[1])
                val back = min(len, max(sw * 4f, len * 0.12f).coerceAtMost(len * 0.45f) * 0.6f)
                val k = (len - back) / len
                canvas.drawLine(e[0], e[1], e[0] + (e[2] - e[0]) * k, e[1] + (e[3] - e[1]) * k, paint)
                canvas.drawPath(head, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL })
            } else canvas.drawLine(e[0], e[1], e[2], e[3], paint)
            return
        }
        val path = outline(c)
        val open = c.kind == ShapeKind.PATH && (!c.closed || c.nodes.size < 3)
        if (c.fillEnabled && !open) {
            canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c.fillColor; style = Paint.Style.FILL })
        }
        if (c.strokeEnabled || open) {
            canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (c.strokeEnabled) c.strokeColor else c.fillColor
                style = Paint.Style.STROKE; strokeWidth = sw
                strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
            })
        }
    }

    /**
     * A Pen path (document coordinates) as a shape: its box is the path's bounds, the anchors
     * become box units. Returns the config and the box's top-left in the document.
     */
    fun fromPen(nodes: List<PathNode>, closed: Boolean, style: ShapeConfig): Pair<ShapeConfig, FloatArray> {
        val b = RectF()
        nodesPath(nodes, closed).computeBounds(b, false)
        val w = b.width().coerceAtLeast(1f); val h = b.height().coerceAtLeast(1f)
        val local = nodes.map {
            PathNode(it.x - b.left, it.y - b.top, it.inX - b.left, it.inY - b.top, it.outX - b.left, it.outY - b.top)
        }
        return style.copy(kind = ShapeKind.PATH, width = w, height = h, nodes = local, closed = closed) to floatArrayOf(b.left, b.top)
    }
}
