package com.triggerex.paint.engine

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

enum class BrushType(val label: String) {
    BRUSH("Brush"),
    CALLIGRAPHY_1("Calligraphy brush"),
    CALLIGRAPHY_2("Calligraphy pen"),
    AIRBRUSH("Airbrush"),
    OIL("Oil brush"),
    CRAYON("Crayon"),
    MARKER("Marker"),
    NATURAL_PENCIL("Natural pencil"),
    WATERCOLOR("Watercolour brush"),
    PENCIL("Pencil"),
    ERASER("Eraser");

    companion object {
        /** The entries offered in the brushes menu; pencil and eraser are tools of their own. */
        val menu = entries.filter { it != PENCIL && it != ERASER }
    }
}

fun RectF.toOuterRect() = Rect(floor(left).toInt(), floor(top).toInt(), ceil(right).toInt(), ceil(bottom).toInt())

/** Seamless "paper" textures. They are anchored to the canvas so repeated strokes share the grain. */
object Textures {
    private const val N = 128

    private fun texture(alphaAt: (Random) -> Int, smooth: Int): Bitmap {
        val rnd = Random(7)
        var a = FloatArray(N * N) { alphaAt(rnd).toFloat() }
        repeat(smooth) {
            val b = FloatArray(N * N)
            for (y in 0 until N) for (x in 0 until N) {
                var s = 0f
                for (dy in -1..1) for (dx in -1..1) s += a[((y + dy + N) % N) * N + (x + dx + N) % N]
                b[y * N + x] = s / 9
            }
            a = b
        }
        val lo = a.min()
        val hi = max(a.max(), lo + 1)
        val px = IntArray(N * N) { Color.argb((((a[it] - lo) / (hi - lo)) * 255).toInt(), 0, 0, 0) }
        return Bitmap.createBitmap(px, N, N, Bitmap.Config.ARGB_8888)
    }

    private val speckle = texture({ if (it.nextFloat() < 0.6f) 255 else 0 }, 0)
    private val fine = texture({ if (it.nextFloat() < 0.5f) 255 else 60 }, 0)
    private val blotchy = texture({ it.nextInt(256) }, 6)

    private fun tinted(alpha: Bitmap, color: Int, floorAlpha: Int): Shader {
        val px = IntArray(N * N)
        alpha.getPixels(px, 0, N, 0, 0, N, N)
        for (i in px.indices) px[i] = (max(Color.alpha(px[i]), floorAlpha) shl 24) or (color and 0xFFFFFF)
        return BitmapShader(
            Bitmap.createBitmap(px, N, N, Bitmap.Config.ARGB_8888), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT
        )
    }

    fun crayon(color: Int) = tinted(speckle, color, 0)
    fun pencil(color: Int) = tinted(fine, color, 0)
    fun oil(color: Int) = tinted(blotchy, color, 190)
    fun watercolor(color: Int) = tinted(blotchy, color, 110)
}

/**
 * One continuous stroke. Feed it points in document coordinates. Each call returns the changed area.
 *
 * Opaque brushes draw straight on the layer. Translucent ones draw on [overlay] first, which is
 * composited once at the end, so a stroke crossing itself does not get darker.
 */
