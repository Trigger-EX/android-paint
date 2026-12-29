package com.triggerex.paint.engine

import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class ShapeKind(val label: String) {
    LINE("Line"),
    CURVE("Curve"),
    OVAL("Oval"),
    RECTANGLE("Rectangle"),
    ROUNDED_RECTANGLE("Rounded rectangle"),
    POLYGON("Polygon"),
    TRIANGLE("Triangle"),
    RIGHT_TRIANGLE("Right triangle"),
    DIAMOND("Diamond"),
    PENTAGON("Pentagon"),
    HEXAGON("Hexagon"),
    ARROW_RIGHT("Right arrow"),
    ARROW_LEFT("Left arrow"),
    ARROW_UP("Up arrow"),
    ARROW_DOWN("Down arrow"),
    STAR_4("Four-point star"),
    STAR_5("Five-point star"),
    STAR_6("Six-point star"),
    CALLOUT_ROUNDED("Rounded callout"),
    CALLOUT_OVAL("Oval callout"),
    CALLOUT_CLOUD("Cloud callout"),
    HEART("Heart"),
    LIGHTNING("Lightning");

    /** Line, curve and polygon are edited through their points rather than a bounding box. */
    val usesPoints get() = this == LINE || this == CURVE || this == POLYGON
}

enum class PaintStyle(val label: String) {
    NONE("None"),
    SOLID("Solid colour"),
    CRAYON("Crayon"),
    MARKER("Marker"),
    OIL("Oil"),
    NATURAL_PENCIL("Natural pencil"),
    WATERCOLOR("Watercolour");

    fun paint(color: Int, strokeWidth: Float?): Paint? {
        if (this == NONE) return null
        val opaque = color or 0xFF000000.toInt()
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = opaque
            style = if (strokeWidth == null) Paint.Style.FILL else Paint.Style.STROKE
            this.strokeWidth = strokeWidth ?: 0f
            strokeJoin = Paint.Join.MITER
            strokeCap = Paint.Cap.ROUND
            when (this@PaintStyle) {
                CRAYON -> shader = Textures.crayon(opaque)
                MARKER -> alpha = 130
                OIL -> shader = Textures.oil(opaque)
                NATURAL_PENCIL -> shader = Textures.pencil(opaque)
                WATERCOLOR -> {
                    shader = Textures.watercolor(opaque)
                    maskFilter = BlurMaskFilter(max(0.5f, (strokeWidth ?: 12f) / 8), BlurMaskFilter.Blur.NORMAL)
                }
                else -> {}
            }
        }
    }
}

