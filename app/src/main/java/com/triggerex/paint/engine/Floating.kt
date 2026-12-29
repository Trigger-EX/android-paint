package com.triggerex.paint.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** Something hovering over the active layer that can still be moved and reshaped before it is applied. */
sealed class Floating {
    abstract fun draw(canvas: Canvas)
    /** Every pixel [draw] may change. */
    abstract fun bounds(): RectF
    abstract fun contains(x: Float, y: Float): Boolean
    /** Handle positions as x,y pairs. [pad] pushes box handles outwards so small objects stay grabbable. */
    abstract fun handles(pad: Float): List<PointF>
    abstract fun moveBy(dx: Float, dy: Float)
    abstract fun rotateBy(degrees: Float)
    abstract fun flip(horizontal: Boolean)
    /** Starts dragging handle [index], or the whole object when it is [MOVE]. */
    abstract fun drag(index: Int, x: Float, y: Float): Drag

    fun interface Drag { fun to(x: Float, y: Float, lockAspect: Boolean) }

    protected fun mover(x: Float, y: Float): Drag {
        var lx = x
        var ly = y
        return Drag { nx, ny, _ -> moveBy(nx - lx, ny - ly); lx = nx; ly = ny }
    }

    companion object { const val MOVE = -1 }
}

/** A rotatable rectangle. Used directly as the frame of a selection that has not been lifted yet. */
open class Box(var cx: Float, var cy: Float, var w: Float, var h: Float, var angle: Float = 0f) : Floating() {
    constructor(r: RectF) : this(r.centerX(), r.centerY(), max(1f, r.width()), max(1f, r.height()))

    var flipX = false
    var flipY = false

    protected open fun drawLocal(canvas: Canvas) {}
    protected open val overdraw get() = 0f

    override fun draw(canvas: Canvas) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(angle)
        canvas.scale(if (flipX) -1f else 1f, if (flipY) -1f else 1f)
        drawLocal(canvas)
        canvas.restore()
    }

    private fun toLocal(x: Float, y: Float): PointF {
        val a = Math.toRadians(-angle.toDouble())
        val dx = x - cx
        val dy = y - cy
        return PointF((dx * cos(a) - dy * sin(a)).toFloat(), (dx * sin(a) + dy * cos(a)).toFloat())
    }

    private fun toDoc(lx: Float, ly: Float): PointF {
        val a = Math.toRadians(angle.toDouble())
        return PointF(cx + (lx * cos(a) - ly * sin(a)).toFloat(), cy + (lx * sin(a) + ly * cos(a)).toFloat())
    }

    fun corners() = listOf(toDoc(-w / 2, -h / 2), toDoc(w / 2, -h / 2), toDoc(w / 2, h / 2), toDoc(-w / 2, h / 2))

    override fun bounds(): RectF {
        val r = RectF(-w / 2 - overdraw, -h / 2 - overdraw, w / 2 + overdraw, h / 2 + overdraw)
        Matrix().apply { setRotate(angle); postTranslate(cx, cy) }.mapRect(r)
        return r
    }

    override fun contains(x: Float, y: Float) = toLocal(x, y).let { it.x in -w / 2..w / 2 && it.y in -h / 2..h / 2 }

    override fun handles(pad: Float) =
        HX.indices.map { toDoc(HX[it] * (w / 2 + pad), HY[it] * (h / 2 + pad)) } + toDoc(0f, -h / 2 - pad * 3.5f)

    override fun moveBy(dx: Float, dy: Float) { cx += dx; cy += dy }
    override fun rotateBy(degrees: Float) { angle = (angle + degrees) % 360 }
    override fun flip(horizontal: Boolean) {
        if (horizontal) flipX = !flipX else flipY = !flipY
        angle = -angle
    }

    override fun drag(index: Int, x: Float, y: Float): Drag = when (index) {
        MOVE -> mover(x, y)
        ROTATE -> {
            val start = angle - Math.toDegrees(atan2(y - cy, x - cx).toDouble()).toFloat()
            Drag { nx, ny, _ ->
                val a = start + Math.toDegrees(atan2(ny - cy, nx - cx).toDouble()).toFloat()
                // Settle on right angles when close, so straight stays straight.
                val near = Math.round(a / 90) * 90f
                angle = if (kotlin.math.abs(a - near) < 3) near else a
            }
        }
        else -> resizer(index, x, y)
    }

    private fun resizer(index: Int, x: Float, y: Float): Drag {
        val hx = HX[index]
        val hy = HY[index]
        val frame = Box(cx, cy, w, h, angle)
        val grab = toLocal(x, y)
        val onStart = resizeStarted()
        return Drag { nx, ny, lock ->
            val p = frame.toLocal(nx, ny)
            var nw = max(1f, frame.w + hx * (p.x - grab.x))
            var nh = max(1f, frame.h + hy * (p.y - grab.y))
            if (hx != 0 && hy != 0 && (lock || alwaysLocksCorners)) {
                val s = max(nw / frame.w, nh / frame.h)
                nw = frame.w * s
                nh = frame.h * s
            }
            onStart(hx, hy, nw, nh)
            // The opposite edge stays where it was.
            val c = frame.toDoc(hx * (w - frame.w) / 2, if (hy == 0) (h - frame.h) / 2 else hy * (h - frame.h) / 2)
            cx = c.x
            cy = c.y
        }
    }

    protected open val alwaysLocksCorners get() = false

    /** Returns the function that applies a new size during a resize drag. */
    protected open fun resizeStarted(): (hx: Int, hy: Int, nw: Float, nh: Float) -> Unit =
        { _, _, nw, nh -> w = nw; h = nh }

    companion object {
        val HX = intArrayOf(-1, 0, 1, 1, 1, 0, -1, -1)
        val HY = intArrayOf(-1, -1, -1, 0, 1, 1, 1, 0)
        const val ROTATE = 8
    }
}

