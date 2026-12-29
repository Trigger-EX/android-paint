package com.triggerex.paint.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.triggerex.paint.Editor
import com.triggerex.paint.R
import com.triggerex.paint.engine.Adjustments
import com.triggerex.paint.engine.FloatingText
import com.triggerex.paint.io.SaveFormat
import kotlin.math.min
import kotlin.math.roundToInt
import android.graphics.Color as AColor

@Composable
fun WelcomeDialog(editor: Editor, actions: Actions) = AlertDialog(
    onDismissRequest = { editor.showWelcome = false },
    title = { Text("What would you like to paint on?") },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            @Composable
            fun Big(label: String, icon: Int, primary: Boolean, onClick: () -> Unit) {
                val content: @Composable () -> Unit = {
                    Icon(painterResource(icon), null)
                    Text(label, Modifier.padding(start = 12.dp))
                }
                val m = Modifier.fillMaxWidth().height(56.dp)
                if (primary) Button(onClick, m) { content() } else FilledTonalButton(onClick, m) { content() }
            }
            Big("Take a photo", R.drawable.ic_photo_camera, true, actions.takePhoto)
            Big("Open a picture", R.drawable.ic_image, false, actions.openPicture)
            Big("Start with a blank canvas", R.drawable.ic_note_add, false) { editor.showWelcome = false }
        }
    },
    confirmButton = {},
)


@Composable
fun UnsavedDialog(save: () -> Unit, discard: () -> Unit, cancel: () -> Unit) = AlertDialog(
    onDismissRequest = cancel,
    title = { Text("Save your changes?") },
    text = { Text("The current picture has changes that are not saved yet.") },
    confirmButton = { TextButton(save) { Text("Save") } },
    dismissButton = {
        TextButton(cancel) { Text("Cancel") }
        TextButton(discard) { Text("Don't save") }
    },
)

@Composable
fun SaveAsDialog(current: SaveFormat, choose: (SaveFormat) -> Unit, close: () -> Unit) {
    var format by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Save as") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (f in SaveFormat.entries) Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { format = f }, verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(f == format, { format = f })
                    Text(f.label)
                }
            }
        },
        confirmButton = { TextButton({ choose(format) }) { Text("Choose location") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}

@Composable
private fun NumberField(label: String, value: String, modifier: Modifier = Modifier, signed: Boolean = false, onChange: (String) -> Unit) = OutlinedTextField(
    value, { v -> onChange(v.filterIndexed { i, c -> c.isDigit() || signed && c == '-' && i == 0 }.take(5)) },
    modifier, label = { Text(label) }, singleLine = true,
    // Phone-style number pads have no minus key, so signed fields use the full keyboard.
    keyboardOptions = KeyboardOptions(keyboardType = if (signed) KeyboardType.Text else KeyboardType.Number),
)

@Composable
private fun FormDialog(title: String, problem: String?, ok: String, close: () -> Unit, apply: () -> Unit, content: @Composable ColumnScope.() -> Unit) = AlertDialog(
    onDismissRequest = close,
    title = { Text(title) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
            content()
            if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    },
    confirmButton = { TextButton({ close(); apply() }, enabled = problem == null) { Text(ok) } },
    dismissButton = { TextButton(close) { Text("Cancel") } },
)

@Composable
private fun CheckRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, onChange)
        Text(label)
    }

@Composable
fun NewDialog(editor: Editor, close: () -> Unit) {
    var w by remember { mutableStateOf(editor.doc.state.width.toString()) }
    var h by remember { mutableStateOf(editor.doc.state.height.toString()) }
    val pw = w.toIntOrNull() ?: 0
    val ph = h.toIntOrNull() ?: 0
    FormDialog("New picture", editor.sizeProblem(pw, ph), "Create", close, { editor.newDrawing(pw, ph) }) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberField("Width (px)", w, Modifier.weight(1f)) { w = it }
            NumberField("Height (px)", h, Modifier.weight(1f)) { h = it }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            for ((name, a, b) in listOf(Triple("Square", 1080, 1080), Triple("Portrait", 1080, 1920), Triple("Landscape", 1920, 1080), Triple("Small", 640, 480)))
                Pill(name, on = pw == a && ph == b) { w = "$a"; h = "$b" }
        }
    }
}

