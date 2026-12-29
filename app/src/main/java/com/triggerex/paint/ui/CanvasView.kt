package com.triggerex.paint.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.triggerex.paint.Editor
import com.triggerex.paint.Tool
import com.triggerex.paint.Viewport
import com.triggerex.paint.engine.Box
import com.triggerex.paint.engine.FloatingPoints
import com.triggerex.paint.engine.toOuterRect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Shows the drawing and turns touches into editor calls.
 *
 * The layers are composited in software into a screen-sized [buffer], and only where they changed.
 * Handing the full-size photo to the GPU instead would upload all its pixels again on every brush move.
 */
@SuppressLint("ViewConstructor")
class CanvasView(context: Context, private val editor: Editor) : View(context), Viewport {
    private val dp = resources.displayMetrics.density
    private var buffer: Bitmap? = null
    private val dirty = Rect()

    private var zoom = 1f
    private var originX = 0f
    private var originY = 0f
    /** Keep the whole picture in view until the user zooms or pans. */
    private var autoFit = true

    var workspaceColor = Color.LTGRAY
        set(v) { if (field != v) { field = v; redraw(null) } }
    var accentColor = Color.BLUE

    private val checker = Paint().apply {
        val s = (8 * dp).toInt()
        val b = Bitmap.createBitmap(s * 2, s * 2, Bitmap.Config.ARGB_8888)
        for (y in 0 until s * 2) for (x in 0 until s * 2)
            b.setPixel(x, y, if ((x < s) == (y < s)) Color.WHITE else 0xFFDDDDDD.toInt())
        shader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    init { contentDescription = "Drawing canvas" }

    private val ruler get() = if (editor.showRulers) 20 * dp else 0f

    // region Viewport

    override fun redraw(area: RectF?) {
        if (area == null) dirty.set(0, 0, width, height)
        else if (!area.isEmpty) {
            val r = RectF(toViewX(area.left), toViewY(area.top), toViewX(area.right), toViewY(area.bottom)).toOuterRect()
            r.inset(-2, -2)
            if (r.intersect(0, 0, width, height)) dirty.union(r)
        }
        invalidate()
    }

    override fun fit() {
        autoFit = true
        val s = editor.doc.state
        if (width == 0 || height == 0) return
        val margin = 14 * dp
        val w = max(1f, width - ruler - margin * 2)
        val h = max(1f, height - ruler - margin * 2)
        zoom = min(w / s.width, h / s.height).coerceIn(MIN_ZOOM, 16f)
        center(s.width / 2f, s.height / 2f)
    }

    private fun center(docX: Float, docY: Float) {
        originX = (width + ruler) / 2f - docX * zoom
        originY = (height + ruler) / 2f - docY * zoom
        viewMoved()
    }

    private fun viewMoved() {
        // Always leave part of the picture on screen so it cannot get lost.
        val keep = 48 * dp
        val s = editor.doc.state
        originX = originX.coerceIn(min(0f, keep - s.width * zoom), max(0f, width - keep))
        originY = originY.coerceIn(min(0f, keep - s.height * zoom), max(0f, height - keep))
        editor.zoom = zoom
        redraw(null)
    }

    override fun zoomBy(factor: Float, docX: Float?, docY: Float?) {
        autoFit = false
        val x = docX?.let(::toViewX) ?: (width / 2f)
        val y = docY?.let(::toViewY) ?: (height / 2f)
        zoomAt(factor, x, y)
    }

    private fun zoomAt(factor: Float, viewX: Float, viewY: Float) {
        val new = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        originX = viewX - (viewX - originX) * new / zoom
        originY = viewY - (viewY - originY) * new / zoom
        zoom = new
        viewMoved()
    }

    override fun actualSize() {
        val v = visibleArea()
        autoFit = false
        zoom = 1f
        center(v.centerX(), v.centerY())
    }

    override fun visibleArea() = RectF(toDocX(ruler), toDocY(ruler), toDocX(width.toFloat()), toDocY(height.toFloat()))

    private fun toViewX(x: Float) = x * zoom + originX
    private fun toViewY(y: Float) = y * zoom + originY
    private fun toDocX(x: Float) = (x - originX) / zoom
    private fun toDocY(y: Float) = (y - originY) / zoom

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        editor.viewport = this
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (editor.viewport === this) editor.viewport = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val cx = (oldw / 2f - originX) / zoom
        val cy = (oldh / 2f - originY) / zoom
        buffer = if (w > 0 && h > 0) Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) else null
        if (autoFit || oldw == 0) fit() else center(cx, cy)
        // Without this, strokes starting at the screen edge would trigger the system's back gesture.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
    }
    // endregion

    // region Drawing

    override fun onDraw(canvas: Canvas) {
        val buf = buffer ?: return
        if (!dirty.isEmpty) {
            compose(Canvas(buf), dirty)
            dirty.setEmpty()
        }
        canvas.drawBitmap(buf, 0f, 0f, null)
        if (editor.showGrid) drawGrid(canvas)
        drawSelection(canvas)
        if (editor.showRulers) drawRulers(canvas)
    }

    private fun compose(c: Canvas, area: Rect) {
        val s = editor.doc.state
        c.clipRect(area)
        c.drawColor(workspaceColor)
        c.clipRect(toViewX(0f), toViewY(0f), toViewX(s.width.toFloat()), toViewY(s.height.toFloat()))
        c.drawPaint(checker)
        c.translate(originX, originY)
        c.scale(zoom, zoom)
        val p = Paint().apply { isFilterBitmap = zoom < 1.5f }
        s.layers.forEachIndexed { i, layer ->
            if (!layer.visible) return@forEachIndexed
            p.alpha = layer.opacity
            val overlay = editor.stroke?.overlay
            val hovering = editor.floating
            if (i != s.active || overlay == null && hovering == null) {
                p.colorFilter = if (i == s.active) editor.layerPreview else null
                c.drawBitmap(layer.bitmap, 0f, 0f, p)
            } else {
                // The unfinished stroke or object belongs to this layer and shares its opacity.
                val group = layer.opacity < 255
                if (group) c.saveLayerAlpha(null, layer.opacity)
                p.alpha = 255
                p.colorFilter = null
                c.drawBitmap(layer.bitmap, 0f, 0f, p)
                if (overlay != null) {
                    p.alpha = editor.stroke!!.overlayAlpha
                    c.drawBitmap(overlay, 0f, 0f, p)
                }
                hovering?.draw(c)
                if (group) c.restore()
            }
        }
    }

    private val line = Paint()

    private fun drawGrid(c: Canvas) {
        val step = intArrayOf(1, 10, 100, 1000).first { it * zoom >= 8 || it == 1000 }
        val s = editor.doc.state
        val v = visibleArea()
        if (!v.intersect(0f, 0f, s.width.toFloat(), s.height.toFloat())) return
        line.color = 0x66808080
        line.strokeWidth = 1f
        var x = ceil(v.left / step).toInt() * step
        while (x <= v.right) { c.drawLine(toViewX(x.toFloat()), toViewY(v.top), toViewX(x.toFloat()), toViewY(v.bottom), line); x += step }
        var y = ceil(v.top / step).toInt() * step
        while (y <= v.bottom) { c.drawLine(toViewX(v.left), toViewY(y.toFloat()), toViewX(v.right), toViewY(y.toFloat()), line); y += step }
    }

    private val antsBack = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 1.5f * dp }
    private val antsFront = Paint(antsBack).apply { color = Color.BLACK }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; setShadowLayer(2 * dp, 0f, dp, 0x66000000) }
    private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * dp }

    private fun drawSelection(c: Canvas) {
        val hovering = editor.floating
        val marquee = editor.marquee
        val target = hovering ?: marquee?.box ?: return
        val outline = Path()
        when {
            hovering is Box -> {
                hovering.corners().forEachIndexed { i, p -> if (i == 0) outline.moveTo(p.x, p.y) else outline.lineTo(p.x, p.y) }
                outline.close()
            }
            marquee != null -> outline.set(marquee.path)
        }
        outline.transform(Matrix().apply { setScale(zoom, zoom); postTranslate(originX, originY) })
        antsFront.pathEffect = DashPathEffect(floatArrayOf(5 * dp, 5 * dp), -(SystemClock.uptimeMillis() / 40 % 1000) * dp / 2)
        c.drawPath(outline, antsBack)
        c.drawPath(outline, antsFront)

        handleRing.color = accentColor
        val points = target.handles(if (target is Box) Editor.HANDLE_PAD * dp / zoom else 0f)
        if (target is Box) {
            line.color = accentColor
            line.strokeWidth = 1.5f * dp
            c.drawLine(toViewX(points[1].x), toViewY(points[1].y), toViewX(points[Box.ROTATE].x), toViewY(points[Box.ROTATE].y), line)
        }
        points.forEachIndexed { i, p ->
            val r = (if (target is FloatingPoints || i == Box.ROTATE) 7 else 5) * dp
            c.drawCircle(toViewX(p.x), toViewY(p.y), r, handleFill)
            c.drawCircle(toViewX(p.x), toViewY(p.y), r, handleRing)
        }
        if (target is Box) postInvalidateDelayed(80)
    }

    private val rulerText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9 * dp; color = 0xFF555555.toInt() }

    private fun drawRulers(c: Canvas) {
        val t = ruler
        line.color = 0xFFF4F4F4.toInt()
        c.drawRect(0f, 0f, width.toFloat(), t, line)
        c.drawRect(0f, 0f, t, height.toFloat(), line)
        line.color = 0xFF888888.toInt()
        line.strokeWidth = 1f
        c.drawLine(t, t, width.toFloat(), t, line)
        c.drawLine(t, t, t, height.toFloat(), line)
        val step = generateSequence(1) { if (it.toString()[0] == '2') it / 2 * 5 else it * 2 }.first { it * zoom >= 48 * dp }
        val v = visibleArea()
        var x = floor(v.left / step).toInt() * step
        while (x <= v.right) {
            val px = toViewX(x.toFloat())
            if (px >= t) { c.drawLine(px, t * .4f, px, t, line); c.drawText("$x", px + 2 * dp, t * .55f, rulerText) }
            x += step
        }
        var y = floor(v.top / step).toInt() * step
        while (y <= v.bottom) {
            val py = toViewY(y.toFloat())
            if (py >= t) {
                c.drawLine(t * .4f, py, t, py, line)
                c.save()
                c.rotate(-90f, t * .55f, py)
                c.drawText("$y", t * .55f + 2 * dp, py, rulerText)
                c.restore()
            }
            y += step
        }
        line.color = 0xFFF4F4F4.toInt()
        c.drawRect(0f, 0f, t, t, line)
    }
    // endregion

    // region Touch

    private enum class Mode { IDLE, DRAW, PAN, PINCH }
    private var mode = Mode.IDLE
    private var downAt = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var lastSpan = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (editor.busy) {
            if (mode == Mode.DRAW) editor.pointerUp(true)
            mode = Mode.IDLE
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downAt = e.eventTime
                lastX = e.x
                lastY = e.y
                if (editor.tool == Tool.PAN || editor.adjusting != null) mode = Mode.PAN else {
                    mode = Mode.DRAW
                    editor.pointerDown(toDocX(e.x), toDocY(e.y), dp / zoom)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (mode == Mode.DRAW) {
                    // A second finger means "zoom". A stroke that was just begun is taken back; a longer
                    // one is kept, since then the second touch was probably the palm.
                    editor.pointerUp(cancelled = !(editor.isStroking && e.eventTime - downAt > 400))
                }
                mode = Mode.PINCH
                measure(e, -1)
            }
            MotionEvent.ACTION_MOVE -> when (mode) {
                Mode.DRAW -> drawTo(e)
                Mode.PAN -> {
                    autoFit = false
                    originX += e.x - lastX
                    originY += e.y - lastY
                    lastX = e.x
                    lastY = e.y
                    viewMoved()
                }
                Mode.PINCH -> if (e.pointerCount >= 2) {
                    autoFit = false
                    val (ox, oy, os) = Triple(lastX, lastY, lastSpan)
                    measure(e, -1)
                    originX += lastX - ox
                    originY += lastY - oy
                    zoomAt(if (os > 10 * dp) lastSpan / os else 1f, lastX, lastY)
                }
                Mode.IDLE -> {}
            }
            MotionEvent.ACTION_POINTER_UP -> if (e.pointerCount > 2) measure(e, e.actionIndex) else mode = Mode.IDLE
            MotionEvent.ACTION_UP -> {
                if (mode == Mode.DRAW) {
                    // The finger may have travelled on since the last move event.
                    drawTo(e)
                    editor.pointerUp(false)
                }
                mode = Mode.IDLE
            }
            MotionEvent.ACTION_CANCEL -> {
                if (mode == Mode.DRAW) editor.pointerUp(true)
                mode = Mode.IDLE
            }
        }
        return true
    }

    private fun drawTo(e: MotionEvent) {
        for (i in 0 until e.historySize) editor.pointerMove(toDocX(e.getHistoricalX(i)), toDocY(e.getHistoricalY(i)))
        editor.pointerMove(toDocX(e.x), toDocY(e.y))
        editor.track(toDocX(e.x), toDocY(e.y))
    }

    /** Remembers the centre and spread of the first two fingers, ignoring the one at [skip]. */
    private fun measure(e: MotionEvent, skip: Int) {
        val (a, b) = (0 until e.pointerCount).filter { it != skip }
        lastX = (e.getX(a) + e.getX(b)) / 2
        lastY = (e.getY(a) + e.getY(b)) / 2
        lastSpan = hypot(e.getX(a) - e.getX(b), e.getY(a) - e.getY(b))
    }
    // endregion

    private companion object {
        const val MIN_ZOOM = 0.02f
        const val MAX_ZOOM = 64f
    }
}