class FloatingBitmap(var bitmap: Bitmap, r: RectF) : Box(r) {
    /** Live preview of a colour adjustment. */
    var filter: ColorMatrixColorFilter? = null

    /** When set, drawn instead of [bitmap]: the same picture with the background colour keyed out. */
    var keyed: Bitmap? = null

    override fun drawLocal(canvas: Canvas) {
        val plain = w == bitmap.width.toFloat() && h == bitmap.height.toFloat() && angle % 90 == 0f
        // Unscaled moves land on whole pixels and stay lossless.
        val p = Paint().apply { isFilterBitmap = !plain; isAntiAlias = angle % 90 != 0f; colorFilter = filter }
        canvas.drawBitmap(keyed ?: bitmap, null, RectF(-w / 2, -h / 2, w / 2, h / 2), p)
    }

    override val overdraw get() = 1f

    /** Aligns an unrotated picture to the pixel grid. */
    fun snap() {
        if (angle != 0f) return
        w = max(1f, Math.round(w).toFloat())
        h = max(1f, Math.round(h).toFloat())
        cx = Math.round(cx - w / 2) + w / 2
        cy = Math.round(cy - h / 2) + h / 2
    }
}

data class ShapeStyle(val outline: PaintStyle, val fill: PaintStyle, val color1: Int, val color2: Int, val width: Float) {
    fun draw(canvas: Canvas, path: Path, fillable: Boolean = true) {
        if (fillable) fill.paint(color2, null)?.let { canvas.drawPath(path, it) }
        // A line without an outline would be invisible, so lines always get one.
        val o = if (!fillable && outline == PaintStyle.NONE) PaintStyle.SOLID else outline
        o.paint(color1, width)?.let { canvas.drawPath(path, it) }
    }
}

class FloatingShape(val kind: ShapeKind, r: RectF, var style: ShapeStyle) : Box(r) {
    override fun drawLocal(canvas: Canvas) = style.draw(canvas, Shapes.path(kind, RectF(-w / 2, -h / 2, w / 2, h / 2)))
    // Mitred corners of narrow shapes stick out by up to twice the stroke width (miter limit 4).
    override val overdraw get() = style.width * 2 + 8
}

data class TextStyle(
    val family: String = "sans-serif",
    val size: Float = 48f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    val opaque: Boolean = false,
    val color1: Int = 0xFF000000.toInt(),
    val color2: Int = 0xFFFFFFFF.toInt(),
)

class FloatingText(r: RectF, text: String, style: TextStyle) : Box(r) {
    var text = text
        set(v) { field = v; relayout() }
    var style = style
        set(v) { field = v; relayout() }
    private lateinit var layout: StaticLayout

    init { relayout() }

