package com.triggerex.paint.io

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.triggerex.paint.engine.DocState
import com.triggerex.paint.engine.Layer
import com.triggerex.paint.engine.newBitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Layered storage: a zip of PNGs for project files, and a folder of raw pixels for the fast autosave. */
object ProjectIo {
    private const val META = "paint.json"
    private const val BAND = 64

    private fun meta(state: DocState) = JSONObject().apply {
        put("version", 1)
        put("width", state.width)
        put("height", state.height)
        put("active", state.active)
        put("layers", JSONArray().apply {
            for (l in state.layers) put(JSONObject().put("name", l.name).put("visible", l.visible).put("opacity", l.opacity))
        })
    }

    private fun build(meta: JSONObject, bitmaps: (Int) -> Bitmap?): DocState {
        val layers = meta.getJSONArray("layers")
        val w = meta.getInt("width")
        val h = meta.getInt("height")
        val list = List(layers.length()) { i ->
            val o = layers.getJSONObject(i)
            val b = bitmaps(i)
            if (b == null || b.width != w || b.height != h) throw IOException("The project file is damaged")
            Layer(o.getString("name"), b, o.getBoolean("visible"), o.getInt("opacity").coerceIn(0, 255))
        }
        if (list.isEmpty()) throw IOException("The project file is damaged")
        return DocState(w, h, list, meta.getInt("active").coerceIn(list.indices))
    }

    fun writeZip(state: DocState, out: OutputStream) {
        val zip = ZipOutputStream(out)
        zip.putNextEntry(ZipEntry(META))
        zip.write(meta(state).toString().toByteArray())
        state.layers.forEachIndexed { i, l ->
            zip.putNextEntry(ZipEntry("layer$i.png"))
            l.bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
        }
        zip.finish()
        zip.flush()
    }

    fun readZip(input: InputStream): DocState {
        var meta: JSONObject? = null
        val images = HashMap<Int, Bitmap>()
        val zip = ZipInputStream(input.buffered())
        while (true) {
            val e = zip.nextEntry ?: break
            if (e.name == META) meta = JSONObject(zip.readBytes().decodeToString())
            else Regex("layer(\\d+)\\.png").matchEntire(e.name)?.let { m ->
                val bytes = zip.readBytes()
                val opts = BitmapFactory.Options().apply { inMutable = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.let {
                    it.setHasAlpha(true)
                    images[m.groupValues[1].toInt()] = it
                }
            }
        }
        return build(meta ?: throw IOException("This is not a Paint project")) { images[it] }
    }

    /** Visits a picture in strips of rows, so a large photo never needs a second full-size buffer. */
    private inline fun bands(w: Int, h: Int, visit: (y: Int, rows: Int, px: IntArray, buf: ByteBuffer) -> Unit) {
        val px = IntArray(w * BAND)
        val buf = ByteBuffer.allocateDirect(w * BAND * 4)
        for (y in 0 until h step BAND) {
            val rows = minOf(BAND, h - y)
            buf.clear()
            buf.limit(rows * w * 4)
            visit(y, rows, px, buf)
        }
    }

    /** Writes to a temporary folder first, so an interrupted save never replaces a good one. */
    fun writeFolder(dir: File, state: DocState, extra: JSONObject) {
        val tmp = File(dir.path + ".tmp")
        tmp.deleteRecursively()
        if (!tmp.mkdirs()) throw IOException("Cannot create ${tmp.path}")
        state.layers.forEachIndexed { i, l ->
            File(tmp, "layer$i.raw").outputStream().channel.use { ch ->
                bands(state.width, state.height) { y, rows, px, buf ->
                    l.bitmap.getPixels(px, 0, state.width, 0, y, state.width, rows)
                    buf.asIntBuffer().put(px, 0, rows * state.width)
                    while (buf.hasRemaining()) ch.write(buf)
                }
            }
        }
        File(tmp, META).writeText(meta(state).put("extra", extra).toString())
        dir.deleteRecursively()
        if (!tmp.renameTo(dir)) throw IOException("Cannot finish the autosave")
    }

    fun readFolder(dir: File): Pair<DocState, JSONObject>? {
        val source = if (File(dir, META).exists()) dir else File(dir.path + ".tmp")
        val file = File(source, META)
        if (!file.exists()) return null
        val meta = JSONObject(file.readText())
        val w = meta.getInt("width")
        val h = meta.getInt("height")
        val state = build(meta) { i ->
            val raw = File(source, "layer$i.raw")
            if (raw.length() != w * h * 4L) null else {
                newBitmap(w, h).also { bitmap ->
                    raw.inputStream().channel.use { ch ->
                        bands(w, h) { y, rows, px, buf ->
                            while (buf.hasRemaining()) if (ch.read(buf) < 0) throw IOException("The autosave is cut short")
                            buf.flip()
                            buf.asIntBuffer().get(px, 0, rows * w)
                            bitmap.setPixels(px, 0, w, 0, y, w, rows)
                        }
                    }
                }
            }
        }
        return state to meta.getJSONObject("extra")
    }
}
