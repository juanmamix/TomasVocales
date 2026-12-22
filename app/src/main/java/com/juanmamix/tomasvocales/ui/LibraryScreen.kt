package com.juanmamix.tomasvocales.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.juanmamix.tomasvocales.data.LibraryItem
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.Voice

class LibraryActions(
    val open: (String) -> Unit = {}, val new: () -> Unit = {}, val catalog: () -> Unit = {}, val settings: () -> Unit = {},
    val range: () -> Unit = {}, val rename: (String, String) -> Unit = { _, _ -> }, val delete: (String) -> Unit = {},
    val duplicate: (String) -> Unit = {}, val backup: (String) -> Unit = {}, val reload: () -> Unit = {},
)

@Composable
fun LibraryScreen(items: List<LibraryItem>, hasRange: Boolean, loading: Boolean, a: LibraryActions) {
    var menu by remember { mutableStateOf<Song?>(null) }
    var rename by remember { mutableStateOf<Song?>(null) }
    var delete by remember { mutableStateOf<Pair<String, String>?>(null) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(start = Margen, end = 8.dp, top = 28.dp, bottom = 20.dp)) {
                    T("Tus\ncanciones", Tipo.titulo.copy(lineHeight = androidx.compose.ui.unit.TextUnit(40f, androidx.compose.ui.unit.TextUnitType.Sp)), Modifier.weight(1f))
                    GlyphButton(G.EAR, "Ajustes de sonido y voz", a.settings)
                }
            }
            if (!hasRange && !loading) item {
                Aviso("Medí tu rango y te ajusto las canciones a tu voz.", a.range, action = "Medir")
                Spacer(Modifier.height(16.dp))
            }
            if (loading) items(4) { Box(Modifier.fillMaxWidth().padding(bottom = 4.dp).height(104.dp).background(Ink.superficie)) }
            else if (items.isEmpty()) item {
                Vacio("C", "Tu coro empieza con una canción", "Traé una tuya o abrí el repertorio: ya viene con las voces separadas y la letra.", Modifier.padding(top = 24.dp))
            }
            items(items, key = { it.id }) { item ->
                when (item) {
                    is LibraryItem.Ok -> SongRow(item.song, { a.open(item.id) }, { menu = item.song })
                    is LibraryItem.Broken -> Column(Modifier.fillMaxWidth().tocar(a.reload) { delete = item.id to "esta canción dañada" }.padding(horizontal = Margen, vertical = 20.dp)) {
                        T("No pude abrir esta canción", Tipo.fila, color = Ink.rubrica)
                        T("${item.reason}. Tocá para reintentar.", Tipo.dato, maxLines = 2)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).background(Ink.superficie).tocar(a.catalog).padding(horizontal = Margen), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            T("Repertorio para cantar ya", Tipo.fila, Modifier.weight(1f)); Glyph(G.MIC, Ink.tenue, 20.dp)
        }
        Banda("Nueva canción", a.new, glyph = G.PLUS)
    }
    menu?.let { s ->
        Hoja({ menu = null }, s.title) {
            Opcion("Renombrar", { rename = s; menu = null })
            Opcion("Duplicar sin tomas", { a.duplicate(s.id); menu = null }, detail = "Mismas voces y guía, para empezar de nuevo")
            Opcion("Guardar copia de seguridad", { a.backup(s.id); menu = null }, detail = "Un archivo .coro con todo adentro")
            Opcion("Borrar", { delete = s.id to "«${s.title}»"; menu = null }, G.TRASH, danger = true)
        }
    }
    rename?.let { s ->
        var name by remember(s.id) { mutableStateOf(s.title) }
        Hoja({ rename = null }, "Renombrar", pie = { Banda("Guardar", { a.rename(s.id, name.trim()); rename = null }, enabled = name.isNotBlank()) }) {
            Campo(name, { name = it }, "Nombre", Modifier.padding(horizontal = Margen))
            Spacer(Modifier.height(20.dp))
        }
    }
    delete?.let { (id, name) -> Confirmar("¿Borrar $name?", "Se borran la guía y todas las tomas. No se puede deshacer.", "Borrar", { a.delete(id) }, { delete = null }, danger = true) }
}

@Composable
private fun SongRow(s: Song, onClick: () -> Unit, onMenu: () -> Unit) {
    Column(Modifier.fillMaxWidth().tocar(onClick, onMenu).padding(start = Margen, end = Margen, top = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        T(s.title, Tipo.titulo2, maxLines = 1)
        T(progreso(s) + " · " + reloj(s.durationMs), Tipo.dato)
        TiraVoces(s.videoOrder(), Modifier.fillMaxWidth().height(14.dp).padding(top = 2.dp))
    }
}

fun progreso(s: Song) = when {
    s.voices.isEmpty() -> "Sin voces todavía"
    s.readyCount == s.voices.size -> "Las ${s.voices.size} voces listas"
    else -> "${s.readyCount} de ${s.voices.size} voces"
}

/** Una tesela por voz, con la misma lógica que la capitular. */
@Composable
fun TiraVoces(voices: List<Voice>, modifier: Modifier) = Canvas(modifier) {
    if (voices.isEmpty()) { drawRect(Ink.linea, style = Stroke(1.dp.toPx())); return@Canvas }
    val gap = 3.dp.toPx(); val w = (size.width - gap * (voices.size - 1)) / voices.size; val st = 1.5.dp.toPx()
    voices.forEachIndexed { i, v ->
        val x = i * (w + gap); val c = Ink.voz(v.colorIndex); val f = llenado(v)
        drawRect(c, Offset(x + st / 2, st / 2), Size(w - st, size.height - st), style = Stroke(st))
        if (f > 0) drawRect(c, Offset(x, size.height * (1 - f)), Size(w, size.height * f))
    }
}
