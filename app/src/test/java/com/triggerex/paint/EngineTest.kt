package com.triggerex.paint

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import com.triggerex.paint.engine.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
fun white(w: Int, h: Int) = Document(DocState(w, h, listOf(Layer("Background", newBitmap(w, h, Color.WHITE))), 0))

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class EngineTest {
    private fun draw(doc: Document, type: BrushType, opacity: Int = 255) =
        Stroke(doc.beginEdit(), type, Color.RED, 24f, opacity).apply {
            down(30f, 30f)
            for (i in 1..20) move(30f + i * 25, 30f + (i % 5) * 40f)
            up()
        }

    @Test fun everyBrushPaintsAndUndoesExactly() {
        for (type in BrushType.entries.filter { it != BrushType.ERASER }) for (opacity in listOf(255, 100)) {
            val doc = white(600, 300)
            val before = doc.state.activeLayer.bitmap.pixels()
            draw(doc, type, opacity).commit()
            val after = doc.state.activeLayer.bitmap.pixels()
            assertTrue("$type paints", after.count { it != Color.WHITE } > 1000)
            assertTrue("$type stays opaque", after.all { Color.alpha(it) == 255 })
            doc.undo()
            assertArrayEquals("$type undo", before, doc.state.activeLayer.bitmap.pixels())
            doc.redo()
            assertArrayEquals("$type redo", after, doc.state.activeLayer.bitmap.pixels())
        }
    }

    @Test fun cancelledStrokeLeavesNothing() {
        for (type in BrushType.entries) {
            val doc = white(600, 300)
            draw(doc, type).rollback()
            assertTrue("$type", doc.state.activeLayer.bitmap.pixels().all { it == Color.WHITE })
            assertFalse(doc.canUndo)
        }
    }

    @Test fun strokeStaysInsideReportedArea() {
        for (type in BrushType.entries) {
            val doc = white(600, 300)
            val s = Stroke(doc.beginEdit(), type, Color.RED, 40f)
            val area = RectF(s.down(200f, 150f))
            s.move(240f, 150f)?.let(area::union)
            s.up()?.let(area::union)
            s.commit()
            val b = doc.state.activeLayer.bitmap
            for (y in 0 until 300) for (x in 0 until 600)
                if (b.getPixel(x, y) != Color.WHITE) assertTrue("$type $x,$y outside $area", area.contains(x.toFloat(), y.toFloat()))
        }
    }

    @Test fun onePixelPencilHitsTheTouchedPixel() {
        val doc = white(10, 10)
        Stroke(doc.beginEdit(), BrushType.PENCIL, Color.BLACK, 1f).apply { down(4.7f, 5.2f); up(); commit() }
        val b = doc.state.activeLayer.bitmap
        assertEquals(Color.BLACK, b.getPixel(4, 5))
        assertEquals(1, b.pixels().count { it != Color.WHITE })
    }

    @Test fun eraserClearsUpperLayers() {
        val doc = Document(DocState(100, 100, listOf(Layer("a", newBitmap(100, 100, Color.WHITE)), Layer("b", newBitmap(100, 100, Color.RED))), 1))
        Stroke(doc.beginEdit(), BrushType.ERASER, Color.WHITE, 20f, clear = true).apply { down(50f, 50f); commit() }
        assertEquals(0, doc.state.activeLayer.bitmap.getPixel(50, 50))
        assertEquals(Color.WHITE, doc.state.flatten().getPixel(50, 50))
    }

    @Test fun floodFillStopsAtBordersAndRespectsTolerance() {
        val b = newBitmap(50, 50, Color.WHITE)
        for (i in 10..40) { b.setPixel(i, 10, 0xFF000000.toInt()); b.setPixel(i, 40, 0xFF000000.toInt()); b.setPixel(10, i, 0xFF000000.toInt()); b.setPixel(40, i, 0xFF000000.toInt()) }
        b.setPixel(20, 20, 0xFFF0F0F0.toInt())
        val exact = PixelOps.flood(b, 25, 25, 0)!!
        assertEquals(Rect(11, 11, 40, 40), exact.bounds)
        val c = b.copy(Bitmap.Config.ARGB_8888, true)
        exact.paint(c, Color.RED)
        assertEquals(29 * 29 - 1, c.pixels().count { it == Color.RED })
        PixelOps.flood(b, 25, 25, 20)!!.paint(b, Color.RED)
        assertEquals(29 * 29, b.pixels().count { it == Color.RED })
        assertEquals(Color.WHITE, b.getPixel(0, 0))
    }

    @Test fun everyShapeFillsItsBox() {
        for (k in ShapeKind.entries.filter { !it.usesPoints }) {
            val b = RectF()
            Shapes.path(k, RectF(10f, 20f, 110f, 90f)).computeBounds(b, true)
            assertTrue("$k $b", b.left in 9f..16f && b.top in 19f..26f && b.right in 104f..111f && b.bottom in 84f..91f)
        }
    }

    @Test fun resizingARotatedBoxKeepsTheOppositeCorner() {
        val box = Box(100f, 100f, 80f, 40f, 30f)
        val fixed = box.corners()[0]
        val grip = box.corners()[2]
        box.drag(4, grip.x, grip.y).to(grip.x + 30, grip.y + 10, false)
        val now = box.corners()[0]
        assertEquals(fixed.x, now.x, 0.01f)
        assertEquals(fixed.y, now.y, 0.01f)
        assertEquals(grip.x + 30, box.corners()[2].x, 0.01f)
    }

    @Test fun rotateAndFlipAreLossless() {
        val b = newBitmap(3, 2).apply { for (i in 0 until 6) setPixel(i % 3, i / 3, Color.rgb(i * 40, 0, 0)) }
        val r = PixelOps.transform(b, PixelOps.rotation(90), 0, false)
        assertEquals(2 to 3, r.width to r.height)
        assertEquals(b.getPixel(0, 0), r.getPixel(1, 0))
        assertEquals(b.getPixel(2, 1), r.getPixel(0, 2))
        assertEquals(b.getPixel(0, 1), PixelOps.transform(b, PixelOps.flip(true), 0, false).getPixel(2, 1))
    }

    @Test fun historyIsBoundedByMemory() {
        val doc = Document(DocState(512, 512, listOf(Layer("a", newBitmap(512, 512, Color.WHITE))), 0), 3L shl 20)
        repeat(20) { draw(doc, BrushType.BRUSH).commit() }
        var n = 0
        while (doc.undo()) n++
        assertTrue("$n", n in 1..6)
    }

    @Test fun curveAndPolygonDraw() {
        val style = ShapeStyle(PaintStyle.SOLID, PaintStyle.SOLID, Color.BLACK, Color.GREEN, 4f)
        val doc = white(200, 200)
        FloatingPoints(ShapeKind.POLYGON, mutableListOf(PointF(20f, 20f), PointF(180f, 20f), PointF(100f, 180f)), style).draw(doc.beginEdit().canvas)
        assertEquals(Color.GREEN, doc.state.activeLayer.bitmap.getPixel(100, 60))
        assertEquals(Color.BLACK, doc.state.activeLayer.bitmap.getPixel(100, 20))
    }
}
