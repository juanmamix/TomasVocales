package com.juanmamix.tomasvocales.ui

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.music.CatalogEntry

/** Qué tenés: tres caminos y uno más corto. */
@Composable
fun NewSongScreen(back: () -> Unit, whole: () -> Unit, stems: () -> Unit, score: () -> Unit, catalog: () -> Unit, blank: () -> Unit, busy: String?, error: String?, search: () -> Unit = {}) {
    Column(Modifier.fillMaxSize()) {
        Encabezado("¿Qué tenés?", back)
        if (error != null) Aviso(error, color = Ink.rubrica)
        if (busy != null) { Aviso(busy); return@Column }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Camino("No tengo el archivo", "Lo buscamos: te abro las páginas de MIDI y partituras con la búsqueda hecha, y lo que bajes entra solo.", search)
        Camino("La canción entera", "Un mp3, m4a o wav. Separo la voz de los instrumentos acá en el teléfono, y te puedo escribir la melodía.", whole)
        Camino("Un MIDI o una partitura", "Lo mejor para un coro: cada pista ya es una voz. Leo .mid, .kar con letra y MusicXML.", score)
        Camino("Pistas separadas", "Un audio por voz, o la base instrumental. Elegí varios archivos juntos.", stems)
        Camino("Nada todavía", "Elegí del repertorio, que viene con voces y letra.", catalog)
        }
        Banda("Empezar en blanco", blank, bg = Ink.superficie, fg = Ink.texto)
    }
}

@Composable
private fun Camino(title: String, text: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Margen, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        T(title, Tipo.titulo2.copy(fontSize = 28.sp, lineHeight = 32.sp)); T(text, Tipo.cuerpo, color = Ink.tenue)
    }
}

/** Una pista candidata a voz. */
data class TrackChoice(
    val key: String, val name: String, val initial: String, val colorIndex: Int, val on: Boolean,
    val notes: List<Note> = emptyList(), val lengthMs: Long = 0, val detail: String = "", val polyphony: Int = 1,
    /** Solo audio: true = base instrumental, false = voz. */
    val base: Boolean = false, val isAudio: Boolean = false,
)

@Composable
fun TracksScreen(
    title: String, onTitle: (String) -> Unit, tracks: List<TrackChoice>, playing: String?, back: () -> Unit, change: (TrackChoice) -> Unit, listen: (String) -> Unit,
    split: (String, Int) -> Unit, done: () -> Unit, busy: String?, existing: Boolean,
) {
    val on = tracks.count { it.on && !it.base }; val bases = tracks.count { it.on && it.base }
    Column(Modifier.fillMaxSize()) {
        Encabezado(if (existing) "Sumar pistas" else "Las voces", back, "Elegí cuáles vas a cantar. Podés cambiarles nombre e inicial.")
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!existing) item { Campo(title, onTitle, "Nombre de la canción", Modifier.padding(horizontal = Margen)); Spacer(Modifier.height(16.dp)) }
            itemsIndexed(tracks, key = { _, t -> t.key }) { _, t ->
                val c = if (t.on) if (t.base) Ink.texto else Ink.voz(t.colorIndex) else Ink.linea
                Column {
                    Row(Modifier.fillMaxWidth().height(76.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.clickable { change(t.copy(on = !t.on)) }) { Capitular(if (t.base) "·" else t.initial, c, if (t.on) 1f else 0f, 76.dp, label = "${t.name}, ${if (t.on) "elegida" else "sin elegir"}") }
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            androidx.compose.foundation.text.BasicTextField(
                                t.name, { change(t.copy(name = it, initial = if (t.initial == t.name.take(t.initial.length)) it.take(1).uppercase() else t.initial)) },
                                Modifier.fillMaxWidth().padding(top = 8.dp), textStyle = Tipo.fila.copy(color = if (t.on) Ink.texto else Ink.linea), singleLine = true, cursorBrush = androidx.compose.ui.graphics.SolidColor(Ink.texto),
                            )
                            T(t.detail, Tipo.dato, maxLines = 1)
                            Canvas(Modifier.fillMaxWidth().height(22.dp).padding(top = 4.dp)) { melodia(t.notes, t.lengthMs, c) }
                        }
                        GlyphButton(if (playing == t.key) G.STOP else G.PLAY, "Escuchar ${t.name}", { listen(t.key) }, Modifier.fillMaxHeight())
                    }
                    if (t.on && t.isAudio) Riel(listOf(false to "Es una voz", true to "Es la base"), t.base, { change(t.copy(base = it)) }, Modifier.padding(start = 76.dp))
                    if (t.on && t.polyphony > 1 && !t.isAudio) Row(Modifier.fillMaxWidth().padding(start = 90.dp, end = Margen), verticalAlignment = Alignment.CenterVertically) {
                        T("Son acordes de ${t.polyphony} notas.", Tipo.dato, Modifier.weight(1f)); Tecla("Dividir en ${t.polyphony} voces", { split(t.key, t.polyphony) })
                    }
                }
            }
        }
        if (busy != null) Aviso(busy)
        Banda(
            when { busy != null -> "Un momento…"; on == 0 && bases == 0 -> "Elegí al menos una"; on == 0 -> "Usar solo la base"; on == 1 -> "Sumar 1 voz"; else -> "Sumar $on voces" },
            done, enabled = busy == null && on + bases > 0 && (existing || title.isNotBlank()), glyph = G.CHECK,
        )
    }
}

