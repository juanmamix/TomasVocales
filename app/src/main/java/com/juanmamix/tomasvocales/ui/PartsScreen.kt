package com.juanmamix.tomasvocales.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import com.juanmamix.tomasvocales.data.Fragment
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.music.FragmentIdea

data class PartsUi(
    val song: Song, val inMs: Long, val outMs: Long, val ideas: List<FragmentIdea>?, val density: FloatArray = FloatArray(0), val playing: Boolean = false,
    /** Voces que cantan dentro del tramo elegido, y el máximo que suena a la vez. */
    val singing: Int = 0, val peak: Int = 0,
)

class PartsActions(
    val back: () -> Unit = {}, val range: (Long, Long, Boolean) -> Unit = { _, _, _ -> }, val seek: (Long) -> Unit = {}, val play: () -> Unit = {},
    val idea: (FragmentIdea) -> Unit = {}, val open: (String?) -> Unit = {}, val remove: (String) -> Unit = {}, val use: () -> Unit = {},
)

/** Elegir de dónde a dónde. Arriba, el mapa de quién canta cuándo; abajo, los tramos con más voces juntas. */
@Composable
fun PartsScreen(ui: PartsUi, clock: State<Long>, a: PartsActions) {
    val s = ui.song
    val sung = s.voices.filter { s.partOf(it) != null }
    Column(Modifier.fillMaxSize()) {
        Encabezado("¿Qué parte cantás?", a.back, s.title)
        if (sung.isNotEmpty()) Canvas(Modifier.fillMaxWidth().height((sung.size * 10).coerceAtMost(120).dp)) { mapa(s, ui.inMs, ui.outMs) }
        OndaRecorte(ui.density, Ink.tenue, clock, s.durationMs, ui.inMs, ui.outMs, a.range, a.seek)
        Row(Modifier.fillMaxWidth().height(60.dp).background(Ink.superficie), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(if (ui.playing) G.PAUSE else G.PLAY, if (ui.playing) "Pausar" else "Escuchar la parte", a.play, box = 60.dp)
            Column(Modifier.weight(1f)) {
                T("${relojFino(ui.inMs)} a ${relojFino(ui.outMs)}", Tipo.fila)
                T(listOfNotNull("${(ui.outMs - ui.inMs + 500) / 1000} segundos", if (ui.peak > 1) "hasta ${ui.peak} voces juntas" else null).joinToString(" · "), Tipo.dato)
            }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (ui.ideas == null) item { T("Buscando dónde suenan más voces…", Tipo.cuerpo, Modifier.padding(Margen), Ink.tenue) }
            else if (ui.ideas.isNotEmpty()) {
                item { Seccion("Donde más voces suenan juntas") }
                items(ui.ideas) { i ->
                    val on = i.startMs.toLong() == ui.inMs && i.endMs.toLong() == ui.outMs
                    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).background(if (on) Ink.alta else Ink.fondo).clickable { a.idea(i) }.padding(horizontal = Margen, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        T("${i.voices}", Tipo.titulo, Modifier.width(52.dp))
                        Column(Modifier.weight(1f)) {
                            T(i.title.ifBlank { "Desde ${reloj(i.startMs.toLong())}" }, Tipo.fila, maxLines = 1)
                            T("${reloj(i.startMs.toLong())} a ${reloj(i.endMs.toLong())} · ${(i.lengthMs + 500) / 1000} s", Tipo.dato)
                        }
                        Canvas(Modifier.width(84.dp).height(36.dp)) { mapa(s, i.startMs.toLong(), i.endMs.toLong(), i.startMs.toLong(), i.endMs.toLong()) }
                    }
                }
            } else item {
                T(if (sung.size < 2) "Marcá el tramo con las dos comas. Para sugerirte partes necesito las notas de al menos dos voces: vienen con un MIDI, una partitura o el repertorio." else "Las voces de esta canción cantan de a una: elegí el tramo que más te guste.", Tipo.cuerpo, Modifier.padding(Margen), Ink.tenue)
            }
            if (s.fragments.isNotEmpty()) {
                item { Seccion("Tus partes") }
                item { Tramo("Toda la canción", reloj(s.durationMs), s.focusId == null, { a.open(null) }, null) }
                items(s.fragments, key = Fragment::id) { f -> Tramo(f.name, "${reloj(f.inMs)} a ${reloj(f.outMs)}", s.focusId == f.id, { a.open(f.id) }) { a.remove(f.id) } }
            }
        }
        Banda("Cantar esta parte", a.use, glyph = G.MIC)
    }
}

@Composable
private fun Tramo(name: String, detail: String, on: Boolean, open: () -> Unit, remove: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = open).padding(start = Margen, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) { T(name, Tipo.fila, maxLines = 1); T(detail, Tipo.dato) }
        if (on) Box(Modifier.padding(12.dp)) { Glyph(G.CHECK) }
        if (remove != null) GlyphButton(G.TRASH, "Quitar $name", remove, color = Ink.tenue)
    }
}

/** Una línea por voz, entintada donde canta. [a]..[b]: tramo elegido; [from]..[to]: lo que entra en el dibujo. */
fun DrawScope.mapa(s: Song, a: Long, b: Long, from: Long = 0, to: Long = s.durationMs) {
    val vs = s.voices.filter { s.partOf(it) != null }; if (vs.isEmpty() || to <= from) return
    val h = size.height / vs.size; val bar = (h * .62f).coerceAtLeast(1f)
    fun x(ms: Long) = (ms - from).toFloat() / (to - from) * size.width
    vs.forEachIndexed { i, v ->
        val c = Ink.voz(v.colorIndex); val y = i * h + (h - bar) / 2
        for (n in s.partOf(v)!!.notes) {
            if (n.endMs < from || n.startMs > to) continue
            val x0 = x(n.startMs.toLong()).coerceAtLeast(0f); val x1 = x(n.endMs.toLong()).coerceAtMost(size.width)
            drawRect(c, Offset(x0, y), Size(maxOf(1f, x1 - x0), bar), if (n.endMs > a && n.startMs < b) 1f else .22f)
        }
    }
}