class Stroke(
    private val edit: Document.Edit,
    private val type: BrushType,
    color: Int,
    private val size: Float,
    opacity: Int = 255,
    /** Eraser only: make pixels transparent rather than painting [color]. */
    private val clear: Boolean = false,
    seed: Int = 1,
) {
    private val color = color or 0xFF000000.toInt()
    val overlayAlpha: Int = when (type) {
        BrushType.MARKER -> opacity * 130 / 255
        BrushType.WATERCOLOR -> opacity * 160 / 255
        BrushType.ERASER -> 255
        else -> opacity
    }
    val overlay: Bitmap? = if (overlayAlpha < 255) newBitmap(edit.bitmap.width, edit.bitmap.height) else null
    private val overlayCanvas = overlay?.let(::Canvas)
    private val total = RectF()
    private val rnd = Random(seed)
    private var lastX = 0f
    private var lastY = 0f
    private var midX = 0f
    private var midY = 0f

    /** True for brushes that keep painting while the finger rests, see [tick]. */
    val continuous get() = type == BrushType.AIRBRUSH

    private val paint = Paint().apply {
        this.color = this@Stroke.color
        style = Paint.Style.STROKE
        strokeWidth = size
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        isAntiAlias = type != BrushType.PENCIL && type != BrushType.ERASER
        when (type) {
            BrushType.CRAYON -> shader = Textures.crayon(this@Stroke.color)
            BrushType.NATURAL_PENCIL -> shader = Textures.pencil(this@Stroke.color)
            BrushType.WATERCOLOR -> {
                shader = Textures.watercolor(this@Stroke.color)
                maskFilter = BlurMaskFilter(max(0.5f, size / 8), BlurMaskFilter.Blur.NORMAL)
            }
            BrushType.MARKER -> strokeCap = Paint.Cap.SQUARE
            BrushType.ERASER -> {
                strokeCap = Paint.Cap.SQUARE
                if (clear) xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            }
            else -> {}
        }
    }

    private class Bristle(val dx: Float, val dy: Float, val paint: Paint)

    private val bristles: List<Bristle> = if (type != BrushType.OIL) emptyList() else {
        val hsv = FloatArray(3).also { Color.colorToHSV(this.color, it) }
        List((size * 1.5f).toInt().coerceIn(8, 48)) {
            val a = rnd.nextFloat() * 2 * PI.toFloat()
            val r = sqrt(rnd.nextFloat()) * size / 2
            val shade = floatArrayOf(hsv[0], hsv[1], (hsv[2] + rnd.nextFloat() * 0.24f - 0.12f).coerceIn(0f, 1f))
            Bristle(cos(a) * r, sin(a) * r, Paint(paint).apply {
                this.color = Color.HSVToColor(shade)
                strokeWidth = max(1f, size / 7)
            })
        }
    }

    /** Backs up and returns the canvas for [area]. */
    private fun surface(area: RectF): Canvas {
        total.union(area)
        overlayCanvas?.let { return it }
        edit.touch(area.toOuterRect())
        return edit.canvas
    }

    private fun boundsOf(vararg pts: Float): RectF {
        val r = RectF(pts[0], pts[1], pts[0], pts[1])
        for (i in 2 until pts.size step 2) r.union(pts[i], pts[i + 1])
        // Square caps reach size * sqrt(2) / 2 and watercolour blur bleeds out a little further.
        r.inset(-size - 2, -size - 2)
        return r
    }

    fun down(x: Float, y: Float): RectF {
        lastX = x; lastY = y; midX = x; midY = y
        return when (type) {
            BrushType.AIRBRUSH -> spray()
            BrushType.CALLIGRAPHY_1, BrushType.CALLIGRAPHY_2 -> line(x, y, x + 0.1f, y)
            else -> line(x, y, x, y)
        }
    }

    fun move(x: Float, y: Float): RectF? {
        if (hypot(x - lastX, y - lastY) < 0.5f) return null
        val area: RectF
        when (type) {
            BrushType.AIRBRUSH -> {
                val steps = ceil(hypot(x - lastX, y - lastY) / max(1f, size / 3)).toInt().coerceIn(1, 60)
                val (x0, y0) = lastX to lastY
                area = RectF(x0, y0, x0, y0)
                for (i in 1..steps) {
                    lastX = x0 + (x - x0) * i / steps
                    lastY = y0 + (y - y0) * i / steps
                    area.union(spray())
                }
            }
            BrushType.PENCIL, BrushType.ERASER -> {
                area = line(lastX, lastY, x, y)
            }
            else -> {
                // Quadratic segments between midpoints turn the sampled points into a smooth curve.
                val mx = (lastX + x) / 2
                val my = (lastY + y) / 2
                area = curve(midX, midY, lastX, lastY, mx, my)
                midX = mx; midY = my
            }
        }
        lastX = x; lastY = y
        return area
    }

    fun up(): RectF? = when (type) {
        BrushType.AIRBRUSH, BrushType.PENCIL, BrushType.ERASER -> null
        else -> if (midX == lastX && midY == lastY) null else line(midX, midY, lastX, lastY)
    }

    fun tick(): RectF = spray()

    private fun line(x0: Float, y0: Float, x1: Float, y1: Float): RectF =
        if (type == BrushType.PENCIL || type == BrushType.ERASER) {
            val area = boundsOf(x0, y0, x1, y1)
            val c = surface(area)
            // Aim at pixel centres so a 1px pencil hits exactly the pixels under the finger.
            val (ax, ay) = floor(x0) + 0.5f to floor(y0) + 0.5f
            val (bx, by) = floor(x1) + 0.5f to floor(y1) + 0.5f
            if (ax == bx && ay == by) c.drawPoint(ax, ay, paint) else c.drawLine(ax, ay, bx, by, paint)
            area
        } else curve(x0, y0, (x0 + x1) / 2, (y0 + y1) / 2, x1, y1)

    private fun curve(x0: Float, y0: Float, cx: Float, cy: Float, x1: Float, y1: Float): RectF {
        val area = boundsOf(x0, y0, cx, cy, x1, y1)
        val c = surface(area)
        val dot = x0 == x1 && y0 == y1 && cx == x0 && cy == y0
        val path = Path().apply { moveTo(x0, y0); quadTo(cx, cy, x1, y1) }
        when (type) {
            BrushType.CALLIGRAPHY_1 -> nib(c, path, -PI.toFloat() / 4)
            BrushType.CALLIGRAPHY_2 -> nib(c, path, PI.toFloat() / 4)
            BrushType.OIL -> for (b in bristles) {
                c.save()
                c.translate(b.dx, b.dy)
                if (dot) c.drawPoint(x0, y0, b.paint) else c.drawPath(path, b.paint)
                c.restore()
            }
            else -> if (dot) c.drawPoint(x0, y0, paint) else c.drawPath(path, paint)
        }
        return area
    }

    /** Sweeps a flat nib held at [angle] along [path]. */
    private fun nib(c: Canvas, path: Path, angle: Float) {
        val nx = cos(angle) * size / 2
        val ny = sin(angle) * size / 2
        val fill = Paint(paint).apply {
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = max(1f, size * 0.12f)
        }
        val pm = PathMeasure(path, false)
        val steps = ceil(pm.length / max(1f, size / 6)).toInt().coerceIn(1, 400)
        val a = FloatArray(2)
        val b = FloatArray(2)
        if (!pm.getPosTan(0f, a, null)) return
        val quad = Path()
        for (i in 1..steps) {
            pm.getPosTan(pm.length * i / steps, b, null)
            quad.rewind()
            quad.moveTo(a[0] - nx, a[1] - ny)
            quad.lineTo(a[0] + nx, a[1] + ny)
            quad.lineTo(b[0] + nx, b[1] + ny)
            quad.lineTo(b[0] - nx, b[1] - ny)
            quad.close()
            c.drawPath(quad, fill)
            a[0] = b[0]; a[1] = b[1]
        }
    }

    private fun spray(): RectF {
        val area = boundsOf(lastX, lastY)
        val c = surface(area)
        val dot = max(1f, size / 50)
        paint.strokeWidth = dot
        val count = (size / 2).toInt().coerceIn(6, 60)
        val pts = FloatArray(count * 2)
        for (i in 0 until count) {
            val a = rnd.nextFloat() * 2 * PI.toFloat()
            val r = sqrt(rnd.nextFloat()) * size / 2
            pts[i * 2] = lastX + cos(a) * r
            pts[i * 2 + 1] = lastY + sin(a) * r
        }
        c.drawPoints(pts, paint)
        return area
    }

    fun commit() {
        overlay?.let {
            val area = total.toOuterRect()
            edit.touch(area)
            edit.canvas.drawBitmap(it, 0f, 0f, Paint().apply { alpha = overlayAlpha })
            it.recycle()
        }
        edit.commit()
    }

    fun rollback() {
        overlay?.recycle()
        edit.rollback()
    }

    val changedArea: RectF get() = RectF(total)
}
