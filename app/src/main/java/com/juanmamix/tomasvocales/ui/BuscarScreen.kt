package com.juanmamix.tomasvocales.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.juanmamix.tomasvocales.net.BuscadorDeLetras.Letra
import com.juanmamix.tomasvocales.net.Descarga

/** Una página donde buscar. La app no aloja nada ni elige por la persona: arma la búsqueda y la abre. */
class Pagina(val name: String, val detail: String, val url: (String) -> String)

/** Solo para las pruebas: abre esta página en lugar de la real. */
@androidx.annotation.VisibleForTesting var paginaDePrueba: String? = null

private fun google(q: String) = "https://www.google.com/search?q=" + Uri.encode(q)

val PAGINAS_NOTAS = listOf(
    Pagina("BitMidi", "Miles de MIDI de canciones famosas, sin cuenta. Los nombres suelen estar en inglés") { "https://bitmidi.com/search?q=" + Uri.encode(it) },
    Pagina("MuseScore", "Arreglos para coro hechos por la gente. Para bajar pide cuenta, y algunos son pagos") { "https://musescore.com/sheetmusic?text=" + Uri.encode("$it choir") },
    Pagina("CPDL", "Biblioteca coral de dominio público: clásica, sacra y tradicional, con todas las voces") { "https://www.cpdl.org/wiki/index.php?search=" + Uri.encode(it) },
    Pagina("Buscar un MIDI en Google", "Si no aparece en las otras") { google("$it midi download") },
)
val PAGINAS_AUDIO = listOf(
    Pagina("Pistas separadas", "Busca «multitrack» y «stems» en Google") { google("$it multitrack stems") },
    Pagina("Base instrumental", "Busca la versión karaoke en Google") { google("$it karaoke instrumental") },
)

sealed interface EstadoLetras {
    data object Nada : EstadoLetras; data object Buscando : EstadoLetras
    data class Listo(val list: List<Letra>) : EstadoLetras; data class Falla(val message: String) : EstadoLetras
}

