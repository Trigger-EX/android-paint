package com.triggerex.paint.ui

import android.text.Layout
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.triggerex.paint.Editor
import com.triggerex.paint.R
import com.triggerex.paint.Tool
import com.triggerex.paint.engine.BrushType
import com.triggerex.paint.engine.FloatingBitmap
import com.triggerex.paint.engine.FloatingPoints
import com.triggerex.paint.engine.FloatingText
import com.triggerex.paint.engine.PaintStyle
import com.triggerex.paint.engine.ShapeKind
import com.triggerex.paint.engine.Shapes
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

// region Menus

private class MenuScope(val close: () -> Unit)

@Composable
private fun MenuScope.Item(label: String, icon: Int? = null, enabled: Boolean = true, checked: Boolean = false, onClick: () -> Unit) =
    DropdownMenuItem(
        text = { Text(label) },
        onClick = { close(); onClick() },
        enabled = enabled,
        leadingIcon = icon?.let { { Icon(painterResource(it), null) } },
        trailingIcon = if (checked) { { Icon(painterResource(R.drawable.ic_check), "On") } } else null,
    )

@Composable
private fun RowScope.MenuButton(icon: Int, label: String, content: @Composable MenuScope.() -> Unit) = Box(Modifier.weight(1f), Alignment.Center) {
    var open by remember { mutableStateOf(false) }
    IconButton({ open = true }) { Icon(painterResource(icon), label) }
    DropdownMenu(open, { open = false }) { MenuScope { open = false }.content() }
}

@Composable
private fun RowScope.BarButton(icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) = Box(Modifier.weight(1f), Alignment.Center) {
    IconButton(onClick, enabled = enabled) { Icon(painterResource(icon), label) }
}

@Composable
fun TopBar(editor: Editor, actions: Actions) {
    editor.version
    Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        MenuButton(R.drawable.ic_menu, "File") {
            Item("New", R.drawable.ic_note_add, onClick = actions.new)
            Item("Take photo", R.drawable.ic_photo_camera, onClick = actions.takePhoto)
            Item("Open picture", R.drawable.ic_image, onClick = actions.openPicture)
            Item("Open file or project", R.drawable.ic_folder_open, onClick = actions.openFile)
            HorizontalDivider()
            Item("Save", R.drawable.ic_save, onClick = actions.save)
            Item("Save as", R.drawable.ic_save) { actions.show(Panel.SAVE_AS) }
            HorizontalDivider()
            Item("Share", R.drawable.ic_share, onClick = actions.share)
            Item("Print", R.drawable.ic_print, onClick = actions.print)
            Item("Set as wallpaper", R.drawable.ic_wallpaper) { editor.setWallpaper() }
            Item("Image properties", R.drawable.ic_info) { actions.show(Panel.PROPERTIES) }
        }
        BarButton(R.drawable.ic_photo_camera, "Take photo", onClick = actions.takePhoto)
        BarButton(R.drawable.ic_save, "Save", onClick = actions.save)
        BarButton(R.drawable.ic_undo, "Undo", editor.canUndo) { editor.undo() }
        BarButton(R.drawable.ic_redo, "Redo", editor.canRedo) { editor.redo() }
        MenuButton(R.drawable.ic_content_paste, "Edit") {
            val any = editor.floating != null || editor.marquee != null
            Item("Cut", R.drawable.ic_content_cut, any) { editor.copy(cut = true) }
            Item(if (any) "Copy" else "Copy whole picture", R.drawable.ic_content_copy) { editor.copy() }
            Item("Paste", R.drawable.ic_content_paste) { editor.paste() }
            Item("Paste from gallery", R.drawable.ic_add_photo_alternate, onClick = actions.pasteFrom)
            Item("Paste from camera", R.drawable.ic_photo_camera, onClick = actions.pastePhoto)
            HorizontalDivider()
            Item("Select all", R.drawable.ic_select_all) { editor.selectAll() }
            Item("Invert selection", R.drawable.ic_deselect) { editor.invertSelection() }
            Item("Delete selection", R.drawable.ic_delete, any) { editor.deleteSelection() }
        }
        MenuButton(R.drawable.ic_tune, "Image") {
            Item("Crop to selection", R.drawable.ic_crop, editor.hasSelection) { editor.crop() }
            Item("Resize and skew", R.drawable.ic_photo_size_select_large) { actions.show(Panel.RESIZE) }
            Item("Rotate left 90°", R.drawable.ic_rotate_left) { editor.rotate(-90) }
            Item("Rotate right 90°", R.drawable.ic_rotate_right) { editor.rotate(90) }
            Item("Rotate 180°", R.drawable.ic_rotate_right) { editor.rotate(180) }
            Item("Flip horizontal", R.drawable.ic_flip) { editor.flip(true) }
            Item("Flip vertical", R.drawable.ic_swap_vert) { editor.flip(false) }
            HorizontalDivider()
            Item("Adjust photo", R.drawable.ic_tune) { editor.startAdjusting() }
            Item("Invert colours", R.drawable.ic_invert_colors) { editor.invertColors() }
            Item("Black and white", R.drawable.ic_image) { editor.blackAndWhite() }
            Item("Clear picture", R.drawable.ic_delete) { editor.clearImage() }
        }
        BarButton(R.drawable.ic_layers, "Layers") { actions.show(Panel.LAYERS) }
        MenuButton(R.drawable.ic_more_vert, "View") {
            Item("Zoom in", R.drawable.ic_zoom_in) { editor.viewport?.zoomBy(2f) }
            Item("Zoom out", R.drawable.ic_zoom_out) { editor.viewport?.zoomBy(.5f) }
            Item("Actual size (100%)", R.drawable.ic_crop_free) { editor.viewport?.actualSize() }
            Item("Fit to screen", R.drawable.ic_fit_screen) { editor.viewport?.fit() }
            Item("Full screen", R.drawable.ic_fullscreen, onClick = actions.fullscreen)
            HorizontalDivider()
            Item("Rulers", R.drawable.ic_straighten, checked = editor.showRulers) { editor.toggleRulers() }
            Item("Gridlines", R.drawable.ic_grid_on, checked = editor.showGrid) { editor.toggleGrid() }
            Item("Status bar", R.drawable.ic_info, checked = editor.showStatus) { editor.showStatus = !editor.showStatus }
        }
    }
}
// endregion