/** Repertorio incluido: todo de dominio público. */
@Composable
fun CatalogScreen(
    entries: List<CatalogEntry>, playing: String?, back: () -> Unit, listen: (String) -> Unit, use: (String) -> Unit,
    bringScore: (Famous) -> Unit = {}, bringAudio: (Famous) -> Unit = {}, search: (Famous) -> Unit = {}, original: (Famous) -> Unit = {}, busy: String? = null, error: String? = null,
) {
    var famous by remember { mutableStateOf<Famous?>(null) }
    var open by remember { mutableStateOf<String?>(null) }
    var tag by remember { mutableStateOf<String?>(null) }
    val tags = remember(entries) { entries.flatMap { it.tags }.groupingBy { it }.eachCount().filter { it.value > 1 }.entries.sortedByDescending { it.value }.map { it.key }.take(4) }
    Column(Modifier.fillMaxSize()) {
        Encabezado("Repertorio", back, "Con todas las voces escritas y la letra nota por nota.")
        if (busy != null) Aviso(busy) else if (error != null) Aviso(error, color = Ink.rubrica)
        if (tags.size > 1) Riel(listOf<Pair<String?, String>>(null to "Todo") + tags.map { it to it.replaceFirstChar(Char::uppercase) }, tag, { tag = it }, Modifier.padding(horizontal = Margen))
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 12.dp)) {
            items(entries.filter { tag == null || tag in it.tags }, key = { it.id }) { e ->
                val o = open == e.id
                Column(Modifier.fillMaxWidth().background(if (o) Ink.superficie else Ink.fondo)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 84.dp).clickable { open = if (o) null else e.id }.padding(start = Margen, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                            T(e.title, Tipo.titulo2.copy(fontSize = 28.sp, lineHeight = 31.sp), maxLines = 2)
                            T("${e.composer} · ${e.language} · ${reloj(e.durationMs.toLong())}", Tipo.dato, Modifier.padding(top = 4.dp), maxLines = 1)
                            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) { e.voices.forEachIndexed { i, _ -> Box(Modifier.size(22.dp, 6.dp).background(Ink.voz(i))) } }
                        }
                        GlyphButton(if (playing == e.id) G.STOP else G.PLAY, "Escuchar ${e.title}", { listen(e.id) }, box = 56.dp)
                    }
                    if (o) Column(Modifier.padding(start = Margen, end = Margen, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        T(e.voices.joinToString(", ") + ". " + listOf("Fácil", "Intermedia", "Difícil")[(e.level - 1).coerceIn(0, 2)] + ".", Tipo.cuerpo)
                        T(e.rights, Tipo.dato)
                        Tecla("Cantar esta", { use(e.id) }, Modifier.fillMaxWidth(), on = true, height = 56.dp, glyph = G.MIC)
                    }
                }
            }
            if (tag == null) for ((artist, songs) in FAMOUS.groupBy { it.artist }) {
                item(key = "h$artist") { Seccion(artist) }
                items(songs, key = { "f${it.title}" }) { f ->
                    Column(Modifier.fillMaxWidth().clickable { famous = f }.padding(horizontal = Margen, vertical = 12.dp)) { T(f.title, Tipo.titulo2, maxLines = 1); T(f.why, Tipo.dato, Modifier.padding(top = 2.dp)) }
                }
            }
            item { Spacer(Modifier.sobreLaBarra()) }
        }
    }
    famous?.let { f ->
        Hoja({ famous = null }, f.title) {
            T("Esta tiene derechos de autor, así que no viene en la app. Con un MIDI, un .kar o una partitura que tengas armo las voces, la letra y te marco las partes con más coro.", Tipo.cuerpo, Modifier.padding(horizontal = Margen), Ink.tenue)
            Spacer(Modifier.height(12.dp))
            Opcion("Buscarla en internet", { famous = null; search(f) }, G.PLUS, "MIDI, partituras y pistas, con la búsqueda hecha")
            Opcion("Ya tengo el MIDI o la partitura", { famous = null; bringScore(f) }, null, ".mid, .kar o MusicXML")
            Opcion("Tengo el audio", { famous = null; bringAudio(f) }, G.EAR, "Separo la voz de los instrumentos")
            Opcion("Escuchar la original", { famous = null; original(f) }, G.YOUTUBE, "El video oficial, en YouTube")
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Famosas con derechos vigentes: la app solo sabe el nombre. Las notas y la letra las trae cada persona. */
data class Famous(val title: String, val artist: String, val why: String)

val FAMOUS = listOf(
    Famous("Bohemian Rhapsody", "Queen", "La parte de ópera es una pared de voces"),
    Famous("Somebody to Love", "Queen", "Un coro gospel hecho entre tres"),
    Famous("Don't Stop Me Now", "Queen", "Coros cortos y muy pegados"),
    Famous("We Are the Champions", "Queen", "Armonías en cada estribillo"),
    Famous("Fat Bottomed Girls", "Queen", "Arranca a capella, a varias voces"),
    Famous("'39", "Queen", "Aire folk, con coro abierto"),
    Famous("Because", "The Beatles", "Tres voces de principio a fin"),
    Famous("God Only Knows", "The Beach Boys", "Un final en canon"),
    Famous("Africa", "Toto", "Estribillo a muchas voces"),
    Famous("Seminare", "Serú Girán", "Voces bien juntas, en castellano"),
)
