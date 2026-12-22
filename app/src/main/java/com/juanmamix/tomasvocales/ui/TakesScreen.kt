package com.juanmamix.tomasvocales.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.Take
import com.juanmamix.tomasvocales.data.Voice
import com.juanmamix.tomasvocales.record.TakeWarnings

data class TakesUi(
    val song: Song, val voice: Voice,
    /** Las dos tomas en comparación; sonando la del lado activo. */
    val a: Take?, val b: Take?, val side: Int = 0,
    val playing: Boolean = false, val guide: Boolean = true, val loop: Boolean = false,
    val peaks: FloatArray = FloatArray(0),
    val inMs: Long = 0, val outMs: Long = 0,
    val takes: List<Take> = voice.activeTakes,
) { val active get() = if (side == 0) a else b ?: a }

class TakesActions(
    val back: () -> Unit = {}, val side: (Int) -> Unit = {}, val assign: (String) -> Unit = {}, val play: () -> Unit = {}, val seek: (Long) -> Unit = {},
    val guide: (Boolean) -> Unit = {}, val loop: (Boolean) -> Unit = {}, val trim: (Long, Long, Boolean) -> Unit = { _, _, _ -> }, val resetTrim: () -> Unit = {}, val autoTrim: () -> Unit = {},
    val markIn: () -> Unit = {}, val markOut: () -> Unit = {}, val nudge: (Double) -> Unit = {}, val makeFinal: () -> Unit = {}, val trash: (String) -> Unit = {}, val record: (Long) -> Unit = {}, val rehearse: () -> Unit = {},
)

