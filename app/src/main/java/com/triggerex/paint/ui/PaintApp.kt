package com.triggerex.paint.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.print.PrintHelper
import com.triggerex.paint.Editor
import com.triggerex.paint.Leave
import com.triggerex.paint.R
import com.triggerex.paint.io.ImageIo
import com.triggerex.paint.io.SaveFormat

/** The system "save to" screen, with the file type decided at launch. */
private class CreateFile : ActivityResultContract<SaveFormat, Uri?>() {
    var name = ""
    override fun createIntent(context: Context, input: SaveFormat) = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType(input.mime)
        .putExtra(Intent.EXTRA_TITLE, "$name.${input.extension}")

    override fun parseResult(resultCode: Int, intent: Intent?) = intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
}

/** Dialogs and panels, at most one of which is open. */
enum class Panel { NONE, NEW, SAVE_AS, RESIZE, PROPERTIES, LAYERS, COLOR }

/** Commands that need another app or a dialog, for use by menus. */
class Actions(
    val takePhoto: () -> Unit,
    val pastePhoto: () -> Unit,
    val openPicture: () -> Unit,
    val openFile: () -> Unit,
    val pasteFrom: () -> Unit,
    val new: () -> Unit,
    val save: () -> Unit,
    val share: () -> Unit,
    val print: () -> Unit,
    val fullscreen: () -> Unit,
    val show: (Panel) -> Unit,
)