/** Buscar notas, audio o letra en internet. Con [lyricsOnly], solo la letra (de una canción que ya existe). */
@Composable
fun BuscarScreen(initial: String, lyricsOnly: Boolean, lyrics: EstadoLetras, hasNotes: Boolean, back: () -> Unit, go: (String) -> Unit, searchLyrics: (String) -> Unit, useLyrics: (Letra, Boolean) -> Unit) {
    var q by rememberSaveable { mutableStateOf(initial) }
    var pick by remember { mutableStateOf<Letra?>(null) }
    val ok = q.isNotBlank()
    var falta by remember { mutableStateOf(false) }
    fun con(f: () -> Unit) { if (ok) f() else falta = true }
    Column(if (lyricsOnly) Modifier.fillMaxSize() else Modifier.fillMaxSize().sobreLaBarra()) {
        Encabezado(if (lyricsOnly) "Buscar la letra" else "Buscar en internet", back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Campo(q, { q = it }, if (lyricsOnly) "Canción y artista" else "¿Qué canción? Mejor con el artista", Modifier.padding(horizontal = Margen))
            if (falta && !ok) T("Escribí primero el nombre de la canción.", Tipo.dato, Modifier.padding(horizontal = Margen, vertical = 8.dp), Ink.rubrica)
            if (!lyricsOnly) {
                Seccion("Las notas: MIDI o partitura")
                for (p in PAGINAS_NOTAS) Opcion(p.name, { con { go(p.url(q.trim())) } }, detail = p.detail)
                Seccion("El audio")
                for (p in PAGINAS_AUDIO) Opcion(p.name, { con { go(p.url(q.trim())) } }, detail = p.detail)
                T("Cuando toques un archivo para bajarlo, entra derecho a la app. Las canciones famosas suelen tener derechos de autor: lo que bajes es para tu uso.", Tipo.dato, Modifier.padding(Margen))
            } else {
                Spacer(Modifier.height(12.dp))
                when (lyrics) {
                    is EstadoLetras.Buscando -> T("Buscando…", Tipo.cuerpo, Modifier.padding(Margen), Ink.tenue)
                    is EstadoLetras.Falla -> T(lyrics.message, Tipo.cuerpo, Modifier.padding(Margen), Ink.rubrica)
                    is EstadoLetras.Listo -> if (lyrics.list.isEmpty()) T("No encontré esa letra. Probá con el título exacto, o buscala en Google y pegala.", Tipo.cuerpo, Modifier.padding(Margen), Ink.tenue)
                    else for (l in lyrics.list) Opcion(l.trackName ?: "Sin título", { pick = l }, detail = listOfNotNull(l.artistName, l.duration?.let { reloj((it * 1000).toLong()) }, if (l.synced != null) "con tiempos" else null).joinToString(" · "))
                    EstadoLetras.Nada -> T("La busco en LRCLIB, una colección abierta de letras. Solo se le manda lo que escribas acá.", Tipo.cuerpo, Modifier.padding(Margen), Ink.tenue)
                }
                Opcion("Buscarla en Google", { con { go(google("$q letra")) } }, detail = "Para copiarla y después usar «Pegar la letra»")
            }
            Spacer(Modifier.height(16.dp))
        }
        if (lyricsOnly) Banda("Buscar", { searchLyrics(q) }, enabled = ok && lyrics != EstadoLetras.Buscando)
    }
    pick?.let { l ->
        Hoja({ pick = null }, l.trackName ?: "La letra") {
            T(l.plain.orEmpty().lines().filter { it.isNotBlank() }.take(4).joinToString("\n"), Tipo.cuerpo, Modifier.padding(horizontal = Margen), Ink.tenue)
            Spacer(Modifier.height(12.dp))
            if (hasNotes) Opcion("Repartirla en las notas", { pick = null; useLyrics(l, false) }, G.CHECK, "Sílaba por sílaba, siguiendo la melodía de cada voz")
            if (l.synced != null) Opcion("Usar los tiempos del disco", { pick = null; useLyrics(l, true) }, G.CHECK, "Renglón por renglón. Coincide si tu audio o tu MIDI van al ritmo del original")
            if (!hasNotes && l.synced == null) Opcion("Usar esta letra", { pick = null; useLyrics(l, false) }, G.CHECK)
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** Navegador mínimo. Lo que se baja no va a la carpeta de descargas: vuelve por [download]. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun NavegadorScreen(url: String, busy: String?, error: String?, close: () -> Unit, download: (url: String, agent: String?, cookie: String?, referer: String?, disposition: String?) -> Unit) {
    val ctx = LocalContext.current
    var host by remember { mutableStateOf(Uri.parse(url).host.orEmpty()) }
    val get by rememberUpdatedState(download)
    val web = remember {
        WebView(ctx).apply {
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true
            settings.useWideViewPort = true; settings.loadWithOverviewMode = true; settings.builtInZoomControls = true; settings.displayZoomControls = false
            settings.allowFileAccess = false; settings.allowContentAccess = false
            // Sin ventanas nuevas: los avisos que se abren solos no van a ningún lado.
            settings.setSupportMultipleWindows(false); settings.javaScriptCanOpenWindowsAutomatically = false
            webChromeClient = WebChromeClient()
            fun bajar(u: String, disposition: String?) = get(u, settings.userAgentString, CookieManager.getInstance().getCookie(u), this.url, disposition)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url.toString()
                    if (!request.isForMainFrame) return false
                    if (request.url.scheme != "https" && request.url.host != "127.0.0.1") {
                        // http pasa a https; market:, intent: y demás no salen de acá.
                        if (request.url.scheme == "http") view.loadUrl(request.url.buildUpon().scheme("https").build().toString())
                        return true
                    }
                    if (Descarga.esMusica(u)) { bajar(u, null); return true }
                    return false
                }
                override fun doUpdateVisitedHistory(view: WebView, u: String?, reload: Boolean) { host = Uri.parse(u.orEmpty()).host ?: host }
            }
            setDownloadListener { u, _, disposition, _, _ -> bajar(u, disposition) }
            loadUrl(url)
        }
    }
    BackHandler { if (web.canGoBack()) web.goBack() else close() }
    DisposableEffect(Unit) { onDispose { web.stopLoading(); web.destroy() } }
    Column(Modifier.fillMaxSize().background(Ink.fondo).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(G.CLOSE, "Cerrar", close)
            T(host.removePrefix("www."), Tipo.fila, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 1)
            Tecla("En el navegador", { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web.url ?: url))) } })
        }
        AndroidView({ web }, Modifier.weight(1f).fillMaxWidth())
        Column(Modifier.fillMaxWidth().background(Ink.superficie).sobreLaBarra()) {
            T(busy ?: error ?: "Tocá el botón de descarga de la página: el archivo entra solo. Si lo bajás en otro navegador, abrilo o compartilo con Tomas Vocales.", Tipo.dato, Modifier.padding(horizontal = Margen, vertical = 10.dp), if (busy == null && error != null) Ink.rubrica else Ink.texto)
        }
    }
}