// region Tool strip

private val toolButtons = listOf(
    Tool.SELECT, Tool.PENCIL, Tool.BRUSH, Tool.ERASER, Tool.FILL, Tool.PICKER, Tool.TEXT, Tool.SHAPE, Tool.ZOOM,
)

@Composable
fun ToolStrip(editor: Editor, vertical: Boolean) {
    val buttons: @Composable (Modifier) -> Unit = { m ->
        for (t in toolButtons) {
            // Free-form select and Move view live in the options of their sibling.
            val on = editor.tool == t || t == Tool.SELECT && editor.tool == Tool.FREE_SELECT || t == Tool.ZOOM && editor.tool == Tool.PAN
            Box(m.padding(2.dp).size(44.dp), Alignment.Center) { ToolButton(t.icon, t.label, on) { if (!on) editor.chooseTool(t) } }
        }
    }
    if (vertical) Column(Modifier.fillMaxHeight().width(52.dp).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { buttons(Modifier) }
    else Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) { buttons(Modifier.weight(1f)) }
}

@Composable
private fun ToolButton(icon: Int, label: String, selected: Boolean, onClick: () -> Unit) = Box(
    Modifier.size(width = 40.dp, height = 40.dp).clip(RoundedCornerShape(10.dp))
        .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
        .selectable(selected, role = Role.Tab, onClick = onClick),
    Alignment.Center,
) {
    Icon(painterResource(icon), label, tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
}
// endregion

// region Options for the current tool

@Composable
fun OptionsBar(editor: Editor) {
    editor.version
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
            ) { ToolOptions(editor) }
            if (editor.floating != null) {
                IconButton({ editor.cancelFloating() }) { Icon(painterResource(R.drawable.ic_close), "Cancel") }
                IconButton({ editor.settle() }) { Icon(painterResource(R.drawable.ic_check), "Apply", tint = MaterialTheme.colorScheme.primary) }
            }
        }
    }
}