@Composable
fun PaintApp(editor: Editor, incoming: Uri?, incomingHandled: () -> Unit) {
    val activity = LocalActivity.current!!
    var panel by rememberSaveable { mutableStateOf(Panel.NONE) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var pastingPhoto by rememberSaveable { mutableStateOf(false) }
    var saveFormat by rememberSaveable { mutableStateOf(SaveFormat.PNG) }

    val openImage = rememberLauncherForActivityResult(PickVisualMedia()) { it?.let(editor::open) }
    val pasteImage = rememberLauncherForActivityResult(PickVisualMedia()) { it?.let(editor::pasteFrom) }
    val openDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(editor::open) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) editor.cameraResult(pastingPhoto)
    }
    val createContract = remember { CreateFile() }
    val createFile = rememberLauncherForActivityResult(createContract) { uri ->
        if (uri != null) editor.saveAs(uri, saveFormat) else editor.stay()
    }

    fun launch(what: String, block: () -> Unit) = try {
        block()
    } catch (_: ActivityNotFoundException) {
        editor.message = "No $what app was found on this device"
    }
    fun startCamera(paste: Boolean) {
        pastingPhoto = paste
        ImageIo.cameraFile(activity).delete()
        launch("camera") { camera.launch(ImageIo.cameraUri(activity)) }
    }
    fun askWhere(format: SaveFormat) {
        saveFormat = format
        createContract.name = editor.suggestedName()
        launch("file") { createFile.launch(format) }
    }
    val images = PickVisualMediaRequest(PickVisualMedia.ImageOnly)

    val actions = Actions(
        takePhoto = { editor.leave(Leave.TAKE_PHOTO) },
        pastePhoto = { startCamera(true) },
        openPicture = { editor.leave(Leave.OPEN_PICTURE) },
        openFile = { editor.leave(Leave.OPEN_FILE) },
        pasteFrom = { launch("photo") { pasteImage.launch(images) } },
        new = { editor.leave(Leave.NEW) },
        save = { editor.save({ askWhere(editor.saveFormat) }) },
        share = {
            editor.share { uri, mime ->
                val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(null, uri)
                launch("sharing") { activity.startActivity(Intent.createChooser(send, null)) }
            }
        },
        print = {
            editor.print { bitmap ->
                PrintHelper(activity).apply { scaleMode = PrintHelper.SCALE_MODE_FIT }.printBitmap(editor.suggestedName(), bitmap)
            }
        },
        fullscreen = { fullscreen = true },
        show = { panel = it },
    )

    LaunchedEffect(incoming, editor.ready) {
        if (incoming != null && editor.ready) {
            incomingHandled()
            editor.leave(Leave.OPEN_URI, incoming)
        }
    }
    LaunchedEffect(editor.leaving) {
        val request = editor.leaving ?: return@LaunchedEffect
        editor.leaveHandled()
        when (request.action) {
            Leave.NEW -> panel = Panel.NEW
            Leave.TAKE_PHOTO -> startCamera(false)
            Leave.OPEN_PICTURE -> launch("photo") { openImage.launch(images) }
            Leave.OPEN_FILE -> launch("file") { openDocument.launch(arrayOf("*/*")) }
            Leave.OPEN_URI -> request.uri?.let(editor::open)
        }
    }
    LaunchedEffect(fullscreen) {
        WindowCompat.getInsetsController(activity.window, activity.window.decorView).run {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (fullscreen) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(editor.message) {
        editor.message?.let { snackbar.showSnackbar(it); editor.message = null }
    }

    editor.version // Selection state is not observable by itself.
    BackHandler(fullscreen) { fullscreen = false }
    BackHandler(panel != Panel.NONE) { panel = Panel.NONE }
    BackHandler(editor.floating != null || editor.marquee != null) { editor.settle() }
    BackHandler(editor.adjusting != null) { editor.finishAdjusting(false) }

    @Composable
    fun CanvasArea(modifier: Modifier) = Box(modifier.clipToBounds()) {
        val workspace = MaterialTheme.colorScheme.surfaceDim.toArgb()
        val accent = MaterialTheme.colorScheme.primary.toArgb()
        AndroidView(
            factory = { CanvasView(it, editor) },
            update = { it.workspaceColor = workspace; it.accentColor = accent },
            modifier = Modifier.fillMaxSize(),
        )
        if (fullscreen) FilledTonalIconButton({ fullscreen = false }, Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp)) {
            Icon(painterResource(R.drawable.ic_fullscreen_exit), "Leave full screen")
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    Box(Modifier.fillMaxSize()) {
        if (fullscreen) CanvasArea(Modifier.fillMaxSize()) else Surface(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.safeDrawingPadding().imePadding()) {
                val wide = maxWidth > maxHeight && maxWidth >= 480.dp
                val lower: @Composable () -> Unit = {
                    when {
                        editor.editingText -> TextPanel(editor)
                        editor.adjusting != null -> AdjustPanel(editor)
                        panel == Panel.LAYERS -> LayersPanel(editor) { panel = Panel.NONE }
                        else -> OptionsBar(editor)
                    }
                }
                Column(Modifier.fillMaxSize()) {
                    // Other commands wait until the adjustment is applied or cancelled.
                    if (editor.adjusting == null) TopBar(editor, actions)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    if (wide) Row(Modifier.weight(1f)) {
                        if (editor.adjusting == null) ToolStrip(editor, vertical = true)
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            CanvasArea(Modifier.weight(1f).fillMaxWidth())
                            lower()
                        }
                        PaletteStrip(editor, vertical = true) { panel = Panel.COLOR }
                    } else {
                        CanvasArea(Modifier.weight(1f).fillMaxWidth())
                        if (editor.showStatus) StatusBar(editor)
                        lower()
                        if (!editor.editingText && editor.adjusting == null && panel != Panel.LAYERS) {
                            PaletteStrip(editor, vertical = false) { panel = Panel.COLOR }
                            ToolStrip(editor, vertical = false)
                        }
                    }
                }
            }
        }
        if (editor.busy) Box(
            Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
            contentAlignment = Alignment.Center,
        ) {
            Surface(shape = MaterialTheme.shapes.large, shadowElevation = 6.dp) {
                CircularProgressIndicator(Modifier.padding(20.dp).size(32.dp))
            }
        }
    }

    val close = { panel = Panel.NONE }
    when (panel) {
        Panel.NEW -> NewDialog(editor, close)
        Panel.SAVE_AS -> SaveAsDialog(editor.saveFormat, { close(); askWhere(it) }, close)
        Panel.RESIZE -> ResizeDialog(editor, close)
        Panel.PROPERTIES -> PropertiesDialog(editor, close)
        Panel.COLOR -> ColorDialog(editor, close)
        else -> {}
    }
    if (editor.showWelcome && panel == Panel.NONE) WelcomeDialog(editor, actions)
    if (editor.askingToLeave != null) UnsavedDialog(
        save = { editor.answerLeave(true) { askWhere(editor.saveFormat) } },
        discard = { editor.answerLeave(false) {} },
        cancel = editor::stay,
    )
}
