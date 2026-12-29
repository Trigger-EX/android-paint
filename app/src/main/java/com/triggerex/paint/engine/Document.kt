package com.triggerex.paint.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect

/** Layer metadata is immutable; the pixels in [bitmap] are edited in place through an [Edit]. */
data class Layer(
    val name: String,
    val bitmap: Bitmap,
    val visible: Boolean = true,
    val opacity: Int = 255,
    val id: Long = nextId(),
) {
    companion object {
        private var counter = 0L
        @Synchronized fun nextId(): Long = ++counter
    }
}

data class DocState(val width: Int, val height: Int, val layers: List<Layer>, val active: Int) {
    val activeLayer: Layer get() = layers[active]
}

internal val srcPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }

fun newBitmap(w: Int, h: Int, color: Int = Color.TRANSPARENT): Bitmap =
    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        if (color != Color.TRANSPARENT) eraseColor(color)
    }

/**
 * The drawing: a stack of layers (index 0 is the background) plus undo history.
 *
 * Two kinds of history entry exist. Pixel edits remember only the 256px tiles they touched, so a
 * brush stroke on a 12 megapixel photo stays cheap. Structural edits (resize, crop, add layer...)
 * swap the whole immutable [DocState], keeping the previous bitmaps alive.
 */
class Document(initial: DocState, private val undoBudgetBytes: Long = 256L shl 20) {
    var state: DocState = initial
        private set

    /** Changes with every modification, including undo and redo. */
    var revision = 0L
        private set

    private sealed interface Entry { val bytes: Long }
    private class Tiles(val bitmap: Bitmap, val tiles: Map<Int, Bitmap>) : Entry {
        override val bytes = tiles.values.sumOf { it.byteCount.toLong() }
    }
    private class Whole(val state: DocState, override val bytes: Long) : Entry

    private val undoStack = ArrayDeque<Entry>()
    private val redoStack = ArrayDeque<Entry>()
    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    fun setState(new: DocState) {
        require(new.layers.isNotEmpty() && new.active in new.layers.indices)
        val old = state
        state = new
        push(Whole(old, retainedBytes(old, new)))
    }

    /** For changes that should not appear in history, such as which layer is active. */
    fun setActive(index: Int) {
        state = state.copy(active = index.coerceIn(state.layers.indices))
    }

    fun undo(): Boolean = swap(undoStack, redoStack)
    fun redo(): Boolean = swap(redoStack, undoStack)

    private fun swap(from: ArrayDeque<Entry>, to: ArrayDeque<Entry>): Boolean {
        val entry = from.removeLastOrNull() ?: return false
        to.addLast(
            when (entry) {
                is Whole -> {
                    val old = state
                    state = entry.state
                    Whole(old, retainedBytes(old, state))
                }
                is Tiles -> {
                    val current = entry.tiles.mapValues { (key, _) -> copyTile(entry.bitmap, key) }
                    restore(entry.bitmap, entry.tiles)
                    Tiles(entry.bitmap, current)
                }
            }
        )
        revision++
        return true
    }

    private fun push(entry: Entry) {
        redoStack.clear()
        undoStack.addLast(entry)
        revision++
        var total = undoStack.sumOf { it.bytes }
        while (total > undoBudgetBytes && undoStack.size > 1) total -= undoStack.removeFirst().bytes
    }

    private fun retainedBytes(old: DocState, new: DocState): Long {
        val live = new.layers.map { it.bitmap }
        return old.layers.filter { l -> live.none { it === l.bitmap } }.sumOf { it.bitmap.byteCount.toLong() }
    }

    fun beginEdit(): Edit = Edit(state.activeLayer.bitmap)

    /** An in-place pixel edit. Call [touch] before drawing on an area, then [commit] or [rollback]. */
    inner class Edit(val bitmap: Bitmap) {
        val canvas = Canvas(bitmap)
        private val tiles = LinkedHashMap<Int, Bitmap>()

        fun touch(area: Rect) {
            val r = Rect(area)
            if (!r.intersect(0, 0, bitmap.width, bitmap.height)) return
            for (ty in r.top / TILE..(r.bottom - 1) / TILE)
                for (tx in r.left / TILE..(r.right - 1) / TILE)
                    tiles.getOrPut(ty * STRIDE + tx) { copyTile(bitmap, ty * STRIDE + tx) }
        }

        fun commit() {
            if (tiles.isNotEmpty()) push(Tiles(bitmap, tiles))
        }

        fun rollback() {
            restore(bitmap, tiles)
            tiles.clear()
        }
    }

    private companion object {
        const val TILE = 256
        const val STRIDE = 1 shl 12

        fun copyTile(src: Bitmap, key: Int): Bitmap {
            val x = key % STRIDE * TILE
            val y = key / STRIDE * TILE
            val out = newBitmap(minOf(TILE, src.width - x), minOf(TILE, src.height - y))
            Canvas(out).drawBitmap(src, -x.toFloat(), -y.toFloat(), srcPaint)
            return out
        }

        fun restore(dst: Bitmap, tiles: Map<Int, Bitmap>) {
            val canvas = Canvas(dst)
            for ((key, tile) in tiles)
                canvas.drawBitmap(tile, (key % STRIDE * TILE).toFloat(), (key / STRIDE * TILE).toFloat(), srcPaint)
        }
    }
}

/** Draws every visible layer, bottom to top. */
fun DocState.drawTo(canvas: Canvas) {
    val p = Paint()
    for (l in layers) if (l.visible) {
        p.alpha = l.opacity
        canvas.drawBitmap(l.bitmap, 0f, 0f, p)
    }
}

fun DocState.flatten(background: Int = Color.TRANSPARENT): Bitmap =
    newBitmap(width, height, background).also { drawTo(Canvas(it)) }
