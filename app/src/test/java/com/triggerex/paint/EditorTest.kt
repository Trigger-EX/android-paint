package com.triggerex.paint

import android.app.Application
import android.graphics.Color
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.triggerex.paint.engine.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Drives the editor with touches, the way the canvas does. One dp equals one pixel here. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class EditorTest {
    private lateinit var ed: Editor
    private val bitmap get() = ed.doc.state.activeLayer.bitmap

    private fun settleDown() {
        val end = System.currentTimeMillis() + 10_000
        do { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(3) } while (ed.busy && System.currentTimeMillis() < end)
        assertFalse("still busy", ed.busy)
    }

    private fun touch(vararg p: Pair<Int, Int>) {
        ed.pointerDown(p[0].first.toFloat(), p[0].second.toFloat(), 1f)
        for ((x, y) in p.drop(1)) ed.pointerMove(x.toFloat(), y.toFloat())
        ed.pointerUp(false)
        settleDown()
    }

    @Before fun start() {
        ed = Editor(ApplicationProvider.getApplicationContext())
        settleDown()
        assertTrue(ed.ready)
        ed.newDrawing(400, 300)
        settleDown()
        ed.changeColor(true, Color.RED)
    }

    private fun redBlock() {
        ed.chooseShape(ShapeKind.RECTANGLE)
        ed.changeFill(PaintStyle.SOLID)
        ed.changeColor(false, Color.RED)
        touch(50 to 50, 100 to 100)
        ed.settle()
        ed.changeColor(false, Color.WHITE)
        assertEquals(Color.RED, bitmap.getPixel(75, 75))
    }

    @Test fun movingASelectionIsOneUndoStep() {
        redBlock()
        val before = bitmap.pixels()
        ed.chooseTool(Tool.SELECT)
        touch(40 to 40, 110 to 110)
        assertNotNull(ed.marquee)
        touch(75 to 75, 275 to 175)
        assertNotNull(ed.floating)
        ed.settle()
        assertEquals(Color.WHITE, bitmap.getPixel(75, 75))
        assertEquals(Color.RED, bitmap.getPixel(275, 175))
        ed.undo()
        assertArrayEquals(before, bitmap.pixels())
    }

    @Test fun cancellingAMovePutsThePixelsBack() {
        redBlock()
        val before = bitmap.pixels()
        ed.chooseTool(Tool.SELECT)
        touch(40 to 40, 110 to 110)
        touch(75 to 75, 275 to 175)
        ed.undo()
        assertArrayEquals(before, bitmap.pixels())
        assertNull(ed.floating)
    }

    @Test fun cropAndUndo() {
        redBlock()
        ed.chooseTool(Tool.SELECT)
        touch(50 to 50, 100 to 90)
        ed.crop(); settleDown()
        assertEquals(50 to 40, ed.doc.state.width to ed.doc.state.height)
        assertEquals(Color.RED, bitmap.getPixel(20, 20))
        ed.undo()
        assertEquals(400 to 300, ed.doc.state.width to ed.doc.state.height)
    }

    @Test fun freeFormCropClearsOutside() {
        redBlock()
        ed.chooseTool(Tool.FREE_SELECT)
        touch(50 to 50, 100 to 50, 50 to 100)
        ed.crop(); settleDown()
        assertEquals(Color.RED, bitmap.getPixel(5, 5))
        assertEquals(Color.WHITE, bitmap.getPixel(45, 45))
    }

    @Test fun cutPasteAndTransparentSelection() {
        redBlock()
        ed.chooseTool(Tool.SELECT)
        touch(40 to 40, 110 to 110)
        ed.copy(cut = true); settleDown()
        assertEquals(Color.WHITE, bitmap.getPixel(75, 75))
        ed.changeColor(true, Color.BLUE)
        ed.chooseTool(Tool.FILL)
        touch(5 to 5)
        assertEquals(Color.BLUE, bitmap.getPixel(200, 150))
        ed.toggleTransparentSelection()
        ed.paste(); settleDown()
        ed.settle()
        // Pasted in the centre; its white margin is see-through.
        assertEquals(Color.RED, bitmap.getPixel(200, 150))
        assertEquals(Color.BLUE, bitmap.getPixel(200 - 33, 150 - 33))
    }

    @Test fun invertSelectionThenDelete() {
        redBlock()
        ed.chooseTool(Tool.SELECT)
        touch(60 to 60, 90 to 90)
        ed.invertSelection()
        ed.deleteSelection()
        assertEquals(Color.RED, bitmap.getPixel(75, 75))
        assertEquals(Color.WHITE, bitmap.getPixel(53, 53))
    }

    @Test fun rotateResizeSkewWholePicture() {
        redBlock()
        ed.rotate(90); settleDown()
        assertEquals(300 to 400, ed.doc.state.width to ed.doc.state.height)
        assertEquals(Color.RED, bitmap.getPixel(225, 75))
        ed.resize(150, 200, 0f, 0f); settleDown()
        assertEquals(Color.RED, bitmap.getPixel(112, 37))
        ed.resize(150, 200, 45f, 0f); settleDown()
        assertEquals(350 to 200, ed.doc.state.width to ed.doc.state.height)
        repeat(3) { ed.undo() }
        assertEquals(400 to 300, ed.doc.state.width to ed.doc.state.height)
        assertEquals(Color.RED, bitmap.getPixel(75, 75))
    }

    @Test fun textIsPlacedAndEmptyTextIsNot() {
        ed.chooseTool(Tool.TEXT)
        touch(50 to 50)
        assertTrue(ed.editingText)
        ed.settle()
        assertFalse(ed.doc.canUndo)
        touch(50 to 50)
        ed.changeText("Hello")
        ed.settle()
        assertTrue(bitmap.pixels().any { it == Color.RED })
    }

    @Test fun polygonGrowsByTapping() {
        ed.chooseShape(ShapeKind.POLYGON)
        touch(100 to 100, 200 to 100)
        touch(200 to 200)
        touch(100 to 200)
        assertEquals(4, (ed.floating as FloatingPoints).points.size)
        ed.settle()
        assertEquals(Color.RED, bitmap.getPixel(100, 150))
        ed.undo()
        assertTrue(bitmap.pixels().all { it == Color.WHITE })
    }

    @Test fun pickerReturnsToTheEarlierTool() {
        redBlock()
        ed.changeColor(true, Color.BLACK)
        ed.chooseTool(Tool.PENCIL)
        ed.chooseTool(Tool.PICKER)
        touch(75 to 75)
        assertEquals(Color.RED, ed.color1)
        assertEquals(Tool.PENCIL, ed.tool)
    }

    @Test fun layersAndAdjustments() {
        ed.addLayer(); settleDown()
        ed.chooseTool(Tool.BRUSH)
        touch(100 to 100, 200 to 100)
        assertEquals(Color.WHITE, ed.doc.state.layers[0].bitmap.getPixel(150, 100))
        assertEquals(Color.RED, bitmap.getPixel(150, 100))
        ed.startAdjusting()
        ed.previewAdjustments(Adjustments(effect = Adjustments.Effect.INVERT))
        ed.finishAdjusting(true); settleDown()
        assertEquals(Color.CYAN, bitmap.getPixel(150, 100))
        assertEquals(0, bitmap.getPixel(10, 10))
        ed.mergeDown(); settleDown()
        assertEquals(1, ed.doc.state.layers.size)
        assertEquals(Color.CYAN, bitmap.getPixel(150, 100))
        while (ed.canUndo) ed.undo()
        assertEquals(1, ed.doc.state.layers.size)
        assertTrue(bitmap.pixels().all { it == Color.WHITE })
        while (ed.canRedo) ed.redo()
        assertEquals(Color.CYAN, bitmap.getPixel(150, 100))
    }

    @Test fun adjustmentsApplyOnlyToTheSelection() {
        ed.chooseTool(Tool.SELECT)
        touch(50 to 50, 100 to 100)
        ed.startAdjusting()
        ed.previewAdjustments(Adjustments(effect = Adjustments.Effect.INVERT))
        ed.finishAdjusting(false)
        ed.startAdjusting()
        ed.previewAdjustments(Adjustments(effect = Adjustments.Effect.INVERT))
        ed.finishAdjusting(true); settleDown()
        ed.settle()
        assertEquals(Color.BLACK, bitmap.getPixel(75, 75))
        assertEquals(Color.WHITE, bitmap.getPixel(150, 150))
    }

    @Test fun zoomingDoesNotApplyWhatIsBeingPlaced() {
        ed.chooseShape(ShapeKind.RECTANGLE)
        touch(50 to 50, 100 to 100)
        ed.pointerDown(300f, 200f, 1f)
        ed.pointerUp(cancelled = true)
        assertNotNull(ed.floating)
        assertFalse(ed.doc.canUndo)

        ed.chooseShape(ShapeKind.POLYGON)
        touch(100 to 100, 200 to 100)
        ed.pointerDown(300f, 250f, 1f)
        ed.pointerUp(cancelled = true)
        assertEquals(2, (ed.floating as FloatingPoints).points.size)
    }

    @Test fun drawingBesideAShapeAppliesItAndStartsTheNext() {
        ed.chooseShape(ShapeKind.RECTANGLE)
        touch(50 to 50, 100 to 100)
        touch(200 to 200, 260 to 260)
        assertTrue(ed.doc.canUndo)
        assertEquals(230f, (ed.floating as Box).cx, 0.5f)
    }

    @Test fun leavingAsksOnlyWhenThereIsUnsavedWork() {
        ed.leave(Leave.NEW)
        assertNotNull(ed.leaving)
        ed.leaveHandled()
        redBlock()
        ed.leave(Leave.TAKE_PHOTO)
        assertNull(ed.leaving)
        assertNotNull(ed.askingToLeave)
        ed.answerLeave(save = false) {}
        assertEquals(Leave.TAKE_PHOTO, ed.leaving?.action)
    }

    @Test fun unsavedWorkComesBackAfterTheAppIsClosed() {
        redBlock()
        ed.autosave()
        val again = Editor(ApplicationProvider.getApplicationContext())
        ed = again
        settleDown()
        assertEquals(Color.RED, bitmap.getPixel(75, 75))
        assertTrue(ed.isDirty)
        assertFalse(ed.showWelcome)
    }
}
