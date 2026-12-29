package com.triggerex.paint.io

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.triggerex.paint.engine.DocState
import com.triggerex.paint.engine.PixelOps
import com.triggerex.paint.engine.flatten
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.math.sqrt

enum class SaveFormat(val label: String, val extension: String, val mime: String) {
    PNG("PNG picture", "png", "image/png"),
    JPEG("JPEG picture", "jpg", "image/jpeg"),
    BMP("BMP picture", "bmp", "image/bmp"),
    GIF("GIF picture", "gif", "image/gif"),
    WEBP("WebP picture", "webp", "image/webp"),
    PROJECT("Paint project (keeps layers)", "paintproj", "application/octet-stream"),
}

/** Bitmaps longer than this on a side risk failing on some devices. */
const val MAX_SIDE = 8192

class LoadedImage(val bitmap: Bitmap, val originalWidth: Int, val originalHeight: Int) {
    val wasReduced get() = originalWidth.toLong() * originalHeight > bitmap.width.toLong() * bitmap.height
}

object ImageIo {
    /** Decodes a picture upright (honouring the camera's EXIF rotation) and no larger than [maxPixels]. */
    fun load(context: Context, uri: Uri, maxPixels: Int): LoadedImage {
        fun open() = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open the picture")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) throw IOException("This file is not a picture Paint can read")

        val scale = minOf(1.0, sqrt(maxPixels.toDouble() / (w.toDouble() * h)), MAX_SIDE / maxOf(w, h).toDouble())
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (1.0 / (inSampleSize * 2) >= scale) inSampleSize *= 2
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        var bmp = open().use { BitmapFactory.decodeStream(it, null, options) } ?: throw IOException("The picture could not be decoded")
        if (scale < 1) {
            val tw = maxOf(1, (w * scale).toInt())
            val th = maxOf(1, (h * scale).toInt())
            if (bmp.width > tw || bmp.height > th) bmp = PixelOps.scale(bmp, tw, th)
        }

        val exif = try { open().use { ExifInterface(it) } } catch (_: IOException) { null }
        val rotation = exif?.rotationDegrees ?: 0
        val flipped = exif?.isFlipped ?: false
        val swapped = rotation % 180 != 0
        if (rotation != 0 || flipped) {
            val m = Matrix()
            if (flipped) m.postScale(-1f, 1f)
            m.postRotate(rotation.toFloat())
            bmp = PixelOps.transform(bmp, m, Color.TRANSPARENT, smooth = false)
        }
        if (!bmp.isMutable || bmp.config != Bitmap.Config.ARGB_8888) bmp = bmp.copy(Bitmap.Config.ARGB_8888, true)
        bmp.setHasAlpha(true)
        return LoadedImage(bmp, if (swapped) h else w, if (swapped) w else h)
    }

    fun encode(state: DocState, format: SaveFormat, out: OutputStream) {
        val ok = when (format) {
            SaveFormat.PNG -> state.flatten().compress(Bitmap.CompressFormat.PNG, 100, out)
            SaveFormat.JPEG -> state.flatten(Color.WHITE).compress(Bitmap.CompressFormat.JPEG, 95, out)
            @Suppress("DEPRECATION")
            SaveFormat.WEBP -> state.flatten().compress(Bitmap.CompressFormat.WEBP, 95, out)
            SaveFormat.BMP -> { BmpEncoder.encode(state.flatten(Color.WHITE), out); true }
            SaveFormat.GIF -> { GifEncoder.encode(state.flatten(Color.WHITE), out); true }
            SaveFormat.PROJECT -> { ProjectIo.writeZip(state, out); true }
        }
        if (!ok) throw IOException("The picture could not be encoded")
    }

    fun writeTo(context: Context, uri: Uri, state: DocState, format: SaveFormat) {
        // Encode first: opening the target empties it, and a failure after that would destroy the last good save.
        val temp = File.createTempFile("save", null, context.cacheDir)
        try {
            temp.outputStream().buffered().use { encode(state, format, it) }
            val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot write to this location")
            out.use { o -> temp.inputStream().use { it.copyTo(o) } }
        } finally {
            temp.delete()
        }
    }

    /** Adds a new picture to the gallery, in Pictures/Paint. Needs no permission from Android 10 on. */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun saveToGallery(context: Context, state: DocState, format: SaveFormat, name: String): Uri {
        val resolver = context.contentResolver
        val uri = resolver.insert(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$name.${format.extension}")
                put(MediaStore.Images.Media.MIME_TYPE, format.mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Paint")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            },
        ) ?: throw IOException("The gallery refused the picture")
        try {
            writeTo(context, uri, state, format)
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    private fun shared(context: Context, dir: String, name: String): File =
        File(context.cacheDir, "shared/$dir").apply { mkdirs() }.resolve(name)

    private fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    /** Writes a picture other apps may read through a temporary grant, for sharing and the clipboard. */
    fun export(context: Context, dir: String, name: String, format: SaveFormat, state: DocState): Uri {
        val file = shared(context, dir, "$name.${format.extension}")
        file.outputStream().buffered().use { encode(state, format, it) }
        return uriFor(context, file)
    }

    /** Fixed location, so the photo is found again even if Android closes Paint while the camera is open. */
    fun cameraFile(context: Context): File = shared(context, "camera", "photo.jpg")
    fun cameraUri(context: Context): Uri = uriFor(context, cameraFile(context))

    fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (_: Exception) { null }

    fun isProject(context: Context, uri: Uri): Boolean =
        context.contentResolver.openInputStream(uri)?.use { it.read() == 'P'.code && it.read() == 'K'.code } ?: false
}