@Composable
fun ResizeDialog(editor: Editor, close: () -> Unit) {
    val (w0, h0) = remember { editor.resizeSource() }
    var percent by remember { mutableStateOf(true) }
    var keep by remember { mutableStateOf(true) }
    var w by remember { mutableStateOf("100") }
    var h by remember { mutableStateOf("100") }
    var sh by remember { mutableStateOf("0") }
    var sv by remember { mutableStateOf("0") }

    fun pixels(v: String, full: Int) = (v.toIntOrNull() ?: 0).let { if (percent) (full * it / 100f).roundToInt() else it }
    val pw = pixels(w, w0)
    val ph = pixels(h, h0)
    val skewH = sh.toFloatOrNull()
    val skewV = sv.toFloatOrNull()
    val problem = editor.sizeProblem(pw, ph)
        ?: if (skewH == null || skewV == null || skewH !in -80f..80f || skewV !in -80f..80f) "Skew must be between -80 and 80 degrees" else null
    fun other(v: String, from: Int, to: Int) = if (percent) v else ((v.toIntOrNull() ?: 0) * to.toFloat() / from).roundToInt().toString()

    FormDialog(if (editor.hasSelection) "Resize and skew selection" else "Resize and skew", problem, "Apply", close,
        { editor.resize(pw, ph, skewH!!, skewV!!) }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Percent", on = percent) { if (!percent) { percent = true; w = "100"; h = "100" } }
            Pill("Pixels", on = !percent) { if (percent) { w = "$pw"; h = "$ph"; percent = false } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberField("Width", w, Modifier.weight(1f)) { w = it; if (keep) h = other(it, w0, h0) }
            NumberField("Height", h, Modifier.weight(1f)) { h = it; if (keep) w = other(it, h0, w0) }
        }
        CheckRow("Keep proportions", keep) { keep = it; if (it) h = other(w, w0, h0) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberField("Skew across (°)", sh, Modifier.weight(1f), signed = true) { sh = it }
            NumberField("Skew down (°)", sv, Modifier.weight(1f), signed = true) { sv = it }
        }
        Text("$w0 × $h0 px becomes $pw × $ph px", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun PropertiesDialog(editor: Editor, close: () -> Unit) {
    val s = editor.doc.state
    var w by remember { mutableStateOf(s.width.toString()) }
    var h by remember { mutableStateOf(s.height.toString()) }
    val pw = w.toIntOrNull() ?: 0
    val ph = h.toIntOrNull() ?: 0
    FormDialog("Image properties", editor.sizeProblem(pw, ph), "Apply", close, {
        if (pw != s.width || ph != s.height) editor.setCanvasSize(pw, ph)
    }) {
        Text("${editor.fileName ?: "Not saved yet"}\n${s.width} × ${s.height} px, %.1f megapixels, ${s.layers.size} ${if (s.layers.size == 1) "layer" else "layers"}".format(s.width * s.height / 1e6))
        Text("Canvas size. This adds or cuts off space at the right and bottom; the picture itself is not scaled.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumberField("Width (px)", w, Modifier.weight(1f)) { w = it }
            NumberField("Height (px)", h, Modifier.weight(1f)) { h = it }
        }
    }
}

// region Colour

@Composable
fun ColorDialog(editor: Editor, close: () -> Unit) {
    val first = remember { editingFirstColor }
    val start = remember { FloatArray(3).also { AColor.colorToHSV(if (first) editor.color1 else editor.color2, it) } }
    var hue by remember { mutableFloatStateOf(start[0]) }
    var sat by remember { mutableFloatStateOf(start[1]) }
    var value by remember { mutableFloatStateOf(start[2]) }
    val color = AColor.HSVToColor(floatArrayOf(hue, sat, value))
    var hex by remember { mutableStateOf("%06X".format(color and 0xFFFFFF)) }
    fun sync() { hex = "%06X".format(AColor.HSVToColor(floatArrayOf(hue, sat, value)) and 0xFFFFFF) }
    fun set(c: Int) {
        val v = FloatArray(3).also { AColor.colorToHSV(c, it) }
        // Greys have no hue; keep the slider where it is.
        if (v[1] > 0 && v[2] > 0) hue = v[0]
        sat = v[1]
        value = v[2]
    }
    FormDialog("Edit colour ${if (first) 1 else 2}", if (hex.length == 6) null else "Enter six characters, such as FF8800", "Use colour", close, {
        customColors.value = (listOf(color) + customColors.value).distinct().take(10)
        editor.changeColor(first, color)
    }) {
        Canvas(
            Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(10.dp)).semantics { contentDescription = "Shade" }
                .pointerInput(Unit) {
                    fun at(p: Offset) {
                        sat = (p.x / size.width).coerceIn(0f, 1f)
                        value = 1 - (p.y / size.height).coerceIn(0f, 1f)
                        sync()
                    }
                    awaitEachGesture { val d = awaitFirstDown(); at(d.position); drag(d.id) { it.consume(); at(it.position) } }
                }
        ) {
            drawRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(hue, 1f, 1f))))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
            val at = Offset(sat * size.width, (1 - value) * size.height)
            drawCircle(Color.Black, 9.dp.toPx(), at, style = Stroke(4.dp.toPx()))
            drawCircle(Color.White, 9.dp.toPx(), at, style = Stroke(2.dp.toPx()))
        }
        Canvas(
            Modifier.fillMaxWidth().height(32.dp).clip(RoundedCornerShape(10.dp)).semantics { contentDescription = "Hue" }
                .pointerInput(Unit) {
                    fun at(p: Offset) { hue = (p.x / size.width).coerceIn(0f, 1f) * 359.9f; sync() }
                    awaitEachGesture { val d = awaitFirstDown(); at(d.position); drag(d.id) { it.consume(); at(it.position) } }
                }
        ) {
            drawRect(Brush.horizontalGradient((0..6).map { Color.hsv(it * 60f % 360, 1f, 1f) }))
            val x = hue / 360 * size.width
            drawLine(Color.Black, Offset(x, 0f), Offset(x, size.height), 6.dp.toPx())
            drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), 3.dp.toPx())
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(Color(color)).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp)))
            OutlinedTextField(hex, { v ->
                hex = v.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
                if (hex.length == 6) set(hex.toInt(16) or 0xFF000000.toInt())
            }, label = { Text("Hex") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Text("Red ${AColor.red(color)}, green ${AColor.green(color)}, blue ${AColor.blue(color)}", style = MaterialTheme.typography.bodySmall)
    }
}
// endregion

