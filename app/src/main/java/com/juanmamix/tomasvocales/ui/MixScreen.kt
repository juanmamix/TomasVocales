package com.juanmamix.tomasvocales.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.Voice

data class MixUi(val song: Song, val playing: Boolean = false, val levels: Map<String, Float> = emptyMap(), val solo: String? = null, val clipping: String? = null)

class MixActions(
    val back: () -> Unit = {}, val play: () -> Unit = {}, val seek: (Long) -> Unit = {}, val gain: (String, Float) -> Unit = { _, _ -> }, val pan: (String, Float) -> Unit = { _, _ -> },
    val mute: (String) -> Unit = {}, val solo: (String) -> Unit = {}, val guide: (Float) -> Unit = {}, val reverb: (Float) -> Unit = {}, val size: (Float) -> Unit = {}, val auto: (Boolean) -> Unit = {}, val spread: () -> Unit = {},
)

/** El fader va de 0 a 1.25 de ganancia; 0 dB queda al 80 %. */
private const val MAX = 1.25f

@Composable
fun MixScreen(ui: MixUi, clock: State<Long>, a: MixActions) {
    val s = ui.song
    var open by remember { mutableStateOf<String?>(s.voices.firstOrNull()?.id) }
    Column(Modifier.fillMaxSize()) {
        Encabezado("Mezcla", a.back, s.title)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(s.videoOrder(), key = { it.id }) { v -> Canal(v, ui, open == v.id, { open = if (open == v.id) null else v.id }, a) }
            item {
                Seccion("La sala")
                Row(Modifier.fillMaxWidth().padding(horizontal = Margen), verticalAlignment = Alignment.CenterVertically) { T("Reverb", Tipo.cuerpo, Modifier.width(84.dp)); Fader(s.mix.reverb, a.reverb, Ink.texto, Modifier.weight(1f), reset = .25f, label = "Reverb") }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = Margen), verticalAlignment = Alignment.CenterVertically) { T("Tamaño", Tipo.cuerpo, Modifier.width(84.dp)); Fader(s.mix.reverbSize, a.size, Ink.texto, Modifier.weight(1f), reset = .6f, label = "Tamaño de la sala") }
                T(sala(s.mix.reverb, s.mix.reverbSize), Tipo.dato, Modifier.padding(start = Margen + 84.dp, top = 6.dp))
                Seccion("La guía en el video")
                Row(Modifier.fillMaxWidth().padding(horizontal = Margen), verticalAlignment = Alignment.CenterVertically) { T(if (s.mix.guideGain == 0f) "A capella" else "Guía", Tipo.cuerpo, Modifier.width(84.dp)); Fader(s.mix.guideGain / MAX, { a.guide(if (it < .03f) 0f else it * MAX) }, Ink.linea, Modifier.weight(1f), reset = 0f, label = "Guía") }
                Spacer(Modifier.height(8.dp))
                Interruptor("Emparejar el volumen de las voces", s.mix.autoLevel, a.auto, "Compensa si cantaste más lejos o más cerca")
                Box(Modifier.padding(horizontal = Margen, vertical = 8.dp)) { Tecla("Abrir el coro de izquierda a derecha", a.spread, Modifier.fillMaxWidth()) }
            }
        }
        if (ui.clipping != null) Aviso("Está saturando. Bajá ${ui.clipping}.", color = Ink.rubrica)
        Tira(clock, s.durationMs, a.seek, Modifier.fillMaxWidth().height(32.dp).background(Ink.superficie)) { melodia(s.score?.parts?.firstOrNull()?.notes.orEmpty(), s.durationMs, Ink.linea) }
        Banda(if (ui.playing) "Pausar" else "Escuchar la mezcla", a.play, glyph = if (ui.playing) G.PAUSE else G.PLAY)
    }
}

private fun sala(wet: Float, size: Float) = when {
    wet < .03f -> "Seco, como en tu cuarto"
    size < .35f -> "Un salón chico"
    size < .7f -> "Una capilla"
    else -> "Una catedral"
}

@Composable
private fun Canal(v: Voice, ui: MixUi, open: Boolean, toggle: () -> Unit, a: MixActions) {
    val c = Ink.voz(v.colorIndex); val has = v.finalTake != null
    val silent = v.muted || ui.solo != null && ui.solo != v.id
    Column {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clickable(enabled = has) { a.mute(v.id) }) { Capitular(v.initial, if (has) c else Ink.linea, if (silent || !has) 0f else 1f, 56.dp, label = "${v.name}, tocar para ${if (v.muted) "activar" else "silenciar"}") }
            Box(Modifier.weight(1f)) {
                Fader(v.gain / MAX, { a.gain(v.id, it * MAX) }, if (silent) Ink.linea else c, Modifier.fillMaxWidth().height(56.dp), ui.levels[v.id] ?: 0f, .8f, "Volumen de ${v.name}", has)
                T(if (has) v.name else "${v.name}, sin toma final", Tipo.fila, Modifier.align(Alignment.CenterStart).padding(start = 14.dp), if (silent || !has) Ink.tenue else Ink.texto)
            }
            Box(Modifier.width(60.dp).fillMaxHeight().background(if (ui.solo == v.id) c else Ink.superficie).clickable(enabled = has) { a.solo(v.id) }, contentAlignment = Alignment.Center) { T("Solo", Tipo.dato, color = if (ui.solo == v.id) Ink.fondo else if (has) Ink.texto else Ink.linea) }
            GlyphButton(if (open) G.UP else G.DOWN, if (open) "Cerrar paneo" else "Paneo de ${v.name}", toggle, color = Ink.tenue)
        }
        if (open) Row(Modifier.fillMaxWidth().padding(start = 56.dp, end = 48.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Fader((v.pan + 1) / 2, { val p = it * 2 - 1; a.pan(v.id, if (kotlin.math.abs(p) < .06f) 0f else p) }, c, Modifier.weight(1f), reset = .5f, label = "Paneo", centered = true, enabled = has)
            T(when { v.pan == 0f -> "centro"; v.pan < 0 -> "izq ${(-v.pan * 100).toInt()}"; else -> "der ${(v.pan * 100).toInt()}" }, Tipo.dato, Modifier.width(60.dp).padding(start = 8.dp))
        }
    }
}
