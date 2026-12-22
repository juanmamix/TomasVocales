package com.juanmamix.tomasvocales.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.juanmamix.tomasvocales.data.YouTubeRef

object YouTube {
    private val id = Regex("(?:youtu\\.be/|[?&]v=|/embed/|/shorts/|/live/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])")
    fun parse(text: String): String? = id.find(text)?.groupValues?.get(1) ?: text.trim().takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
    fun search(q: String): Uri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))
    fun watch(id: String): Uri = Uri.parse("https://www.youtube.com/watch?v=$id")
}

/** El video oficial como referencia, con el reproductor de YouTube. No se descarga ni se graba nada de ahí. */
@Composable
fun YouTubeScreen(title: String, ref: YouTubeRef?, back: () -> Unit, set: (YouTubeRef?) -> Unit, player: @Composable (String, Modifier) -> Unit = { id, m -> YouTubePlayer(id, m) }) {
    val ctx = LocalContext.current
    var link by remember { mutableStateOf("") }
    fun open(u: Uri) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, u)) } }
    Column(Modifier.fillMaxSize()) {
        Encabezado("Cómo era", back, title)
        if (ref != null) {
            player(ref.videoId, Modifier.fillMaxWidth().aspectRatio(16 / 9f))
            Spacer(Modifier.height(8.dp))
            Opcion("Abrir en YouTube", { open(YouTube.watch(ref.videoId)) }, G.YOUTUBE, "Si el video no permite verse acá")
            Opcion("Cambiar el video", { set(null) }, G.RESTORE)
            T("Es solo para escuchar y ver de referencia. Para cantar encima usá el MIDI, la partitura o un audio tuyo.", Tipo.dato, Modifier.padding(Margen))
        } else {
            T("Buscá el video oficial en YouTube, tocá Compartir y elegí Tomas Vocales. O pegá el link acá.", Tipo.cuerpo, Modifier.padding(horizontal = Margen), Ink.tenue)
            Spacer(Modifier.height(20.dp))
            Campo(link, { link = it }, "Link de YouTube", Modifier.padding(horizontal = Margen))
            if (link.isNotBlank() && YouTube.parse(link) == null) T("Ese link no es de un video de YouTube.", Tipo.dato, Modifier.padding(horizontal = Margen, vertical = 8.dp), Ink.rubrica)
            Spacer(Modifier.height(12.dp))
            Opcion("Buscar «$title» en YouTube", { open(YouTube.search("$title video oficial")) }, G.YOUTUBE)
            Spacer(Modifier.weight(1f))
            Banda("Guardar", { YouTube.parse(link)?.let { set(YouTubeRef(it)) } }, enabled = YouTube.parse(link) != null, glyph = G.CHECK)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubePlayer(videoId: String, modifier: Modifier) {
    val ctx = LocalContext.current
    val web = remember {
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            setBackgroundColor(android.graphics.Color.BLACK)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                // Cualquier link que salga del reproductor se abre afuera.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                    return true
                }
            }
        }
    }
    DisposableEffect(videoId) {
        // YouTube exige que la app se identifique con un Referer: su id como dominio.
        val origin = "https://${ctx.packageName}"
        web.loadDataWithBaseURL(
            origin,
            """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="referrer" content="strict-origin-when-cross-origin">
            <style>html,body{margin:0;height:100%;background:#000}iframe{border:0;width:100%;height:100%}</style>
            <iframe src="https://www.youtube.com/embed/$videoId?playsinline=1&rel=0&origin=$origin" allow="autoplay; encrypted-media; picture-in-picture" referrerpolicy="strict-origin-when-cross-origin"></iframe>""",
            "text/html", "utf-8", null,
        )
        onDispose { web.loadUrl("about:blank") }
    }
    DisposableEffect(Unit) { onDispose { web.destroy() } }
    Box(modifier.background(Ink.hondo)) { AndroidView({ web }, Modifier.fillMaxSize()) }
}
