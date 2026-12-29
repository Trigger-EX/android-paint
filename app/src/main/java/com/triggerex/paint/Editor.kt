package com.triggerex.paint

import android.app.ActivityManager
import android.app.Application
import android.app.WallpaperManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.triggerex.paint.engine.*
import com.triggerex.paint.io.ImageIo
import com.triggerex.paint.io.MAX_SIDE
import com.triggerex.paint.io.ProjectIo
import com.triggerex.paint.io.SaveFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Tool(val label: String, val icon: Int) {
    SELECT("Select", R.drawable.ic_highlight_alt),
    FREE_SELECT("Free-form select", R.drawable.ic_gesture),
    PAN("Move view", R.drawable.ic_pan_tool),
    PENCIL("Pencil", R.drawable.ic_edit),
    BRUSH("Brushes", R.drawable.ic_brush),
    ERASER("Eraser", R.drawable.ic_eraser),
    FILL("Fill", R.drawable.ic_format_color_fill),
    PICKER("Colour picker", R.drawable.ic_colorize),
    TEXT("Text", R.drawable.ic_title),
    SHAPE("Shapes", R.drawable.ic_category),
    ZOOM("Magnifier", R.drawable.ic_zoom_in);

    val hasSize get() = this == PENCIL || this == BRUSH || this == ERASER || this == SHAPE
    val selects get() = this == SELECT || this == FREE_SELECT
}

/** Something that replaces the current drawing, so unsaved work has to be dealt with first. */
enum class Leave { NEW, TAKE_PHOTO, OPEN_PICTURE, OPEN_FILE, OPEN_URI }
class LeaveRequest(val action: Leave, val uri: Uri? = null)

/** A selected area whose pixels are still part of the layer. */
class Marquee(val path: Path, val isRect: Boolean) {
    val bounds = RectF().also { path.computeBounds(it, true) }
    val box = Box(bounds)
}

/** What the canvas view must provide to the editor. */
interface Viewport {
    fun redraw(area: RectF?)
    fun fit()
    fun zoomBy(factor: Float, docX: Float? = null, docY: Float? = null)
    fun actualSize()
    /** The part of the drawing currently on screen, in document coordinates. */
    fun visibleArea(): RectF
}

/** Holds the drawing and everything the user can do with it. All public methods run on the main thread. */
class Editor(private val app: Application) : AndroidViewModel(app) {
    private val totalMemory = ActivityManager.MemoryInfo().also {
        (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it)
    }.totalMem

    /** Photos above this are scaled down on opening, so that editing stays smooth and safe. */
    val maxPixels = when {
        totalMemory >= 5_500_000_000 -> 16_000_000
        totalMemory >= 2_800_000_000 -> 12_500_000
        else -> 6_000_000
    }
    private val undoBudget = (totalMemory / 12).coerceIn(96L shl 20, 512L shl 20)
    private val layerBudget = (totalMemory / 6).coerceAtLeast(150L shl 20)

    // region Observable state