@Composable
private fun ToolOptions(editor: Editor) {
    // Compose skips this function while `editor` is the same object, so it has to watch for changes itself.
    editor.version
    when (editor.tool) {
        Tool.SELECT, Tool.FREE_SELECT -> {
            Toggle(Tool.SELECT.icon, "Rectangle selection", editor.tool == Tool.SELECT) { editor.chooseTool(Tool.SELECT) }
            Toggle(Tool.FREE_SELECT.icon, "Free-form selection", editor.tool == Tool.FREE_SELECT) { editor.chooseTool(Tool.FREE_SELECT) }
            if (editor.hasSelection) {
                Pill("Crop", R.drawable.ic_crop) { editor.crop() }
                Pill("Stamp copy", R.drawable.ic_approval) { editor.stamp() }
                Pill("Delete", R.drawable.ic_delete) { editor.deleteSelection() }
                Aspect(editor)
            } else Pill("Select all", R.drawable.ic_select_all) { editor.selectAll() }
            Pill("Transparent", R.drawable.ic_visibility_off, editor.transparentSelection) { editor.toggleTransparentSelection() }
        }
        Tool.PENCIL -> SizeSlider(editor)
        Tool.BRUSH -> {
            Choice(editor.brush.label, BrushType.menu, { it.label }) { editor.brush = it }
            SizeSlider(editor)
            LabeledSlider("Opacity", "${(editor.opacity / 2.55f).roundToInt()}%", editor.opacity / 255f) { editor.opacity = (it * 255).roundToInt().coerceAtLeast(5) }
        }
        Tool.ERASER -> SizeSlider(editor)
        Tool.FILL -> {
            LabeledSlider("Tolerance", "${(editor.tolerance / 2.55f).roundToInt()}%", editor.tolerance / 255f) { editor.tolerance = (it * 255).roundToInt() }
            Hint("Raise it to fill uneven areas of a photo")
        }
        Tool.PICKER -> Hint("Touch the picture to pick up a colour")
        Tool.TEXT -> {
            if (editor.floating is FloatingText) Pill("Edit text", R.drawable.ic_edit) { editor.editingText = true }
            else Hint("Tap where the text should go")
            TextOptions(editor)
        }
        Tool.SHAPE -> {
            ShapeChoice(editor)
            Choice("Outline: ${editor.outline.label}", PaintStyle.entries, { it.label }, editor::changeOutline)
            Choice("Fill: ${editor.fill.label}", PaintStyle.entries, { it.label }, editor::changeFill)
            SizeSlider(editor)
            Aspect(editor)
            if ((editor.floating as? FloatingPoints)?.kind == ShapeKind.POLYGON) Hint("Tap to add corners")
        }
        Tool.PAN, Tool.ZOOM -> {
            Toggle(Tool.ZOOM.icon, "Magnifier", editor.tool == Tool.ZOOM) { editor.chooseTool(Tool.ZOOM) }
            Toggle(Tool.PAN.icon, "Move view", editor.tool == Tool.PAN) { editor.chooseTool(Tool.PAN) }
            Pill("Zoom out", R.drawable.ic_zoom_out) { editor.viewport?.zoomBy(.5f) }
            Pill("Fit", R.drawable.ic_fit_screen) { editor.viewport?.fit() }
            Pill("100%", R.drawable.ic_crop_free) { editor.viewport?.actualSize() }
        }
    }
    if (editor.floating is FloatingBitmap && !editor.tool.selects) Aspect(editor)
}

@Composable
private fun Aspect(editor: Editor) =
    Pill("Keep proportions", if (editor.lockAspect) R.drawable.ic_lock else R.drawable.ic_lock_open, editor.lockAspect) { editor.lockAspect = !editor.lockAspect }

private val fonts = listOf(
    "sans-serif" to "Sans", "serif" to "Serif", "monospace" to "Monospace", "sans-serif-condensed" to "Condensed",
    "sans-serif-black" to "Black", "casual" to "Casual", "cursive" to "Cursive", "sans-serif-smallcaps" to "Small caps",
)

