package com.triggerex.paint.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.tan

/** Result of a flood fill: the filled area as a mask row range, ready to be painted. */
class FillRegion(val bounds: Rect, private val mask: java.util.BitSet, private val width: Int) {
    fun paint(bitmap: Bitmap, color: Int) {
        val row = IntArray(bounds.width())
        for (y in bounds.top until bounds.bottom) {
            bitmap.getPixels(row, 0, row.size, bounds.left, y, row.size, 1)
            var i = mask.nextSetBit(y * width + bounds.left)
            val end = y * width + bounds.right
            while (i in 0 until end) {
                row[i - y * width - bounds.left] = color
                i = mask.nextSetBit(i + 1)
            }
            bitmap.setPixels(row, 0, row.size, bounds.left, y, row.size, 1)
        }
    }
}

object PixelOps {
    /** Scanline flood fill. [tolerance] is the largest per-channel difference (0-255) from the start pixel. */
    fun flood(bitmap: Bitmap, x: Int, y: Int, tolerance: Int): FillRegion? {
        val w = bitmap.width
        val h = bitmap.height
        if (x !in 0 until w || y !in 0 until h) return null
        val rows = arrayOfNulls<IntArray>(h)
        fun row(r: Int) = rows[r] ?: IntArray(w).also { bitmap.getPixels(it, 0, w, 0, r, w, 1); rows[r] = it }
        val target = row(y)[x]
        val done = java.util.BitSet(w * h)
        fun match(c: Int) = c == target || tolerance > 0 &&
            abs((c ushr 24) - (target ushr 24)) <= tolerance &&
            abs((c shr 16 and 255) - (target shr 16 and 255)) <= tolerance &&
            abs((c shr 8 and 255) - (target shr 8 and 255)) <= tolerance &&
            abs((c and 255) - (target and 255)) <= tolerance

        var stack = IntArray(1024)
        var top = 0
        stack[top++] = y * w + x
        val b = Rect(x, y, x + 1, y + 1)
        while (top > 0) {
            val p = stack[--top]
            if (done[p]) continue
            val py = p / w
            val px = p % w
            val line = row(py)
            var l = px
            while (l > 0 && !done[py * w + l - 1] && match(line[l - 1])) l--
            var r = px
            while (r < w - 1 && !done[py * w + r + 1] && match(line[r + 1])) r++
            done.set(py * w + l, py * w + r + 1)
            b.union(Rect(l, py, r + 1, py + 1))
            for (ny in intArrayOf(py - 1, py + 1)) {
                if (ny !in 0 until h) continue
                val nl = row(ny)
                var inRun = false
                for (i in l..r) {
                    val ok = !done[ny * w + i] && match(nl[i])
                    if (ok && !inRun) {
                        if (top == stack.size) stack = stack.copyOf(top * 2)
                        stack[top++] = ny * w + i
                    }
                    inRun = ok
                }
            }
        }
        return FillRegion(b, done, w)
    }

    /** Applies [m] and returns a tightly sized new bitmap; uncovered corners get [background]. */
    fun transform(src: Bitmap, m: Matrix, background: Int, smooth: Boolean = true): Bitmap {
        val r = RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
        val mm = Matrix(m)
        mm.mapRect(r)
        mm.postTranslate(-r.left, -r.top)
        val out = newBitmap(max(1, r.width().roundToInt()), max(1, r.height().roundToInt()), background)
        Canvas(out).drawBitmap(src, mm, Paint().apply { isFilterBitmap = smooth; isAntiAlias = smooth })
        return out
    }

    fun rotation(degrees: Int) = Matrix().apply { setRotate(degrees.toFloat()) }
    fun flip(horizontal: Boolean) = Matrix().apply { if (horizontal) setScale(-1f, 1f) else setScale(1f, -1f) }