// region Panels that leave the picture visible

@Composable
private fun PanelFrame(title: String, cancel: (() -> Unit)?, done: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (cancel != null) IconButton(cancel) { Icon(painterResource(R.drawable.ic_close), "Cancel") }
                IconButton(done) { Icon(painterResource(R.drawable.ic_check), "Done", tint = MaterialTheme.colorScheme.primary) }
            }
            content()
        }
    }

@Composable
fun AdjustPanel(editor: Editor, close: () -> Unit) {
    var a by remember { mutableStateOf(Adjustments()) }
    fun set(v: Adjustments) { a = v; editor.previewAdjustments(v) }
    PanelFrame("Adjust photo", { editor.previewAdjustments(null); close() }, { editor.applyAdjustments(a); close() }) {
        Column(Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState())) {
            @Composable
            fun Line(label: String, v: Float, change: (Float) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.width(84.dp), style = MaterialTheme.typography.labelLarge)
                Slider(v, change, Modifier.weight(1f).height(40.dp).semantics { contentDescription = label }, valueRange = -100f..100f)
                Text("${v.roundToInt()}", Modifier.width(40.dp).padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
            }
            Line("Brightness", a.brightness) { set(a.copy(brightness = it)) }
            Line("Contrast", a.contrast) { set(a.copy(contrast = it)) }
            Line("Saturation", a.saturation) { set(a.copy(saturation = it)) }
            Line("Warmth", a.warmth) { set(a.copy(warmth = it)) }
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                for (e in Adjustments.Effect.entries) Pill(e.label, on = a.effect == e) { set(a.copy(effect = e)) }
            }
        }
    }
}