    /** Bumped whenever something non-observable (document, selection) changed; the UI reads it to refresh. */
    var version by mutableIntStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    /** True on a fresh start with nothing restored: the UI then offers camera / open / blank. */
    var showWelcome by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)

    var tool by mutableStateOf(Tool.BRUSH)
        private set
    private var previousTool = Tool.BRUSH
    var brush by mutableStateOf(BrushType.BRUSH)
    var opacity by mutableIntStateOf(255)
    var tolerance by mutableIntStateOf(24)
    var lockAspect by mutableStateOf(false)
    var transparentSelection by mutableStateOf(false)
        private set
    var showGrid by mutableStateOf(false)
        private set
    var showRulers by mutableStateOf(false)
        private set
    var showStatus by mutableStateOf(true)
    var editingText by mutableStateOf(false)
    var pointer by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    var zoom by mutableStateOf(1f)

    var color1 by mutableIntStateOf(Color.BLACK)
        private set
    var color2 by mutableIntStateOf(Color.WHITE)
        private set
    private val sizes = mutableStateMapOf<Tool, Float>()
    val size get() = sizes[tool] ?: 1f
    var shape by mutableStateOf(ShapeKind.LINE)
        private set
    var outline by mutableStateOf(PaintStyle.SOLID)
        private set
    var fill by mutableStateOf(PaintStyle.NONE)
        private set
    var textStyle by mutableStateOf(TextStyle())
        private set
    // endregion

    var doc = Document(DocState(1, 1, listOf(Layer("Background", newBitmap(1, 1, Color.WHITE))), 0))
        private set
    var floating: Floating? = null
        private set
    var marquee: Marquee? = null
        private set
    /** Holds the hole left behind by a lifted selection until the selection is dropped again. */
    private var liftEdit: Document.Edit? = null
    var stroke: Stroke? = null
        private set
    var layerPreview: ColorMatrixColorFilter? = null
        private set
    /** Slider positions while the Adjust panel is open, null when it is closed. */
    var adjusting by mutableStateOf<Adjustments?>(null)
        private set

    /** Waiting for the user to answer "Save your changes?". */
    var askingToLeave by mutableStateOf<LeaveRequest?>(null)
        private set
    /** Cleared to go ahead; the UI carries it out and calls [leaveHandled]. */
    var leaving by mutableStateOf<LeaveRequest?>(null)
        private set
    private var leaveAfterSave: LeaveRequest? = null
    var viewport: Viewport? = null

    // The file "Save" writes to.
    private var fileUri: Uri? = null
    private var fileFormat = SaveFormat.PNG
    var fileName: String? = null
        private set
    val saveFormat get() = fileFormat
    private var savedRevision = 0L
    private var restoredDirty = false
    val isDirty get() = restoredDirty || doc.revision != savedRevision || floating != null

    private val gate = Mutex()
    private val autosaveDir = File(app.filesDir, "autosave")

    init {
        heavy {
            val restored = withContext(Dispatchers.IO) {
                // An earlier instance of the app may still be writing it.
                autosaveLock.withLock { try { ProjectIo.readFolder(autosaveDir) } catch (_: Throwable) { null } }
            }
            if (restored != null) {
                val (state, extra) = restored
                replaceDocument(state)
                fileUri = extra.optString("uri").takeIf { it.isNotEmpty() }?.let(Uri::parse)
                fileFormat = SaveFormat.entries.find { it.name == extra.optString("format") } ?: SaveFormat.PNG
                fileName = extra.optString("name").takeIf { it.isNotEmpty() }
                restoredDirty = extra.optBoolean("dirty")
                color1 = extra.optInt("color1", color1)
                color2 = extra.optInt("color2", color2)
            } else {
                val m = app.resources.displayMetrics
                replaceDocument(blank(min(m.widthPixels, m.heightPixels), (max(m.widthPixels, m.heightPixels) * 0.7f).toInt()))
                showWelcome = true
            }
            ready = true
        }
    }

    /** Runs a slow job; the UI blocks input while [busy]. Jobs queue up behind one another. */
    private fun heavy(block: suspend () -> Unit): Job = viewModelScope.launch {
        gate.withLock {
            busy = true
            try {
                block()
            } catch (_: OutOfMemoryError) {
                leaveAfterSave = null
                message = "Not enough memory for that. Try a smaller picture or fewer layers."
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                leaveAfterSave = null
                message = e.message ?: "Something went wrong"
            } finally {
                if (adjusting == null && layerPreview != null) {
                    // The adjustment is now part of the pixels (or failed), so its preview has done its job.
                    layerPreview = null
                    viewport?.redraw(null)
                }
                busy = false
            }
        }
    }

    private suspend fun <T> work(block: () -> T): T = withContext(Dispatchers.Default) { block() }

    fun changed(area: RectF? = null) {
        viewport?.redraw(area)
        version++
    }

    // region Documents

    private fun blank(w: Int, h: Int) = DocState(w, h, listOf(Layer("Background", newBitmap(w, h, Color.WHITE))), 0)

    private fun replaceDocument(state: DocState) {
        floating = null
        marquee = null
        liftEdit = null
        stroke = null
        layerPreview = null
        adjusting = null
        editingText = false
        doc = Document(state, undoBudget)
        savedRevision = doc.revision
        restoredDirty = false
        fileUri = null
        fileName = null
        fileFormat = SaveFormat.PNG
        // Sizes follow the picture: 5px is a fat line on an icon and invisible on a photo.
        val unit = max(state.width, state.height) / 1000f
        sizes[Tool.PENCIL] = max(1f, unit * 2).roundToInt().toFloat()
        sizes[Tool.BRUSH] = max(2f, unit * 8).roundToInt().toFloat()
        sizes[Tool.ERASER] = max(4f, unit * 30).roundToInt().toFloat()
        sizes[Tool.SHAPE] = max(1f, unit * 5).roundToInt().toFloat()
        textStyle = textStyle.copy(size = max(10f, unit * 50))
        viewport?.fit()
        changed()
    }

    /** Returns an explanation when a picture of this size cannot be edited on this device. */
    fun sizeProblem(w: Int, h: Int): String? = when {
        w < 1 || h < 1 -> "The picture must be at least 1 pixel wide and high"
        w > MAX_SIDE || h > MAX_SIDE -> "The longest side can be $MAX_SIDE pixels"
        w.toLong() * h > maxPixels * 1.05 -> "This phone can edit up to ${maxPixels / 1_000_000} megapixels"
        else -> null
    }

    fun newDrawing(w: Int, h: Int) {
        showWelcome = false
        heavy { replaceDocument(work { blank(w, h) }) }
    }

    fun open(uri: Uri) = heavy {
        val state = withContext(Dispatchers.IO) {
            if (ImageIo.isProject(app, uri)) {
                app.contentResolver.openInputStream(uri)!!.use { ProjectIo.readZip(it) }
            } else {
                val img = ImageIo.load(app, uri, maxPixels)
                if (img.wasReduced) message =
                    "Opened at ${img.bitmap.width} × ${img.bitmap.height} (the original is ${img.originalWidth} × ${img.originalHeight})"
                DocState(img.bitmap.width, img.bitmap.height, listOf(Layer("Background", img.bitmap)), 0)
            }
        }
        val name = withContext(Dispatchers.IO) { ImageIo.displayName(app, uri) }
        replaceDocument(state)
        // Saving never overwrites the original photo: the first save creates a new file.
        fileName = name?.substringBeforeLast('.')?.let { "$it (edited)" }
        fileFormat = if (name?.endsWith(".png", true) == true || state.layers.size > 1) SaveFormat.PNG else SaveFormat.JPEG
        showWelcome = false
        version++
    }

    /** Opens the photo just taken, or pastes it into the current drawing. */
    fun cameraResult(paste: Boolean) {
        val file = ImageIo.cameraFile(app)
        if (!file.exists() || file.length() == 0L) { message = "The camera returned no photo"; return }
        val uri = ImageIo.cameraUri(app)
        if (paste) pasteFrom(uri) else {
            open(uri).invokeOnCompletion { fileName = null }
            // A photo that has not been saved yet counts as unsaved work.
            heavy { restoredDirty = true; version++ }
        }
    }

    private fun defaultName() = "Paint " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(Date())
    fun suggestedName() = fileName ?: defaultName()

    /** The drawing as it looks now, including whatever is still hovering. */
    private fun rendered(): DocState {
        val f = floating ?: return doc.state
        val s = doc.state
        val merged = s.activeLayer.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        f.draw(Canvas(merged))
        return s.copy(layers = s.layers.mapIndexed { i, l -> if (i == s.active) l.copy(bitmap = merged) else l })
    }

    private fun markSaved() {
        savedRevision = if (floating == null) doc.revision else -1
        restoredDirty = false
        // The next autosave must record that the work is saved, and where.
        autosaved = null
        leaving = leaveAfterSave
        leaveAfterSave = null
        version++
    }

    /** Asks about unsaved changes when there are any, then lets the UI go ahead through [leaving]. */
    fun leave(action: Leave, uri: Uri? = null) {
        val request = LeaveRequest(action, uri)
        if (isDirty) askingToLeave = request else leaving = request
    }

    fun answerLeave(save: Boolean, askWhere: () -> Unit) {
        val request = askingToLeave
        askingToLeave = null
        if (save) { leaveAfterSave = request; save(askWhere) } else leaving = request
    }

    fun stay() { askingToLeave = null; leaveAfterSave = null }
    fun leaveHandled() { leaving = null }

    /** Saves to the current file, or as a new picture in the gallery. [askWhere] is the fallback on old Android. */
    fun save(askWhere: () -> Unit) {
        val target = fileUri
        if (target == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return askWhere()
        settle()
        heavy {
            val state = doc.state
            if (target != null) {
                try {
                    withContext(Dispatchers.IO) { ImageIo.writeTo(app, target, state, fileFormat) }
                } catch (e: Exception) {
                    fileUri = null
                    fileFormat = SaveFormat.PNG
                    throw Exception("That file can no longer be changed. Save again to create a new one.", e)
                }
                message = "Saved"
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val name = suggestedName()
                fileUri = withContext(Dispatchers.IO) { ImageIo.saveToGallery(app, state, fileFormat, name) }
                fileName = name
                message = "Saved to your gallery, in Pictures/Paint" + if (state.layers.size > 1) ". To keep the layers, use Save as > Paint project." else ""
            }
            markSaved()
        }
    }

    fun saveAs(uri: Uri, format: SaveFormat) {
        settle()
        heavy {
            withContext(Dispatchers.IO) {
                ImageIo.writeTo(app, uri, doc.state, format)
                try {
                    app.contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (_: SecurityException) { /* The provider only grants access for this session. */ }
            }
            fileUri = uri
            fileFormat = format
            fileName = withContext(Dispatchers.IO) { ImageIo.displayName(app, uri) }?.substringBeforeLast('.') ?: fileName
            message = "Saved"
            markSaved()
        }
    }

    fun share(start: (Uri, String) -> Unit) = heavy {
        val state = rendered()
        val format = if (fileFormat == SaveFormat.JPEG) SaveFormat.JPEG else SaveFormat.PNG
        val uri = withContext(Dispatchers.IO) { ImageIo.export(app, "share", "Paint", format, state) }
        start(uri, format.mime)
    }

    fun print(start: (Bitmap) -> Unit) = heavy {
        val state = rendered()
        start(work { state.flatten(Color.WHITE) })
    }

    fun setWallpaper() = heavy {
        val state = rendered()
        withContext(Dispatchers.IO) { WallpaperManager.getInstance(app).setBitmap(state.flatten(Color.BLACK)) }
        message = "Wallpaper set"
    }

    @Volatile private var autosaved: Triple<Document, Long, Any?>? = null

    /** Called when the app leaves the screen: Android may close it at any time after that. */
    fun autosave() {
        if (!ready || showWelcome) return
        val key = Triple(doc, doc.revision, floating)
        if (floating == null && autosaved == key && !restoredDirty) return
        autosaved = key
        val state = try { rendered() } catch (_: OutOfMemoryError) { doc.state }
        val extra = JSONObject()
            .put("uri", fileUri?.toString() ?: "").put("format", fileFormat.name).put("name", fileName ?: "")
            .put("dirty", isDirty).put("color1", color1).put("color2", color2)
        autosaveScope.launch {
            autosaveLock.withLock {
                try { ProjectIo.writeFolder(autosaveDir, state, extra) } catch (_: Throwable) { autosaved = null }
            }
        }
    }
    // endregion

    // region Tool settings

    fun chooseTool(t: Tool) {
        if (t == tool) return
        settle()
        if (t == Tool.PICKER) previousTool = tool
        tool = t
    }

    fun chooseShape(s: ShapeKind) {
        settle()
        shape = s
        tool = Tool.SHAPE
    }

    fun changeSize(v: Float) { sizes[tool] = v; restyle() }
    fun changeOutline(v: PaintStyle) { outline = v; restyle() }
    fun changeFill(v: PaintStyle) { fill = v; restyle() }
    fun changeColor(first: Boolean, c: Int) {
        val opaque = c or 0xFF000000.toInt()
        if (first) color1 = opaque else color2 = opaque
        restyle()
    }
    fun swapColors() { val c = color1; color1 = color2; color2 = c; restyle() }
    fun changeTextStyle(s: TextStyle) { textStyle = s; restyle() }
    fun changeText(t: String) { (floating as? FloatingText)?.text = t; changed() }
    fun toggleTransparentSelection() { transparentSelection = !transparentSelection; rekey(); changed() }
    fun toggleGrid() { showGrid = !showGrid; changed() }
    fun toggleRulers() { showRulers = !showRulers; viewport?.fit(); changed() }

    private fun shapeStyle() = ShapeStyle(outline, fill, color1, color2, sizes[Tool.SHAPE] ?: 3f)

    /** Colours and styles apply at once to the shape or text still being placed. */
    private fun restyle() {
        when (val f = floating) {
            is FloatingShape -> f.style = shapeStyle()
            is FloatingPoints -> f.style = shapeStyle()
            is FloatingText -> f.style = textStyle.copy(color1 = color1, color2 = color2)
            is FloatingBitmap -> rekey()
            else -> return
        }
        changed()
    }

    private fun rekey() {
        (floating as? FloatingBitmap)?.let { it.keyed = if (transparentSelection) PixelOps.keyOut(it.bitmap, color2) else null }
    }
    // endregion

    // region Undo and floating objects

    val canUndo get() = floating != null || doc.canUndo
    val canRedo get() = floating == null && doc.canRedo

    fun undo() {
        if (floating != null) { cancelFloating(); return }
        marquee = null
        val before = doc.state
        if (doc.undo()) afterHistory(before)
    }

    fun redo() {
        if (floating != null) return
        marquee = null
        val before = doc.state
        if (doc.redo()) afterHistory(before)
    }

    private fun afterHistory(before: DocState) {
        if (before.width != doc.state.width || before.height != doc.state.height) viewport?.fit()
        changed()
    }

    /** Applies the hovering object, if any, and drops the selection. */
    fun settle() {
        val f = floating
        floating = null
        marquee = null
        editingText = false
        val lifted = liftEdit
        liftEdit = null
        if (f != null && !(f is FloatingText && f.text.isBlank())) {
            val e = lifted ?: doc.beginEdit()
            (f as? FloatingBitmap)?.snap()
            e.touch(f.bounds().toOuterRect())
            f.draw(e.canvas)
            e.commit()
        }
        changed()
    }

    fun cancelFloating() {
        liftEdit?.rollback()
        liftEdit = null
        floating = null
        marquee = null
        editingText = false
        changed()
    }

    val hasSelection get() = marquee != null || floating is FloatingBitmap

    /** Copies the selected pixels; with [cut] also clears them from the layer. */
    private fun extract(m: Marquee, cut: Document.Edit?): Pair<Bitmap, RectF> {
        val r = m.bounds.toOuterRect()
        r.intersect(0, 0, doc.state.width, doc.state.height)
        val out = newBitmap(r.width(), r.height())
        Canvas(out).apply {
            translate(-r.left.toFloat(), -r.top.toFloat())
            if (!m.isRect) clipPath(m.path)
            drawBitmap(doc.state.activeLayer.bitmap, 0f, 0f, null)
        }
        if (cut != null) {
            cut.touch(r)
            cut.canvas.save()
            if (m.isRect) cut.canvas.clipRect(r) else cut.canvas.clipPath(m.path)
            cut.canvas.drawPaint(emptyPaint())
            cut.canvas.restore()
        }
        return out to RectF(r)
    }

    /** What erased areas look like: Color 2 on the background layer, transparent on the others. */
    private fun emptyPaint() = Paint().apply {
        if (doc.state.active == 0) color = color2 else xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private fun emptyColor(layer: Int) = if (layer == 0) color2 else Color.TRANSPARENT

    /** Turns the selection into a hovering picture. Returns null when nothing is selected. */
    private fun lift(): FloatingBitmap? {
        (floating as? FloatingBitmap)?.let { return it }
        val m = marquee ?: return null
        val e = doc.beginEdit()
        val (bmp, r) = extract(m, e)
        liftEdit = e
        marquee = null
        return FloatingBitmap(bmp, r).also { floating = it; rekey() }
    }

    fun selectAll() {
        settle()
        if (!tool.selects) tool = Tool.SELECT
        marquee = Marquee(docPath(), true)
        changed()
    }

    private fun docPath() = Path().apply {
        addRect(0f, 0f, doc.state.width.toFloat(), doc.state.height.toFloat(), Path.Direction.CW)
    }

    fun invertSelection() {
        val old = marquee ?: if (floating != null) { settle(); null } else null
        if (old == null) { selectAll(); return }
        val p = docPath().apply { op(old.path, Path.Op.DIFFERENCE) }
        marquee = if (p.isEmpty) null else Marquee(p, false)
        changed()
    }

    fun deleteSelection() {
        val m = marquee
        if (m != null) {
            val e = doc.beginEdit()
            extract(m, e)
            e.commit()
        } else {
            liftEdit?.commit()
        }
        liftEdit = null
        floating = null
        marquee = null
        editingText = false
        changed()
    }

    /** Leaves a copy of the hovering selection in place and keeps the selection for further copies. */
    fun stamp() {
        val f = lift() ?: return
        // The lift and the stamp become one undo step; later stamps get their own.
        val e = liftEdit ?: doc.beginEdit()
        f.snap()
        e.touch(f.bounds().toOuterRect())
        f.draw(e.canvas)
        e.commit()
        liftEdit = null
        changed()
    }
    // endregion

    // region Clipboard

    private var clip: Pair<Uri, Bitmap>? = null

    fun copy(cut: Boolean = false) {
        val f = floating
        val m = marquee
        val bmp = when {
            f != null -> {
                val r = f.bounds().toOuterRect()
                newBitmap(max(1, r.width()), max(1, r.height())).also {
                    val c = Canvas(it)
                    c.translate(-r.left.toFloat(), -r.top.toFloat())
                    f.draw(c)
                }
            }
            m != null -> extract(m, null).first
            else -> doc.state.flatten()
        }
        if (cut) deleteSelection()
        heavy {
            val state = DocState(bmp.width, bmp.height, listOf(Layer("Copy", bmp)), 0)
            // A new name each time, so other apps do not show a cached older copy.
            val uri = withContext(Dispatchers.IO) {
                File(app.cacheDir, "shared/clipboard").listFiles()?.forEach { it.delete() }
                ImageIo.export(app, "clipboard", "copy-${System.currentTimeMillis()}", SaveFormat.PNG, state)
            }
            clip = uri to bmp
            clipboard.setPrimaryClip(ClipData.newUri(app.contentResolver, "Picture from Paint", uri))
            message = if (cut) "Cut" else if (f == null && m == null) "Whole picture copied" else "Copied"
        }
    }

    private val clipboard get() = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    fun paste() {
        val item = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        val uri = item?.uri
        val own = clip
        when {
            own != null && (uri == null && item?.text == null || uri == own.first) -> pasteBitmap(own.second)
            uri != null -> pasteFrom(uri)
            !item?.text.isNullOrBlank() -> {
                chooseTool(Tool.TEXT)
                settle()
                val v = visible()
                placeText(v.left + v.width() * .1f, v.top + v.height() * .2f, item.text.toString())
            }
            else -> message = "There is no picture on the clipboard"
        }
    }

    fun pasteFrom(uri: Uri) = heavy {
        pasteBitmap(withContext(Dispatchers.IO) { ImageIo.load(app, uri, maxPixels) }.bitmap)
    }

    private fun visible(): RectF {
        val d = RectF(0f, 0f, doc.state.width.toFloat(), doc.state.height.toFloat())
        return viewport?.visibleArea()?.takeIf { it.intersect(d) } ?: d
    }

    private fun pasteBitmap(b: Bitmap) {
        settle()
        tool = Tool.SELECT
        val v = visible()
        val s = min(1f, min(v.width() / b.width, v.height() / b.height))
        val w = b.width * s
        val h = b.height * s
        val x = v.centerX() - w / 2
        val y = v.centerY() - h / 2
        floating = FloatingBitmap(b, RectF(x, y, x + w, y + h)).apply { if (s == 1f) snap() }
        rekey()
        changed()
    }
    // endregion

    // region Image commands

    /** Replaces the document state off the main thread; the change is one undo step. */
    private fun restructure(fit: Boolean = true, build: (DocState) -> DocState) {
        settle()
        heavy {
            val s = doc.state
            doc.setState(work { build(s) })
            if (fit) viewport?.fit()
            changed()
        }
    }

    private fun DocState.mapLayers(f: (Int, Bitmap) -> Bitmap): DocState {
        val new = layers.mapIndexed { i, l -> l.copy(bitmap = f(i, l.bitmap)) }
        return copy(width = new[0].bitmap.width, height = new[0].bitmap.height, layers = new)
    }

    fun rotate(degrees: Int) {
        val target = floating ?: lift()
        if (target != null) { target.rotateBy(degrees.toFloat()); changed(); return }
        restructure { s -> s.mapLayers { _, b -> PixelOps.transform(b, PixelOps.rotation(degrees), 0, smooth = false) } }
    }

    fun flip(horizontal: Boolean) {
        val target = floating ?: lift()
        if (target != null) { target.flip(horizontal); changed(); return }
        restructure(fit = false) { s -> s.mapLayers { _, b -> PixelOps.transform(b, PixelOps.flip(horizontal), 0, smooth = false) } }
    }

    /** Size that Resize would act on: the selection when there is one, otherwise the picture. */
    fun resizeSource(): Pair<Int, Int> {
        val b: Box? = floating as? FloatingBitmap ?: marquee?.box
        return if (b != null) b.w.roundToInt() to b.h.roundToInt() else doc.state.width to doc.state.height
    }

    fun resize(w: Int, h: Int, skewH: Float, skewV: Float) {
        val skewed = skewH != 0f || skewV != 0f
        if (skewed) {
            val r = RectF(0f, 0f, w.toFloat(), h.toFloat())
            PixelOps.skew(skewH, skewV).mapRect(r)
            sizeProblem(r.width().roundToInt(), r.height().roundToInt())?.let { message = it; return }
        }
        val sel = lift()
        if (sel != null) {
            if (!skewed) { sel.w = w.toFloat(); sel.h = h.toFloat(); changed(); return }
            heavy {
                val baked = work { PixelOps.transform(PixelOps.scale(sel.bitmap, w, h), PixelOps.skew(skewH, skewV), 0) }
                floating = FloatingBitmap(baked, RectF(0f, 0f, baked.width.toFloat(), baked.height.toFloat())).apply {
                    cx = sel.cx; cy = sel.cy; angle = sel.angle; flipX = sel.flipX; flipY = sel.flipY
                }
                rekey()
                changed()
            }
            return
        }
        restructure { s ->
            s.mapLayers { i, b ->
                val scaled = if (w == b.width && h == b.height) b else PixelOps.scale(b, w, h)
                if (skewed) PixelOps.transform(scaled, PixelOps.skew(skewH, skewV), emptyColor(i)) else scaled
            }
        }
    }

    /** Changes the canvas without scaling the picture, like dragging the canvas edge in Paint. */
    fun setCanvasSize(w: Int, h: Int) =
        restructure { s -> s.mapLayers { i, b -> PixelOps.window(b, Rect(0, 0, w, h), emptyColor(i)) } }

    fun crop() {
        val m = marquee
        val r = (m?.bounds ?: (floating as? FloatingBitmap)?.bounds()?.apply { inset(1f, 1f) })?.toOuterRect()
        if (r == null || !r.intersect(0, 0, doc.state.width, doc.state.height)) {
            message = "Select an area first, then crop"
            chooseTool(Tool.SELECT)
            return
        }
        val back = color2
        restructure { s ->
            s.mapLayers { i, b ->
                PixelOps.window(b, r, Color.TRANSPARENT).also { out ->
                    if (m != null && !m.isRect) {
                        val outside = Path(m.path).apply { fillType = Path.FillType.INVERSE_WINDING; offset(-r.left.toFloat(), -r.top.toFloat()) }
                        Canvas(out).drawPath(outside, Paint().apply {
                            if (i == 0) color = back else xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                        })
                    }
                }
            }
        }
    }

    /** Applies a pixel effect to the selection when there is one, otherwise to the active layer. */
    private fun effect(f: (Bitmap) -> Bitmap) {
        val sel = lift()
        if (sel != null) heavy {
            sel.bitmap = work { f(sel.bitmap) }
            sel.filter = null
            rekey()
            changed()
        } else restructure(fit = false) { s ->
            s.copy(layers = s.layers.mapIndexed { i, l -> if (i == s.active) l.copy(bitmap = f(l.bitmap)) else l })
        }
    }

    fun invertColors() = effect { PixelOps.filter(it, Adjustments.INVERT) }
    fun blackAndWhite() = effect(PixelOps::blackAndWhite)

    /** Opens the Adjust panel, for the selection when there is one and the active layer otherwise. */
    fun startAdjusting() {
        if (floating != null && floating !is FloatingBitmap) settle()
        lift()
        adjusting = Adjustments()
        changed()
    }

    fun previewAdjustments(a: Adjustments) {
        adjusting = a
        showAdjustments(a)
    }

    private fun showAdjustments(a: Adjustments) {
        val filter = if (a.isIdentity) null else ColorMatrixColorFilter(a.matrix())
        val sel = floating as? FloatingBitmap
        if (sel != null) sel.filter = filter else layerPreview = filter
        changed()
    }

    fun finishAdjusting(apply: Boolean) {
        val a = adjusting ?: return
        adjusting = null
        // The preview stays up until the real thing replaces it, see [heavy].
        if (apply && !a.isIdentity) a.matrix().let { m -> effect { PixelOps.filter(it, m) } }
        else showAdjustments(Adjustments())
    }

    fun clearImage() = restructure(fit = false) { s ->
        s.copy(layers = s.layers.mapIndexed { i, l ->
            if (i == s.active) l.copy(bitmap = newBitmap(s.width, s.height, emptyColor(i))) else l
        })
    }
    // endregion

    // region Layers

    private fun roomForLayer(): Boolean {
        val s = doc.state
        if ((s.layers.size + 1) * 4L * s.width * s.height <= layerBudget) return true
        message = "There is no memory for more layers at this picture size"
        return false
    }

    fun activateLayer(index: Int) {
        if (index == doc.state.active) return
        settle()
        doc.setActive(index)
        changed()
    }

    fun addLayer() {
        if (!roomForLayer()) return
        restructure(fit = false) { s ->
            val at = s.active + 1
            s.copy(layers = s.layers.take(at) + Layer("Layer ${s.layers.size + 1}", newBitmap(s.width, s.height)) + s.layers.drop(at), active = at)
        }
    }

    fun duplicateLayer() {
        if (!roomForLayer()) return
        restructure(fit = false) { s ->
            val l = s.activeLayer
            val copy = Layer(l.name + " copy", l.bitmap.copy(Bitmap.Config.ARGB_8888, true), l.visible, l.opacity)
            s.copy(layers = s.layers.take(s.active + 1) + copy + s.layers.drop(s.active + 1), active = s.active + 1)
        }
    }

    fun deleteLayer() {
        if (doc.state.layers.size == 1) { message = "A picture needs at least one layer"; return }
        restructure(fit = false) { s ->
            s.copy(layers = s.layers.filterIndexed { i, _ -> i != s.active }, active = max(0, s.active - 1))
        }
    }

    fun moveLayer(up: Boolean) {
        val to = doc.state.active + if (up) 1 else -1
        if (to !in doc.state.layers.indices) return
        restructure(fit = false) { s ->
            s.copy(layers = s.layers.toMutableList().apply { add(to, removeAt(s.active)) }, active = to)
        }
    }

    fun mergeDown() {
        if (doc.state.active == 0) return
        restructure(fit = false) { s ->
            val low = s.layers[s.active - 1]
            val merged = DocState(s.width, s.height, listOf(low.copy(visible = true), s.activeLayer.copy(visible = true)), 0).flatten()
            val layers = s.layers.toMutableList()
            layers.removeAt(s.active)
            layers[s.active - 1] = low.copy(bitmap = merged, opacity = 255, visible = true)
            s.copy(layers = layers, active = s.active - 1)
        }
    }

    fun setLayerVisible(index: Int, visible: Boolean) = editLayer(index) { it.copy(visible = visible) }
    fun setLayerOpacity(index: Int, opacity: Int) = editLayer(index) { it.copy(opacity = opacity) }

    private fun editLayer(index: Int, f: (Layer) -> Layer) {
        settle()
        val s = doc.state
        doc.setState(s.copy(layers = s.layers.mapIndexed { i, l -> if (i == index) f(l) else l }))
        changed()
    }
    // endregion

    // region Touch input, in document coordinates. `unit` is the size of one dp in document pixels.

    private var onMove: ((Float, Float) -> Unit)? = null
    private var onEnd: ((cancelled: Boolean) -> Unit)? = null

    fun pointerDown(x: Float, y: Float, unit: Float) {
        pointerUp(true)
        track(x, y)
        if (!grabObject(x, y, unit)) startTool(x, y, unit)
    }

    private fun startTool(x: Float, y: Float, unit: Float) {
        when (tool) {
            Tool.PENCIL, Tool.BRUSH, Tool.ERASER -> startStroke(x, y)
            Tool.SELECT -> startRectSelection(x, y)
            Tool.FREE_SELECT -> startFreeSelection(x, y)
            Tool.SHAPE -> startShape(x, y, unit)
            Tool.PICKER -> {
                onMove = { px, py -> pick(px, py) }
                onEnd = { cancelled -> if (!cancelled) tool = previousTool }
                pick(x, y)
            }
            Tool.FILL -> onEnd = { if (!it) floodFill(x.toInt(), y.toInt()) }
            Tool.TEXT -> onEnd = { if (!it) placeText(x, y, "") }
            Tool.ZOOM -> onEnd = { if (!it) viewport?.zoomBy(2f, x, y) }
            Tool.PAN -> {}
        }
    }

    fun pointerMove(x: Float, y: Float) {
        onMove?.invoke(x, y)
    }

    fun track(x: Float, y: Float) { pointer = x.toInt() to y.toInt() }

    fun pointerUp(cancelled: Boolean) {
        val end = onEnd
        onMove = null
        onEnd = null
        end?.invoke(cancelled)
        pointer = null
    }

    /** True while cancelling the current gesture would throw away a noticeable amount of drawing. */
    val isStroking get() = stroke != null

    /** Tries to grab the hovering object or selection. Returns true when the touch is used up. */
    private fun grabObject(x: Float, y: Float, unit: Float): Boolean {
        val target = floating ?: marquee?.box ?: return false
        val near = target.handles(if (target is Box) HANDLE_PAD * unit else 0f)
            .mapIndexed { i, p -> i to hypot(p.x - x, p.y - y) }.minBy { it.second }
        val points = target as? FloatingPoints
        val inside = when (points?.kind) {
            null, ShapeKind.CURVE, ShapeKind.POLYGON -> target.contains(x, y)
            else -> points.nearLine(x, y, 16 * unit)
        }
        val index = when {
            near.second <= (if (inside) 14 else 24) * unit -> near.first
            inside -> Floating.MOVE
            points?.kind == ShapeKind.POLYGON -> {
                // Each touch outside a polygon adds the next corner.
                points.points += PointF(x, y)
                changed()
                points.points.lastIndex
            }
            else -> {
                applyOnTouchOutside(x, y, unit, thenUseTool = target !is FloatingText)
                return true
            }
        }
        val newCorner = points != null && !inside && near.second > 24 * unit
        var drag: Floating.Drag? = null
        onMove = move@{ px, py ->
            if (drag == null) {
                if (hypot(px - x, py - y) < 3 * unit) return@move
                // The pixels are only taken out of the layer once the selection really moves.
                drag = (if (floating == null) lift() ?: return@move else target).drag(index, x, y)
            }
            drag.to(px, py, lockAspect)
            if (floating is FloatingText) textStyle = textStyle.copy(size = (floating as FloatingText).style.size)
            changed()
        }
        onEnd = { cancelled ->
            if (cancelled && newCorner) points!!.points.removeAt(index)
            if (drag == null && !cancelled && target is FloatingText) editingText = true
            changed()
        }
        return true
    }

    /**
     * Touching beside a hovering object applies it and goes on with the tool. This waits until the finger
     * moves or lifts, because the touch may turn out to be the start of a two-finger zoom.
     */
    private fun applyOnTouchOutside(x: Float, y: Float, unit: Float, thenUseTool: Boolean) {
        fun proceed() {
            onMove = null
            onEnd = null
            settle()
            if (thenUseTool) startTool(x, y, unit)
        }
        onMove = { px, py ->
            if (hypot(px - x, py - y) >= 3 * unit) { proceed(); onMove?.invoke(px, py) }
        }
        onEnd = { cancelled -> if (!cancelled) { proceed(); pointerUp(false) } }
    }

    private fun startStroke(x: Float, y: Float) {
        val type = when (tool) { Tool.PENCIL -> BrushType.PENCIL; Tool.ERASER -> BrushType.ERASER; else -> brush }
        if (!doc.state.activeLayer.visible) { message = "This layer is hidden. Show it in Layers to draw on it."; return }
        val background = doc.state.active == 0
        val s = try {
            Stroke(doc.beginEdit(), type, if (tool == Tool.ERASER) color2 else color1, size, opacity,
                clear = !background, seed = doc.revision.toInt())
        } catch (_: OutOfMemoryError) {
            message = "Not enough memory for a see-through brush on this picture"
            return
        }
        stroke = s
        // Not `viewport?.redraw(s.down(...))`: without a viewport the argument would never be evaluated.
        s.down(x, y).let { viewport?.redraw(it) }
        val ticker = if (s.continuous) viewModelScope.launch {
            while (isActive) { delay(30); s.tick().let { viewport?.redraw(it) } }
        } else null
        onMove = { px, py -> s.move(px, py)?.let { viewport?.redraw(it) } }
        onEnd = { cancelled ->
            ticker?.cancel()
            if (cancelled) s.rollback() else { s.up(); s.commit() }
            stroke = null
            changed(s.changedArea)
        }
    }

    private fun startRectSelection(x: Float, y: Float) {
        val w = doc.state.width.toFloat()
        val h = doc.state.height.toFloat()
        onMove = { px, py ->
            val r = RectF(min(x, px), min(y, py), max(x, px), max(y, py))
            marquee = if (!r.intersect(0f, 0f, w, h)) null else {
                r.set(r.toOuterRect())
                Marquee(Path().apply { addRect(r, Path.Direction.CW) }, true)
            }
            changed(EMPTY)
        }
        onEnd = { cancelled ->
            if (cancelled || marquee?.bounds?.let { it.width() < 2 || it.height() < 2 } == true) marquee = null
            changed(EMPTY)
        }
    }

    private fun startFreeSelection(x: Float, y: Float) {
        val p = Path().apply { moveTo(x, y) }
        onMove = { px, py ->
            p.lineTo(px, py)
            marquee = Marquee(Path(p), false)
            changed(EMPTY)
        }
        onEnd = { cancelled ->
            p.close()
            p.op(docPath(), Path.Op.INTERSECT)
            marquee = if (cancelled || p.isEmpty) null else Marquee(p, false).takeIf { it.bounds.width() >= 2 && it.bounds.height() >= 2 }
            changed(EMPTY)
        }
    }

    private fun startShape(x: Float, y: Float, unit: Float) {
        val kind = shape
        val style = shapeStyle()
        onMove = { px, py ->
            var ex = px
            var ey = py
            if (kind.usesPoints) {
                if (lockAspect) {
                    // Snap to multiples of 45 degrees.
                    val dx = px - x
                    val dy = py - y
                    when {
                        abs(dx) > 2.41f * abs(dy) -> ey = y
                        abs(dy) > 2.41f * abs(dx) -> ex = x
                        else -> max(abs(dx), abs(dy)).let { ex = x + if (dx < 0) -it else it; ey = y + if (dy < 0) -it else it }
                    }
                }
                val f = floating as? FloatingPoints ?: FloatingPoints(
                    kind, MutableList(if (kind == ShapeKind.CURVE) 4 else 2) { PointF(x, y) }, style
                ).also { floating = it }
                f.setEnd(ex, ey)
            } else {
                if (lockAspect) {
                    val d = max(abs(px - x), abs(py - y))
                    ex = x + if (px < x) -d else d
                    ey = y + if (py < y) -d else d
                }
                floating = FloatingShape(kind, RectF(min(x, ex), min(y, ey), max(x, ex), max(y, ey)), style)
            }
            changed()
        }
        onEnd = { cancelled ->
            val tiny = when (val f = floating) {
                is Box -> f.w < 4 * unit && f.h < 4 * unit
                is FloatingPoints -> f.points.let { hypot(it.last().x - it[0].x, it.last().y - it[0].y) < 4 * unit }
                null -> false
            }
            if (cancelled || tiny) floating = null
            changed()
        }
    }

    private fun placeText(x: Float, y: Float, text: String) {
        val style = textStyle.copy(color1 = color1, color2 = color2)
        val left = x.coerceIn(0f, doc.state.width * .9f)
        val width = max(style.size * 4, min(doc.state.width - left, visible().right - left) * .9f)
        floating = FloatingText(RectF(left, y, left + width, y + 1), text, style)
        editingText = true
        changed()
    }

    private fun pick(x: Float, y: Float) {
        val s = doc.state
        if (x < 0 || y < 0 || x >= s.width || y >= s.height) return
        val px = newBitmap(1, 1, Color.WHITE)
        s.drawTo(Canvas(px).apply { translate(-x.toInt().toFloat(), -y.toInt().toFloat()) })
        changeColor(true, px.getPixel(0, 0))
    }

    private fun floodFill(x: Int, y: Int) {
        if (!doc.state.activeLayer.visible) { message = "This layer is hidden. Show it in Layers to draw on it."; return }
        val color = color1
        val tolerance = tolerance
        heavy {
            val e = doc.beginEdit()
            val area = work {
                PixelOps.flood(e.bitmap, x, y, tolerance)?.also { e.touch(it.bounds); it.paint(e.bitmap, color) }?.bounds
            }
            if (area != null) { e.commit(); changed(RectF(area)) }
        }
    }
    // endregion

    companion object {
        /** Distance in dp between an object and its handles. */
        const val HANDLE_PAD = 10f
        private val EMPTY = RectF()
        private val autosaveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val autosaveLock = Mutex()
    }
}