    fun skew(hDeg: Float, vDeg: Float) = Matrix().apply {
        setSkew(tan(Math.toRadians(hDeg.toDouble())).toFloat(), tan(Math.toRadians(vDeg.toDouble())).toFloat())
    }

    /** Scales in halving steps when shrinking a lot, which avoids jagged edges on photos. */
    fun scale(src: Bitmap, w: Int, h: Int): Bitmap {
        var cur = src
        while (cur.width / 2 >= w && cur.height / 2 >= h && cur.width > 1 && cur.height > 1)
            cur = scaleOnce(cur, cur.width / 2, cur.height / 2)
        return if (cur.width == w && cur.height == h && cur !== src) cur else scaleOnce(cur, w, h)
    }

    private fun scaleOnce(src: Bitmap, w: Int, h: Int): Bitmap = newBitmap(w, h).also {
        Canvas(it).drawBitmap(src, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    /** Copies [area] out of [src]; parts outside [src] get [background]. Used to crop and to resize the canvas. */
    fun window(src: Bitmap, area: Rect, background: Int): Bitmap =
        newBitmap(area.width(), area.height(), background).also {
            val c = Canvas(it)
            c.clipRect(-area.left, -area.top, src.width - area.left, src.height - area.top)
            c.drawBitmap(src, -area.left.toFloat(), -area.top.toFloat(), srcPaint)
        }

    fun filter(src: Bitmap, matrix: ColorMatrix): Bitmap = newBitmap(src.width, src.height).also {
        Canvas(it).drawBitmap(src, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) })
    }

    /** Pure black and white, as in Paint's Image properties. */
    fun blackAndWhite(src: Bitmap): Bitmap = mapPixels(src) {
        val luma = (Color.red(it) * 299 + Color.green(it) * 587 + Color.blue(it) * 114) / 1000
        (it and 0xFF000000.toInt()) or if (luma >= 128) 0xFFFFFF else 0
    }

    /** Transparent selection: pixels equal to [key] become see-through. */
    fun keyOut(src: Bitmap, key: Int): Bitmap = mapPixels(src) { if (it == key) 0 else it }

    private inline fun mapPixels(src: Bitmap, f: (Int) -> Int): Bitmap {
        val out = newBitmap(src.width, src.height)
        val row = IntArray(src.width)
        for (y in 0 until src.height) {
            src.getPixels(row, 0, row.size, 0, y, row.size, 1)
            for (i in row.indices) row[i] = f(row[i])
            out.setPixels(row, 0, row.size, 0, y, row.size, 1)
        }
        return out
    }
}

/** Photo adjustments; every slider runs from -100 to 100 with 0 meaning "unchanged". */
data class Adjustments(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val warmth: Float = 0f,
    val effect: Effect = Effect.NONE,
) {
    enum class Effect(val label: String) { NONE("None"), GRAYSCALE("Greyscale"), SEPIA("Sepia"), INVERT("Negative") }

    val isIdentity get() = this == Adjustments()

    fun matrix(): ColorMatrix {
        val m = ColorMatrix()
        m.setSaturation(if (saturation >= 0) 1 + saturation / 50 else 1 + saturation / 100)
        val c = if (contrast >= 0) 1 + contrast / 50 else 1 + contrast / 100 * 0.9f
        val t = 127.5f * (1 - c) + brightness * 1.28f
        val k = warmth * 0.4f
        m.postConcat(ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, t + k,
            0f, c, 0f, 0f, t,
            0f, 0f, c, 0f, t - k,
            0f, 0f, 0f, 1f, 0f,
        )))
        when (effect) {
            Effect.NONE -> {}
            Effect.GRAYSCALE -> m.postConcat(ColorMatrix().apply { setSaturation(0f) })
            Effect.SEPIA -> m.postConcat(ColorMatrix(floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )))
            Effect.INVERT -> m.postConcat(INVERT)
        }
        return m
    }

    companion object {
        val INVERT = ColorMatrix(floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ))
    }
}