@Composable
fun TextOptions(editor: Editor) {
    val s = editor.textStyle
    Choice(fonts.find { it.first == s.family }?.second ?: "Font", fonts, { it.second }) { editor.changeTextStyle(s.copy(family = it.first)) }
    val big = max(editor.doc.state.width, editor.doc.state.height) / 3f
    LabeledSlider("Size", "${s.size.roundToInt()}", sqrt((s.size - 6).coerceAtLeast(0f) / big).coerceAtMost(1f)) {
        editor.changeTextStyle(s.copy(size = 6 + it.pow(2) * big))
    }
    Toggle(R.drawable.ic_format_bold, "Bold", s.bold) { editor.changeTextStyle(s.copy(bold = !s.bold)) }
    Toggle(R.drawable.ic_format_italic, "Italic", s.italic) { editor.changeTextStyle(s.copy(italic = !s.italic)) }
    Toggle(R.drawable.ic_format_underlined, "Underline", s.underline) { editor.changeTextStyle(s.copy(underline = !s.underline)) }
    Toggle(R.drawable.ic_strikethrough_s, "Strikethrough", s.strike) { editor.changeTextStyle(s.copy(strike = !s.strike)) }
    Toggle(R.drawable.ic_format_align_left, "Align left", s.align == Layout.Alignment.ALIGN_NORMAL) { editor.changeTextStyle(s.copy(align = Layout.Alignment.ALIGN_NORMAL)) }
    Toggle(R.drawable.ic_format_align_center, "Align centre", s.align == Layout.Alignment.ALIGN_CENTER) { editor.changeTextStyle(s.copy(align = Layout.Alignment.ALIGN_CENTER)) }
    Toggle(R.drawable.ic_format_align_right, "Align right", s.align == Layout.Alignment.ALIGN_OPPOSITE) { editor.changeTextStyle(s.copy(align = Layout.Alignment.ALIGN_OPPOSITE)) }
    Pill("Background", R.drawable.ic_format_color_fill, s.opaque) { editor.changeTextStyle(s.copy(opaque = !s.opaque)) }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)

@Composable
private fun Toggle(icon: Int, label: String, on: Boolean, onClick: () -> Unit) = ToolButton(icon, label, on, onClick)

@Composable
fun Pill(label: String, icon: Int? = null, on: Boolean = false, onClick: () -> Unit) = Surface(
    onClick = onClick, shape = RoundedCornerShape(10.dp),
    color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
) {
    Row(Modifier.height(36.dp).padding(horizontal = 10.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(18.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun <T> Choice(label: String, items: List<T>, name: (T) -> String, onPick: (T) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    Surface(onClick = { open = true }, shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.height(36.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(20.dp))
        }
    }
    DropdownMenu(open, { open = false }) {
        for (i in items) DropdownMenuItem({ Text(name(i)) }, { open = false; onPick(i) })
    }
}

@Composable
private fun ShapeChoice(editor: Editor) = Box {
    var open by remember { mutableStateOf(false) }
    Surface(onClick = { open = true }, shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.height(36.dp).padding(start = 8.dp, end = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            ShapeIcon(editor.shape)
            Text(editor.shape.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(20.dp))
        }
    }
    DropdownMenu(open, { open = false }) {
        for (row in ShapeKind.entries.chunked(5)) Row(Modifier.padding(horizontal = 8.dp)) {
            for (s in row) Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (s == editor.shape) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                    .clickable { open = false; editor.chooseShape(s) }
                    .semantics { contentDescription = s.label },
                Alignment.Center,
            ) { ShapeIcon(s) }
        }
    }
}

@Composable
private fun ShapeIcon(kind: ShapeKind) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val path = when (kind) {
            ShapeKind.LINE -> android.graphics.Path().apply { moveTo(0f, 0f); lineTo(w, w) }
            ShapeKind.CURVE -> android.graphics.Path().apply { moveTo(0f, w); cubicTo(w * .2f, -w * .6f, w * .7f, w * 1.5f, w, 0f) }
            ShapeKind.POLYGON -> android.graphics.Path().apply {
                moveTo(w * .1f, 0f); lineTo(w, w * .3f); lineTo(w * .6f, w * .5f); lineTo(w * .9f, w); lineTo(0f, w * .8f); close()
            }
            else -> Shapes.path(kind, android.graphics.RectF(0f, 0f, w, w))
        }
        drawPath(path.asComposePath(), color, style = Stroke(1.6.dp.toPx()))
    }
}

@Composable
private fun SizeSlider(editor: Editor) {
    val top = max(100f, max(editor.doc.state.width, editor.doc.state.height) / 8f)
    // Quadratic, so small sizes can be set precisely.
    LabeledSlider("Size", "${editor.size.roundToInt()} px", sqrt((editor.size - 1) / (top - 1)).coerceIn(0f, 1f)) {
        editor.changeSize((1 + it.pow(2) * (top - 1)).roundToInt().toFloat())
    }
}