object Shapes {
    /** Builds the outline of a box shape inside [r]. */
    fun path(kind: ShapeKind, r: RectF): Path {
        val p = Path()
        val w = r.width()
        val h = r.height()
        fun x(f: Float) = r.left + w * f
        fun y(f: Float) = r.top + h * f
        fun poly(vararg v: Float) {
            p.moveTo(x(v[0]), y(v[1]))
            for (i in 2 until v.size step 2) p.lineTo(x(v[i]), y(v[i + 1]))
            p.close()
        }
        fun radial(points: Int, inner: Float?) {
            val n = if (inner == null) points else points * 2
            val raw = FloatArray(n * 2)
            for (i in 0 until n) {
                val a = -PI / 2 + 2 * PI * i / n
                val rad = if (inner != null && i % 2 == 1) inner else 1f
                raw[i * 2] = (cos(a) * rad).toFloat()
                raw[i * 2 + 1] = (sin(a) * rad).toFloat()
            }
            // Stretch to fill the box exactly, the way Paint does.
            val xs = raw.filterIndexed { i, _ -> i % 2 == 0 }
            val ys = raw.filterIndexed { i, _ -> i % 2 == 1 }
            for (i in raw.indices) {
                val s = if (i % 2 == 0) xs else ys
                raw[i] = (raw[i] - s.min()) / (s.max() - s.min())
            }
            poly(*raw)
        }
        when (kind) {
            ShapeKind.LINE, ShapeKind.CURVE, ShapeKind.POLYGON -> error("$kind is point based")
            ShapeKind.OVAL -> p.addOval(r, Path.Direction.CW)
            ShapeKind.RECTANGLE -> p.addRect(r, Path.Direction.CW)
            ShapeKind.ROUNDED_RECTANGLE -> min(w, h).let { p.addRoundRect(r, it * .18f, it * .18f, Path.Direction.CW) }
            ShapeKind.TRIANGLE -> poly(.5f, 0f, 1f, 1f, 0f, 1f)
            ShapeKind.RIGHT_TRIANGLE -> poly(0f, 0f, 1f, 1f, 0f, 1f)
            ShapeKind.DIAMOND -> poly(.5f, 0f, 1f, .5f, .5f, 1f, 0f, .5f)
            ShapeKind.PENTAGON -> radial(5, null)
            ShapeKind.HEXAGON -> radial(6, null)
            ShapeKind.ARROW_RIGHT -> poly(0f, .25f, .5f, .25f, .5f, 0f, 1f, .5f, .5f, 1f, .5f, .75f, 0f, .75f)
            ShapeKind.ARROW_LEFT -> poly(1f, .25f, .5f, .25f, .5f, 0f, 0f, .5f, .5f, 1f, .5f, .75f, 1f, .75f)
            ShapeKind.ARROW_UP -> poly(.25f, 1f, .25f, .5f, 0f, .5f, .5f, 0f, 1f, .5f, .75f, .5f, .75f, 1f)
            ShapeKind.ARROW_DOWN -> poly(.25f, 0f, .25f, .5f, 0f, .5f, .5f, 1f, 1f, .5f, .75f, .5f, .75f, 0f)
            ShapeKind.STAR_4 -> radial(4, .35f)
            ShapeKind.STAR_5 -> radial(5, .382f)
            ShapeKind.STAR_6 -> radial(6, .577f)
            ShapeKind.CALLOUT_ROUNDED -> {
                val body = RectF(r.left, r.top, r.right, y(.75f))
                val c = min(body.width(), body.height()) * .2f
                p.addRoundRect(body, c, c, Path.Direction.CW)
                val tail = Path().apply { moveTo(x(.25f), y(.7f)); lineTo(x(.25f), y(1f)); lineTo(x(.45f), y(.7f)); close() }
                p.op(tail, Path.Op.UNION)
            }
            ShapeKind.CALLOUT_OVAL -> {
                p.addOval(RectF(r.left, r.top, r.right, y(.8f)), Path.Direction.CW)
                val tail = Path().apply { moveTo(x(.22f), y(.6f)); lineTo(x(.2f), y(1f)); lineTo(x(.48f), y(.7f)); close() }
                p.op(tail, Path.Op.UNION)
            }
            ShapeKind.CALLOUT_CLOUD -> {
                val puffs = arrayOf(
                    floatArrayOf(.25f, .28f, .2f, .2f), floatArrayOf(.5f, .2f, .22f, .2f), floatArrayOf(.76f, .26f, .2f, .19f),
                    floatArrayOf(.84f, .46f, .16f, .18f), floatArrayOf(.66f, .6f, .22f, .18f), floatArrayOf(.38f, .62f, .22f, .18f),
                    floatArrayOf(.16f, .48f, .16f, .18f), floatArrayOf(.5f, .4f, .3f, .24f),
                )
                for (o in puffs) p.op(Path().apply {
                    addOval(RectF(x(o[0] - o[2]), y(o[1] - o[3]), x(o[0] + o[2]), y(o[1] + o[3])), Path.Direction.CW)
                }, Path.Op.UNION)
                p.addOval(RectF(x(.18f), y(.81f), x(.3f), y(.9f)), Path.Direction.CW)
                p.addOval(RectF(x(.1f), y(.93f), x(.17f), y(1f)), Path.Direction.CW)
            }
            ShapeKind.HEART -> {
                p.moveTo(x(.5f), y(.25f))
                p.cubicTo(x(.45f), y(.05f), x(.3f), y(0f), x(.22f), y(0f))
                p.cubicTo(x(.08f), y(0f), x(0f), y(.13f), x(0f), y(.3f))
                p.cubicTo(x(0f), y(.6f), x(.35f), y(.8f), x(.5f), y(1f))
                p.cubicTo(x(.65f), y(.8f), x(1f), y(.6f), x(1f), y(.3f))
                p.cubicTo(x(1f), y(.13f), x(.92f), y(0f), x(.78f), y(0f))
                p.cubicTo(x(.7f), y(0f), x(.55f), y(.05f), x(.5f), y(.25f))
                p.close()
            }
            ShapeKind.LIGHTNING -> poly(
                .39f, 0f, .6f, .28f, .52f, .32f, .77f, .55f, .68f, .59f, 1f, 1f,
                .46f, .69f, .56f, .64f, .23f, .45f, .36f, .39f, 0f, .18f,
            )
        }
        return p
    }
}
