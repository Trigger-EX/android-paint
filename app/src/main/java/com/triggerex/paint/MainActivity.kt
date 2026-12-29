package com.triggerex.paint

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import com.triggerex.paint.ui.PaintApp
import com.triggerex.paint.ui.PaintTheme

class MainActivity : ComponentActivity() {
    private val editor: Editor by viewModels()
    /** A picture another app asked us to edit. */
    private var incoming by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) incoming = pictureIn(intent)
        setContent {
            PaintTheme {
                PaintApp(editor, incoming) { incoming = null }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pictureIn(intent)?.let { incoming = it }
    }

    override fun onStop() {
        super.onStop()
        editor.autosave()
    }

    private fun pictureIn(intent: Intent): Uri? = when (intent.action) {
        Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data
        else -> null
    }
}