    /** Rebuilds the layout and grows or shrinks the box, keeping its top edge in place. */
    private fun relayout() {
        val s = style
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = s.size
            color = s.color1 or 0xFF000000.toInt()
            typeface = Typeface.create(s.family, (if (s.bold) Typeface.BOLD else 0) or (if (s.italic) Typeface.ITALIC else 0))
            isUnderlineText = s.underline
            isStrikeThruText = s.strike
        }
        layout = StaticLayout.Builder.obtain(text, 0, text.length, p, max(1, w.toInt())).setAlignment(s.align).build()
        val nh = max(1, layout.height).toFloat()
        val a = Math.toRadians(angle.toDouble())
        cx -= (sin(a) * (nh - h) / 2).toFloat()
        cy += (cos(a) * (nh - h) / 2).toFloat()
        h = nh
    }

    override fun drawLocal(canvas: Canvas) {
        val back = style.color2 or 0xFF000000.toInt()
        if (style.opaque) canvas.drawRect(-w / 2, -h / 2, w / 2, h / 2, Paint().apply { color = back })
        canvas.translate(-w / 2, -h / 2)
        layout.draw(canvas)
    }

    override val overdraw get() = style.size / 2
    override val alwaysLocksCorners get() = true

    /** Side handles change the wrapping width, corner handles scale the lettering. */
    override fun resizeStarted(): (Int, Int, Float, Float) -> Unit {
        val w0 = w
        val size0 = style.size
        return { hx, hy, nw, _ ->
            if (hx != 0) {
                val scale = if (hy != 0) nw / w0 else 1f
                w = max(size0 * scale, nw)
                style = style.copy(size = max(4f, size0 * scale))
            }
        }
    }
}

/** A line, curve (cubic with two control points) or polygon. */
class FloatingPoints(val kind: ShapeKind, val points: MutableList<PointF>, var style: ShapeStyle) : Floating() {
    private fun path() = Path().apply {
        moveTo(points[0].x, points[0].y)
        if (kind == ShapeKind.CURVE) {
            cubicTo(points[1].x, points[1].y, points[2].x, points[2].y, points[3].x, points[3].y)
        } else {
            for (p in points.drop(1)) lineTo(p.x, p.y)
            if (kind == ShapeKind.POLYGON && points.size > 2) close()
        }
    }

    override fun draw(canvas: Canvas) = style.draw(canvas, path(), kind == ShapeKind.POLYGON && points.size > 2)

    override fun bounds() = RectF(points[0].x, points[0].y, points[0].x, points[0].y).apply {
        for (p in points) union(p.x, p.y)
        val o = style.width * 2 + 8
        inset(-o, -o)
    }

    /** Moves the end point while the first line is being drawn. */
    fun setEnd(x: Float, y: Float) {
        points.last().set(x, y)
        if (kind == ShapeKind.CURVE) for (i in 1..2) points[i].set(
            points[0].x + (x - points[0].x) * i / 3, points[0].y + (y - points[0].y) * i / 3
        )
    }

    override fun contains(x: Float, y: Float): Boolean {
        val b = RectF()
        path().computeBounds(b, true)
        return b.contains(x, y)
    }

    /** Whether the point is within [slop] of the straight line between the ends. */
    fun nearLine(x: Float, y: Float, slop: Float): Boolean {
        val a = points.first()
        val b = points.last()
        val len2 = (b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y)
        val t = if (len2 == 0f) 0f else (((x - a.x) * (b.x - a.x) + (y - a.y) * (b.y - a.y)) / len2).coerceIn(0f, 1f)
        return hypot(x - a.x - t * (b.x - a.x), y - a.y - t * (b.y - a.y)) <= slop
    }

    override fun handles(pad: Float) = points.map { PointF(it.x, it.y) }
    override fun moveBy(dx: Float, dy: Float) = points.forEach { it.offset(dx, dy) }

    private fun mapAll(build: Matrix.(Float, Float) -> Unit) {
        val b = bounds()
        val m = Matrix().apply { build(b.centerX(), b.centerY()) }
        for (p in points) floatArrayOf(p.x, p.y).let { m.mapPoints(it); p.set(it[0], it[1]) }
    }

    override fun rotateBy(degrees: Float) = mapAll { x, y -> setRotate(degrees, x, y) }
    override fun flip(horizontal: Boolean) =
        mapAll { x, y -> if (horizontal) setScale(-1f, 1f, x, y) else setScale(1f, -1f, x, y) }

    override fun drag(index: Int, x: Float, y: Float): Drag =
        if (index == MOVE) mover(x, y) else Drag { nx, ny, _ -> points[index].set(nx, ny) }
}
