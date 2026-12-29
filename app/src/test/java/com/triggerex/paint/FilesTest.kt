package com.triggerex.paint

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import com.triggerex.paint.engine.*
import com.triggerex.paint.io.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class FilesTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun picture(w: Int, h: Int, noisy: Boolean): DocState {
        val rnd = java.util.Random(3)
        val px = IntArray(w * h) {
            val x = it % w
            val y = it / w
            if (noisy) Color.rgb(x * 255 / w, y * 255 / h, rnd.nextInt(256)) else if ((x / 7 + y / 5) % 2 == 0) Color.rgb(200, 30, 60) else Color.rgb(1, 2, 3)
        }
        return DocState(w, h, listOf(Layer("a", newBitmap(w, h).apply { setPixels(px, 0, w, 0, 0, w, h) })), 0)
    }

    private class Decoded(private val image: Any) {
        private val get = image.javaClass.getMethod("getRGB", Int::class.java, Int::class.java)
        fun getRGB(x: Int, y: Int) = get.invoke(image, x, y) as Int
    }

    /**
     * Decodes with the JDK's readers, so our encoders are checked by independent code.
     * Reflection is needed because the Android class path hides javax.imageio.
     */
    private fun jdkDecode(s: DocState, f: SaveFormat): Decoded {
        val out = ByteArrayOutputStream()
        ImageIo.encode(s, f, out)
        val read = Class.forName("javax.imageio.ImageIO").getMethod("read", java.io.InputStream::class.java)
        return Decoded(read.invoke(null, ByteArrayInputStream(out.toByteArray()))!!)
    }

    @Test fun bmpIsExact() {
        val s = picture(101, 57, true)
        val img = jdkDecode(s, SaveFormat.BMP)
        for (y in 0 until 57) for (x in 0 until 101) assertEquals(s.layers[0].bitmap.getPixel(x, y), img.getRGB(x, y))
    }

    @Test fun gifIsExactWithFewColours() {
        val s = picture(301, 157, false)
        val img = jdkDecode(s, SaveFormat.GIF)
        for (y in 0 until 157) for (x in 0 until 301) assertEquals(s.layers[0].bitmap.getPixel(x, y), img.getRGB(x, y))
    }

    @Test fun gifOfAPhotoIsClose() {
        // Large and noisy enough to run through several LZW dictionary resets.
        val s = picture(400, 300, true)
        val img = jdkDecode(s, SaveFormat.GIF)
        var error = 0L
        for (y in 0 until 300) for (x in 0 until 400) {
            val a = s.layers[0].bitmap.getPixel(x, y)
            val b = img.getRGB(x, y)
            error += abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))
        }
        assertTrue("average error ${error / 360000.0}", error / 360000.0 < 20)
    }

    @Test fun cameraPhotosOpenUprightAndReduced() {
        // 400x200 with a red left edge, tagged like a phone held in portrait.
        val b = newBitmap(400, 200, Color.BLUE)
        Canvas(b).drawRect(0f, 0f, 50f, 200f, Paint().apply { color = Color.RED })
        val file = File(context.cacheDir, "photo.jpg")
        file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(file).apply { setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString()); saveAttributes() }

        val full = ImageIo.load(context, Uri.fromFile(file), 1_000_000)
        assertEquals(200 to 400, full.bitmap.width to full.bitmap.height)
        assertTrue(Color.red(full.bitmap.getPixel(100, 10)) > 200)
        assertTrue(Color.blue(full.bitmap.getPixel(100, 390)) > 200)
        assertTrue(full.bitmap.isMutable)
        assertFalse(full.wasReduced)

        val small = ImageIo.load(context, Uri.fromFile(file), 20_000)
        assertEquals(100 to 200, small.bitmap.width to small.bitmap.height)
        assertTrue(small.wasReduced)
    }

    private fun layered(): DocState {
        val top = newBitmap(64, 48)
        Canvas(top).drawCircle(20f, 20f, 10f, Paint().apply { color = Color.argb(128, 10, 200, 30) })
        return DocState(64, 48, listOf(Layer("Background", newBitmap(64, 48, Color.CYAN)), Layer("Top", top, visible = false, opacity = 77)), 1)
    }

    private fun check(a: DocState, b: DocState) {
        assertEquals(a.active, b.active)
        assertEquals(a.layers.map { Triple(it.name, it.visible, it.opacity) }, b.layers.map { Triple(it.name, it.visible, it.opacity) })
        for (i in a.layers.indices) {
            assertArrayEquals(a.layers[i].bitmap.pixels(), b.layers[i].bitmap.pixels())
            assertTrue(b.layers[i].bitmap.isMutable)
        }
    }

    @Test fun projectKeepsLayers() {
        val out = ByteArrayOutputStream()
        ProjectIo.writeZip(layered(), out)
        check(layered(), ProjectIo.readZip(ByteArrayInputStream(out.toByteArray())))
    }

    @Test fun autosaveRoundTrips() {
        val dir = File(context.filesDir, "auto")
        repeat(2) { ProjectIo.writeFolder(dir, layered(), JSONObject().put("dirty", true)) }
        val (state, extra) = ProjectIo.readFolder(dir)!!
        check(layered(), state)
        assertTrue(extra.getBoolean("dirty"))
    }
}