@Composable
private fun LabeledSlider(label: String, value: String, position: Float, onChange: (Float) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(62.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
        Slider(position, onChange, Modifier.width(130.dp).semantics { contentDescription = label })
    }
// endregion

// region Palette

private val palette = listOf(
    0xFF000000, 0xFFFFFFFF, 0xFF7F7F7F, 0xFFC3C3C3, 0xFF880015, 0xFFB97A57, 0xFFED1C24, 0xFFFFAEC9, 0xFFFF7F27, 0xFFFFC90E,
    0xFFFFF200, 0xFFEFE4B0, 0xFF22B14C, 0xFFB5E61D, 0xFF00A2E8, 0xFF99D9EA, 0xFF3F48CC, 0xFF7092BE, 0xFFA349A4, 0xFFC8BFE7,
    0xFFF2C9A5, 0xFFD99E6F, 0xFF8D5524, 0xFF4A2C17,
).map { it.toInt() }

/** Which of the two colours the palette and the colour dialog change. */
private val firstActive = mutableStateOf(true)
val customColors = mutableStateOf(listOf<Int>())

val editingFirstColor get() = firstActive.value

@Composable
fun PaletteStrip(editor: Editor, vertical: Boolean, editColor: () -> Unit) {
    val colors = customColors.value + palette
    val pick: (Int) -> Unit = { editor.changeColor(firstActive.value, it) }
    val slots: @Composable () -> Unit = {
        Box(Modifier.size(52.dp, 44.dp)) {
            ColorSlot("Colour 2", editor.color2, !firstActive.value, Modifier.align(Alignment.BottomEnd)) { if (firstActive.value) firstActive.value = false else editColor() }
            ColorSlot("Colour 1", editor.color1, firstActive.value, Modifier.align(Alignment.TopStart)) { if (firstActive.value) editColor() else firstActive.value = true }
        }
        IconButton({ editor.swapColors() }, Modifier.size(36.dp)) { Icon(painterResource(R.drawable.ic_swap_horiz), "Swap colours", Modifier.size(20.dp)) }
    }
    if (vertical) Column(Modifier.fillMaxHeight().width(60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        slots()
        IconButton(editColor, Modifier.size(36.dp)) { Icon(painterResource(R.drawable.ic_palette), "Edit colours") }
        LazyColumn(Modifier.weight(1f)) { items(colors) { Swatch(it, pick) } }
    } else Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        slots()
        LazyRow(Modifier.weight(1f)) { items(colors) { Swatch(it, pick) } }
        IconButton(editColor) { Icon(painterResource(R.drawable.ic_palette), "Edit colours") }
    }
}

@Composable
private fun ColorSlot(label: String, color: Int, active: Boolean, modifier: Modifier, onClick: () -> Unit) = Box(
    modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(Color(color))
        .border(if (active) 3.dp else 1.dp, if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
        .selectable(active, role = Role.RadioButton, onClick = onClick)
        .semantics { contentDescription = label }
)

@Composable
private fun Swatch(color: Int, onPick: (Int) -> Unit) = Box(
    Modifier.size(38.dp).clickable { onPick(color) }.semantics { contentDescription = "Colour #%06X".format(color and 0xFFFFFF) },
    Alignment.Center,
) {
    Box(Modifier.size(28.dp).clip(CircleShape).background(Color(color)).border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .5f), CircleShape))
}
// endregion

@Composable
fun StatusBar(editor: Editor) {
    editor.version
    val s = editor.doc.state
    val sel = (editor.floating as? com.triggerex.paint.engine.Box) ?: editor.marquee?.box
    Row(
        Modifier.fillMaxWidth().height(22.dp).padding(horizontal = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        val parts = listOf(
            editor.pointer?.let { "${it.first}, ${it.second}" } ?: "",
            sel?.let { "Selected ${it.w.roundToInt()} × ${it.h.roundToInt()}" } ?: "",
            "${s.width} × ${s.height} px",
            "${max(1, (editor.zoom * 100).roundToInt())}%",
        )
        for (p in parts) Text(p, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
