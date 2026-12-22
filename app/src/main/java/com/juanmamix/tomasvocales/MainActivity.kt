package com.juanmamix.tomasvocales

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import com.juanmamix.tomasvocales.ui.AppNav
import com.juanmamix.tomasvocales.ui.FacistolTheme
import com.juanmamix.tomasvocales.ui.Shared
import com.juanmamix.tomasvocales.ui.YouTube
import com.juanmamix.tomasvocales.ui.incoming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receive(intent)
        setContent {
            FacistolTheme {
                var loading by remember { mutableStateOf(!App.loaded) }
                LaunchedEffect(Unit) {
                    // Una sola vez por proceso: releer del disco en medio de una grabación perdería la toma en curso.
                    if (!App.loaded) withContext(Dispatchers.IO) { App.repo.loadAll(); App.repo.purgeTrash() }
                    App.loaded = true; loading = false
                }
                AppNav(loading)
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); receive(intent) }

    private fun receive(i: Intent?) {
        // «Abrir con» desde las descargas o el navegador.
        if (i?.action == Intent.ACTION_VIEW) { incoming.value = Shared.File(i.data ?: return); return }
        if (i?.action != Intent.ACTION_SEND) return
        val uri = IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
        val yt = i.getStringExtra(Intent.EXTRA_TEXT)?.let { YouTube.parse(it) }
        incoming.value = if (uri != null) Shared.File(uri) else if (yt != null) Shared.Video(yt) else return
    }
}