@Composable
fun TakesScreen(ui: TakesUi, clock: State<Long>, a: TakesActions, video: @Composable (Modifier) -> Unit) {
    val v = ui.voice; val color = Ink.voz(v.colorIndex); val t = ui.active
    var fine by remember { mutableStateOf(false) }
    var trash by remember { mutableStateOf<Take?>(null) }
    if (t == null) {
        Column(Modifier.fillMaxSize()) {
            Encabezado(v.name, a.back)
            Vacio(v.initial, "Cantá la primera", "Podés grabar todas las tomas que quieras: ninguna pisa a la otra.", Modifier.weight(1f).padding(top = 24.dp))
            Tecla("Escuchar y ensayar", a.rehearse, Modifier.fillMaxWidth(), glyph = G.EAR, height = 64.dp)
            Banda("Grabar ${v.name}", { a.record(0) }, bg = color, glyph = G.MIC)
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f).background(Ink.hondo), contentAlignment = Alignment.Center) {
            if (t.hasVideo) video(Modifier.fillMaxSize()) else T("Solo audio", Tipo.titulo2, color = Ink.linea)
            Row(Modifier.align(Alignment.TopStart).fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.background(Ink.fondo)) { GlyphButton(G.BACK, "Volver", a.back) }
                Capitular(v, 48.dp, Modifier.compartida("cap-${v.id}"))
                Spacer(Modifier.weight(1f))
                Box(Modifier.background(Ink.fondo)) { GlyphButton(G.TRASH, "Mandar toma ${t.number} a la papelera", { trash = t }) }
            }
        }
        // A / B: justo donde está el pulgar. Cambia el sonido y la imagen sin mover la posición.
        Row(Modifier.fillMaxWidth().height(64.dp)) {
            Lado("A", ui.a, ui.side == 0, ui.a?.id == v.finalTakeId, color, Modifier.weight(1f)) { a.side(0) }
            Lado("B", ui.b, ui.side == 1, ui.b != null && ui.b.id == v.finalTakeId, color, Modifier.weight(1f)) { if (ui.b != null) a.side(1) }
        }
        OndaRecorte(ui.peaks, color, clock, ui.song.durationMs, ui.inMs, ui.outMs, a.trim, a.seek, Modifier.background(Ink.fondo))
        Row(Modifier.fillMaxWidth().padding(horizontal = Margen, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            T("Entrás ${relojFino(ui.inMs)}", Tipo.dato, Modifier.weight(1f), Ink.texto); T("Cortás ${relojFino(ui.outMs)}", Tipo.dato, color = Ink.texto)
        }
        Row(Modifier.fillMaxWidth().height(56.dp).background(Ink.superficie), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(if (ui.playing) G.PAUSE else G.PLAY, if (ui.playing) "Pausar" else "Escuchar", a.play, box = 56.dp)
            Tecla("Entro acá", a.markIn, Modifier.weight(1f), height = 56.dp)
            Tecla("Corto acá", a.markOut, Modifier.weight(1f), height = 56.dp)
            GlyphButton(G.LOOP, "Repetir en bucle", { a.loop(!ui.loop) }, color = if (ui.loop) color else Ink.linea, box = 56.dp)
            GlyphButton(G.MIX, "Más ajustes de la toma", { fine = true }, box = 56.dp)
        }
        LazyColumn(Modifier.fillMaxWidth().height(if (ui.takes.size > 2) 156.dp else (52 * ui.takes.size + 52).dp), contentPadding = PaddingValues(vertical = 0.dp)) {
            items(ui.takes, key = { it.id }) { k ->
                val sel = k.id == ui.a?.id || k.id == ui.b?.id
                Row(Modifier.fillMaxWidth().height(52.dp).clickable { a.assign(k.id) }.padding(start = Margen, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    T("Toma ${k.number}", Tipo.fila, Modifier.width(88.dp), if (sel) Ink.texto else Ink.tenue)
                    T(listOfNotNull(if (ui.song.focus == null && k.outFrame != null && k.outFrame - (k.inFrame ?: 0) < ui.song.lengthFrames * 8 / 10) "${reloj(ui.song.frameToMs(k.inFrame ?: 0))} a ${reloj(ui.song.frameToMs(k.outFrame))}" else null, k.tuning?.let { "$it % afinada" }, k.warnings.sortedBy { it == TakeWarnings.NOT_CALIBRATED || it == TakeWarnings.NO_HEADPHONES }.firstNotNullOfOrNull(::avisoToma)).joinToString(" · "), Tipo.dato, Modifier.weight(1f), if (k.warnings.any { avisoToma(it) != null }) Ink.rubrica else Ink.tenue, maxLines = 1)
                    if (k.id == v.finalTakeId) T("Final", Tipo.fila, Modifier.padding(horizontal = 12.dp), color)
                    else if (k.id == ui.a?.id) T("A", Tipo.fila, Modifier.padding(horizontal = 12.dp)) else if (k.id == ui.b?.id) T("B", Tipo.fila, Modifier.padding(horizontal = 12.dp))
                }
            }
            item {
                Row(Modifier.fillMaxWidth().height(52.dp).clickable { a.record(0) }.padding(horizontal = Margen), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { Glyph(G.MIC, Ink.rubrica, 20.dp); T("Grabar otra toma", Tipo.fila) }
            }
        }
        if (t.id == v.finalTakeId) Banda("Toma ${t.number} es la final", a.back, bg = Ink.superficie, fg = color, glyph = G.CHECK)
        else Banda("Usar toma ${t.number}", a.makeFinal, bg = color, glyph = G.CHECK)
    }
    if (fine) Hoja({ fine = false }, "Toma ${t.number}") {
        Interruptor("Escuchar la guía", ui.guide, a.guide, "Apagala para juzgar la voz sola")
        T("Sincronía", Tipo.fila, Modifier.padding(horizontal = Margen, vertical = 8.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = Margen), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Tecla("−10", { a.nudge(-10.0) }, Modifier.weight(1f)); Tecla("−1", { a.nudge(-1.0) }, Modifier.weight(1f))
            T("${if (t.nudgeMs > 0) "+" else ""}${t.nudgeMs.toInt()} ms", Tipo.fila, Modifier.weight(1.3f), align = androidx.compose.ui.text.style.TextAlign.Center)
            Tecla("+1", { a.nudge(1.0) }, Modifier.weight(1f)); Tecla("+10", { a.nudge(10.0) }, Modifier.weight(1f))
        }
        T("Más = la voz suena antes.", Tipo.dato, Modifier.padding(horizontal = Margen, vertical = 8.dp))
        Opcion("Buscar solo dónde empiezo y termino", { a.autoTrim(); fine = false })
        Opcion("Quitar el recorte", { a.resetTrim(); fine = false }, G.RESTORE)
        Opcion("Grabar otra desde acá", { fine = false; a.record(clock.value) }, G.MIC, "Empieza en ${reloj(clock.value)}, con cuenta previa")
        T("Cantada con ${t.route.ifBlank { "auriculares sin identificar" }}, compensación ${t.latencyMs.toInt()} ms.", Tipo.dato, Modifier.padding(Margen))
    }
    trash?.let { k -> Confirmar("¿Mandar la toma ${k.number} a la papelera?", "Queda 30 días ahí, por si te arrepentís.", "Mandar", { a.trash(k.id) }, { trash = null }, danger = true) }
}

@Composable
private fun Lado(letter: String, t: Take?, on: Boolean, final: Boolean, color: Color, modifier: Modifier, onClick: () -> Unit) {
    val fg = if (on) Ink.fondo else if (t == null) Ink.linea else Ink.texto
    Row(modifier.fillMaxHeight().background(if (on) color else Ink.superficie).clickable(enabled = t != null, onClick = onClick).padding(horizontal = Margen), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        T(letter, Tipo.titulo.copy(color = fg))
        Column {
            T(if (t != null) "Toma ${t.number}" else "Elegí otra", Tipo.fila, color = fg, maxLines = 1)
            if (final) T("final", Tipo.dato, color = if (on) Ink.fondo else color)
        }
    }
}