@Composable
fun LayersPanel(editor: Editor, close: () -> Unit) {
    editor.version
    val s = editor.doc.state
    PanelFrame("Layers", null, close) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            @Composable
            fun Act(icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) =
                IconButton(onClick, enabled = enabled) { Icon(painterResource(icon), label) }
            Act(R.drawable.ic_add, "Add layer") { editor.addLayer() }
            Act(R.drawable.ic_library_add, "Duplicate layer") { editor.duplicateLayer() }
            Act(R.drawable.ic_merge, "Merge down", s.active > 0) { editor.mergeDown() }
            Act(R.drawable.ic_arrow_upward, "Move layer up", s.active < s.layers.size - 1) { editor.moveLayer(true) }
            Act(R.drawable.ic_arrow_downward, "Move layer down", s.active > 0) { editor.moveLayer(false) }
            Act(R.drawable.ic_delete, "Delete layer", s.layers.size > 1) { editor.deleteLayer() }
        }
        var opacity by remember(s.activeLayer.id, s.activeLayer.opacity) { mutableFloatStateOf(s.activeLayer.opacity / 255f) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Opacity ${(opacity * 100).roundToInt()}%", Modifier.width(110.dp), style = MaterialTheme.typography.labelLarge)
            Slider(opacity, { opacity = it }, Modifier.weight(1f).height(40.dp).semantics { contentDescription = "Layer opacity" },
                onValueChangeFinished = { editor.setLayerOpacity(editor.doc.state.active, (opacity * 255).roundToInt()) })
        }
        LazyColumn(Modifier.heightIn(max = 220.dp)) {
            itemsIndexed(s.layers.reversed(), key = { _, l -> l.id }) { r, layer ->
                val index = s.layers.size - 1 - r
                val active = index == s.active
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(10.dp))
                        .background(if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
                        .clickable { editor.activateLayer(index) }.padding(start = 8.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    Thumbnail(layer.bitmap, editor.version)
                    Text(layer.name, Modifier.weight(1f), color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface)
                    IconButton({ editor.setLayerVisible(index, !layer.visible) }) {
                        Icon(painterResource(if (layer.visible) R.drawable.ic_visibility else R.drawable.ic_visibility_off), if (layer.visible) "Hide layer" else "Show layer")
                    }
                }
            }
        }
    }
}

@Composable
private fun Thumbnail(bitmap: android.graphics.Bitmap, version: Int) {
    val small = remember(bitmap, version) {
        val k = min(1f, 120f / maxOf(bitmap.width, bitmap.height))
        android.graphics.Bitmap.createScaledBitmap(bitmap, maxOf(1, (bitmap.width * k).toInt()), maxOf(1, (bitmap.height * k).toInt()), true)
            .let { if (it === bitmap) it.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else it }.asImageBitmap()
    }
    Canvas(Modifier.padding(vertical = 4.dp).size(44.dp)) {
        val k = min(size.width / small.width, size.height / small.height)
        val w = (small.width * k).toInt().coerceAtLeast(1)
        val h = (small.height * k).toInt().coerceAtLeast(1)
        val at = IntOffset(((size.width - w) / 2).toInt(), ((size.height - h) / 2).toInt())
        drawRect(Color.White, Offset(at.x.toFloat(), at.y.toFloat()), androidx.compose.ui.geometry.Size(w.toFloat(), h.toFloat()))
        drawImage(small, dstOffset = at, dstSize = IntSize(w, h), filterQuality = FilterQuality.Low)
    }
}

@Composable
fun TextPanel(editor: Editor) {
    val initial = (editor.floating as? FloatingText)?.text ?: ""
    var field by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    PanelFrame("Text", { editor.cancelFloating() }, { if (field.text.isBlank()) editor.cancelFloating() else editor.editingText = false }) {
        OutlinedTextField(
            field, { field = it; editor.changeText(it.text) },
            Modifier.fillMaxWidth().heightIn(max = 120.dp).focusRequester(focus), placeholder = { Text("Type here") },
        )
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) { TextOptions(editor) }
    }
}
// endregion
