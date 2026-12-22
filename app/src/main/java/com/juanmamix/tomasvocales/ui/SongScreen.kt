package com.juanmamix.tomasvocales.ui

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.Songs
import com.juanmamix.tomasvocales.data.VocalRange
import com.juanmamix.tomasvocales.data.Voice
import com.juanmamix.tomasvocales.jobs.JobInfo
import com.juanmamix.tomasvocales.jobs.JobStatus
import com.juanmamix.tomasvocales.music.FitSuggestion
import com.juanmamix.tomasvocales.music.NoteNames
import com.juanmamix.tomasvocales.music.TimedLine

data class SongUi(
    val song: Song,
    val playing: Boolean = false,
    /** Todavía se está preparando el sonido (sintetizando). */
    val preparing: Boolean = false,
    val range: VocalRange? = null,
    val fit: FitSuggestion? = null,
    /** voiceId → proporción de notas dentro de tu rango. */
    val inRange: Map<String, Float> = emptyMap(),
    val lines: List<TimedLine> = emptyList(),
    val job: JobInfo? = null,
    val muted: Set<String> = emptySet(),
)

class SongActions(
    val back: () -> Unit = {}, val voice: (String) -> Unit = {}, val record: (String) -> Unit = {}, val mix: () -> Unit = {}, val video: () -> Unit = {},
    val playPause: () -> Unit = {}, val seek: (Long) -> Unit = {}, val toggleVoice: (String) -> Unit = {},
    val setKey: (Int) -> Unit = {}, val setOctave: (String, Int) -> Unit = { _, _ -> }, val applyFit: () -> Unit = {}, val measureRange: () -> Unit = {},
    val addVoice: (String, String) -> Unit = { _, _ -> }, val editVoice: (Voice) -> Unit = {}, val removeVoice: (String) -> Unit = {}, val move: (String, Int) -> Unit = { _, _ -> },
    val duplicateVoice: (String) -> Unit = {}, val pasteLyrics: (String) -> Unit = {}, val youtube: () -> Unit = {}, val addTracks: () -> Unit = {}, val separate: () -> Unit = {},
    val transcribe: (String) -> Unit = {}, val parts: () -> Unit = {}, val whole: () -> Unit = {}, val cancelJob: () -> Unit = {}, val dismissJob: () -> Unit = {}, val exportMidi: () -> Unit = {}, val findLyrics: () -> Unit = {},
)

@Composable
fun SongScreen(ui: SongUi, clock: State<Long>, a: SongActions) {
    val s = ui.song
    var key by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<Voice?>(null) }
    var add by remember { mutableStateOf(false) }
    var lyrics by remember { mutableStateOf(false) }
    fun takes(v: Voice) = Songs.takesInFocus(s, v)
    val next = s.voices.firstOrNull { it.finalTake == null && takes(it).isEmpty() } ?: s.voices.firstOrNull { it.finalTake == null }

    Column(Modifier.fillMaxSize()) {
        Encabezado(s.title, a.back, listOfNotNull(s.subtitle.ifBlank { null }, progreso(s), reloj(s.durationMs)).joinToString(" · ")) {
            if (s.score != null || s.sources.isNotEmpty()) Tecla(if (s.transpose == 0) "Tono" else "Tono %+d".format(s.transpose), { key = true }, glyph = G.KEY)
            GlyphButton(G.MORE, "Más opciones", { menu = true })
        }
        if (s.voices.isNotEmpty()) Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).background(if (s.focus != null) Ink.alta else Ink.superficie).clickable(onClick = a.parts).padding(start = Margen), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T(s.focus?.name ?: "Toda la canción", Tipo.fila, maxLines = 1)
                T(s.focus?.let { "${reloj(it.inMs)} a ${reloj(it.outMs)}" } ?: "Tocá para cantar solo una parte", Tipo.dato, maxLines = 1)
            }
            if (s.score != null) Canvas(Modifier.width(110.dp).height(32.dp)) { mapa(s, s.focus?.inMs ?: 0, s.focus?.outMs ?: s.durationMs) }
            if (s.focus != null) GlyphButton(G.CLOSE, "Volver a toda la canción", a.whole) else Spacer(Modifier.width(Margen))
        }
        ui.job?.let { JobLine(it, a.cancelJob, a.dismissJob) }
        if (ui.lines.isNotEmpty()) Letra(ui.lines, clock, Ink.texto, Modifier.fillMaxWidth().padding(horizontal = Margen).padding(top = 14.dp).height(92.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)))
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (s.voices.isEmpty()) item {
                Vacio("V", "Todavía no hay voces", "Sumá las que quieras grabar. Si tenés un MIDI o una partitura, cada pista puede ser una voz.", Modifier.padding(top = 16.dp))
            }
            itemsIndexed(s.voices, key = { _, v -> v.id }) { _, v ->
                VoiceRow(s, v, clock, ui.inRange[v.id], v.id in ui.muted, { a.voice(v.id) }, { edit = v }, { a.toggleVoice(v.id) }, a.seek)
            }
            item {
                Row(Modifier.fillMaxWidth().height(56.dp).clickable { add = true }.padding(start = 26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(38.dp)) {
                    Glyph(G.PLUS, Ink.tenue, 20.dp); T("Agregar voz", Tipo.fila, color = Ink.tenue)
                }
            }
        }
        Row(Modifier.fillMaxWidth().height(60.dp).background(Ink.superficie), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(if (ui.playing) G.PAUSE else G.PLAY, if (ui.playing) "Pausar" else "Escuchar todo", a.playPause, box = 60.dp)
            val pos by remember { derivedStateOf { reloj(clock.value) } }
            T(if (ui.preparing) "Afinando…" else pos, Tipo.fila, Modifier.weight(1f))
            Tecla("Mezcla", a.mix, enabled = s.voices.isNotEmpty(), glyph = G.MIX, height = 60.dp)
            Tecla("Video", a.video, enabled = s.readyCount > 0, glyph = G.VIDEO, height = 60.dp)
        }
        when {
            s.voices.isEmpty() -> Banda("Agregar voces", { add = true }, glyph = G.PLUS)
            next == null -> Banda("Armar el video", a.video, glyph = G.VIDEO)
            takes(next).isNotEmpty() -> Banda("Elegir toma de ${next.name}", { a.voice(next.id) }, bg = Ink.voz(next.colorIndex))
            else -> Banda("Grabar ${next.name}", { a.record(next.id) }, bg = Ink.voz(next.colorIndex), glyph = G.MIC)
        }
    }

    if (key) KeySheet(ui, a) { key = false }
    if (menu) Hoja({ menu = false }, s.title) {
        Opcion("Escuchar la original en YouTube", { menu = false; a.youtube() }, G.YOUTUBE, s.youtube?.title?.ifBlank { null } ?: "Pegá el link del video oficial")
        Opcion("Buscar la letra", { menu = false; a.findLyrics() }, detail = "Muchas vienen con el tiempo de cada renglón")
        Opcion("Pegar la letra", { menu = false; lyrics = true }, detail = "La reparto en sílabas sobre las notas")
        Opcion("Sumar pistas", { menu = false; a.addTracks() }, G.PLUS, "MIDI, partitura o audio")
        if (s.sources.any { it.role == com.juanmamix.tomasvocales.data.SourceRole.BASE }) Opcion("Separar voz e instrumentos", { menu = false; a.separate() }, detail = "En el teléfono, sin subir nada")
        if (s.score != null) Opcion("Guardar como MIDI", { menu = false; a.exportMidi() }, G.SHARE)
    }
    edit?.let { v -> VoiceSheet(s, s.voice(v.id) ?: v, a, { edit = null }) }
    if (add) AddVoiceSheet(s, a) { add = false }
    if (lyrics) LyricsSheet(a) { lyrics = false }
}

@Composable
private fun VoiceRow(s: Song, v: Voice, clock: State<Long>, inRange: Float?, muted: Boolean, open: () -> Unit, menu: () -> Unit, mute: () -> Unit, seek: (Long) -> Unit) {
    val color = Ink.voz(v.colorIndex)
    val part = s.partOf(v)
    Row(Modifier.fillMaxWidth().height(76.dp).background(Ink.fondo)) {
        Box(Modifier.tocar(open, menu)) { Capitular(v, 76.dp, Modifier.compartida("cap-${v.id}"), llenado(s, v)) }
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(Modifier.fillMaxWidth().height(38.dp).tocar(open, menu).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                T(v.name, Tipo.fila, color = if (muted) Ink.linea else Ink.texto, maxLines = 1)
                Spacer(Modifier.width(10.dp))
                val n = Songs.takesInFocus(s, v).size
                T(
                    when {
                        v.finalTake != null -> "Toma ${v.finalTake!!.number}"
                        n > 0 -> if (n == 1) "1 toma sin elegir" else "$n tomas sin elegir"
                        inRange != null && inRange < .85f -> "${Math.round((1 - inRange) * 100)} % fuera de tu rango"
                        else -> ""
                    }, Tipo.dato, Modifier.weight(1f), if (v.finalTake == null && n == 0) Ink.rubrica else Ink.tenue, maxLines = 1,
                )
            }
            Tira(clock, s.durationMs, seek, Modifier.fillMaxWidth().height(34.dp).padding(start = 14.dp)) {
                melodia(part?.notes.orEmpty(), s.durationMs, if (v.finalTake != null && !muted) color else Ink.linea)
                fuera(s)
            }
        }
        GlyphButton(if (muted) G.CLOSE else G.EAR, if (muted) "Volver a escuchar ${v.name}" else "Silenciar ${v.name}", mute, Modifier.fillMaxHeight(), if (muted) Ink.linea else Ink.tenue)
    }
}

/** Apaga lo que queda fuera del tramo elegido. */
fun androidx.compose.ui.graphics.drawscope.DrawScope.fuera(s: Song, bg: androidx.compose.ui.graphics.Color = Ink.fondo) {
    val f = s.focus ?: return; val k = size.width / s.durationMs.coerceAtLeast(1)
    drawRect(bg, size = size.copy(width = f.inMs * k), alpha = .72f)
    drawRect(bg, androidx.compose.ui.geometry.Offset(f.outMs * k, 0f), size.copy(width = (size.width - f.outMs * k).coerceAtLeast(0f)), .72f)
}

@Composable
fun JobLine(j: JobInfo, cancel: () -> Unit, dismiss: () -> Unit) {
    val st = j.status
    Column(Modifier.fillMaxWidth().background(Ink.superficie)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = Margen), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T(if (st is JobStatus.Failed) st.message else j.title, Tipo.fila, color = if (st is JobStatus.Failed) Ink.rubrica else Ink.texto, maxLines = 2)
                if (st == JobStatus.Running) T(j.label.ifBlank { "Empezando…" }, Tipo.dato, maxLines = 1)
            }
            GlyphButton(G.CLOSE, if (st == JobStatus.Running) "Cancelar" else "Cerrar", if (st == JobStatus.Running) cancel else dismiss)
        }
        if (st == JobStatus.Running) Canvas(Modifier.fillMaxWidth().height(4.dp)) { drawRect(Ink.linea.copy(alpha = .4f)); drawRect(Ink.texto, size = size.copy(width = size.width * j.fraction)) }
    }
}

/** Tono: el rango de tu voz contra el de cada parte, en el mismo teclado. */
@Composable
fun KeySheet(ui: SongUi, a: SongActions, close: () -> Unit) = Hoja(close, "Tono") {
    val s = ui.song
    val fit = ui.fit
    if (ui.range == null) {
        T("Hacé un barrido de grave a agudo y busco el tono donde todas las voces te queden cómodas.", Tipo.cuerpo, Modifier.padding(horizontal = Margen), Ink.tenue)
        Spacer(Modifier.height(12.dp))
        Tecla("Medir mi rango", { close(); a.measureRange() }, Modifier.padding(horizontal = Margen), on = true)
    } else {
        RangeChart(s, ui.range, Modifier.fillMaxWidth().padding(horizontal = Margen).height((32 + 28 * s.voices.count { s.partOf(it) != null }).dp))
        if (fit != null && (fit.transpose != s.transpose || s.voices.any { v -> (fit.octaveShifts[v.partId] ?: v.octaveShift) != v.octaveShift })) {
            Spacer(Modifier.height(16.dp))
            Tecla(
                "Ajustar a mi voz: ${pct(fit.comfortBefore)} → ${pct(fit.comfortAfter)} cómodo", a.applyFit,
                Modifier.fillMaxWidth().padding(horizontal = Margen), on = true, height = 56.dp,
            )
        } else if (fit != null) T(if (fit.stillOut.isEmpty()) "Este es el mejor tono para tu voz." else "Es el mejor tono posible. Alguna nota te va a quedar justa.", Tipo.cuerpo, Modifier.padding(horizontal = Margen, vertical = 12.dp))
    }
    Spacer(Modifier.height(16.dp))
    Paso("Toda la canción", if (s.transpose == 0) "original" else "%+d semitonos".format(s.transpose), { a.setKey(s.transpose - 1) }, { a.setKey(s.transpose + 1) }, s.transpose > -12, s.transpose < 12)
    for (v in s.voices) if (s.partOf(v) != null) Paso(v.name, if (v.octaveShift == 0) "su octava" else "%+d octava%s".format(v.octaveShift, if (kotlin.math.abs(v.octaveShift) > 1) "s" else ""), { a.setOctave(v.id, v.octaveShift - 1) }, { a.setOctave(v.id, v.octaveShift + 1) }, v.octaveShift > -2, v.octaveShift < 2, v)
    if (s.voices.any { it.activeTakes.isNotEmpty() }) T("Las tomas ya grabadas quedan en el tono en que las cantaste.", Tipo.dato, Modifier.padding(horizontal = Margen, vertical = 12.dp))
    Spacer(Modifier.height(16.dp))
}

private fun pct(f: Float) = "${Math.round(f * 100)} %"

@Composable
private fun Paso(name: String, value: String, down: () -> Unit, up: () -> Unit, canDown: Boolean, canUp: Boolean, v: Voice? = null) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(start = if (v == null) Margen else 0.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (v != null) { Capitular(v, 52.dp); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) { T(name, Tipo.fila, maxLines = 1); T(value, Tipo.dato) }
        GlyphButton(G.DOWN, "Bajar $name", down, enabled = canDown); GlyphButton(G.UP, "Subir $name", up, enabled = canUp)
    }
}

@Composable
fun RangeChart(s: Song, r: VocalRange, modifier: Modifier) {
    val tm = androidx.compose.ui.text.rememberTextMeasurer()
    val rows = s.voices.mapNotNull { v -> s.partOf(v)?.notes?.takeIf { it.isNotEmpty() }?.let { n -> Triple(v, n.minOf { it.pitch } + s.transposeOf(v), n.maxOf { it.pitch } + s.transposeOf(v)) } }
    val names = remember(r) { runCatching { NoteNames.of(r.low) to NoteNames.of(r.high) }.getOrDefault("" to "") }
    Canvas(modifier) {
        val lo = (listOf(r.low) + rows.map { it.second }).min() - 2; val hi = (listOf(r.high) + rows.map { it.third }).max() + 2
        fun x(m: Int) = (m - lo) / (hi - lo).toFloat() * size.width
        val top = 24.dp.toPx()
        drawRect(Ink.alta, androidx.compose.ui.geometry.Offset(x(r.low), top), androidx.compose.ui.geometry.Size(x(r.high) - x(r.low), size.height - top))
        drawRect(Ink.linea.copy(alpha = .55f), androidx.compose.ui.geometry.Offset(x(r.comfortLow), top), androidx.compose.ui.geometry.Size(x(r.comfortHigh) - x(r.comfortLow), size.height - top))
        val a = tm.measure(names.first, Tipo.dato); val b = tm.measure(names.second, Tipo.dato)
        drawText(a, topLeft = androidx.compose.ui.geometry.Offset(x(r.low), 0f)); drawText(b, topLeft = androidx.compose.ui.geometry.Offset(x(r.high) - b.size.width, 0f))
        rows.forEachIndexed { i, (v, l, h) ->
            val y = top + 8.dp.toPx() + i * 28.dp.toPx()
            drawRect(Ink.voz(v.colorIndex), androidx.compose.ui.geometry.Offset(x(l), y), androidx.compose.ui.geometry.Size(maxOf(4f, x(h) - x(l)), 14.dp.toPx()))
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawText(l: androidx.compose.ui.text.TextLayoutResult, topLeft: androidx.compose.ui.geometry.Offset) =
    with(androidx.compose.ui.text.TextPainter) { drawContext.canvas.save(); drawContext.canvas.translate(topLeft.x, topLeft.y); paint(drawContext.canvas, l); drawContext.canvas.restore() }

@Composable
private fun VoiceSheet(s: Song, v: Voice, a: SongActions, close: () -> Unit) {
    var name by remember(v.id) { mutableStateOf(v.name) }
    var ini by remember(v.id) { mutableStateOf(v.initial) }
    var del by remember { mutableStateOf(false) }
    Hoja({ if (name.isNotBlank()) a.editVoice(v.copy(name = name.trim(), initial = ini.ifBlank { name.take(1) }.take(2))); close() }, v.name) {
        Row(Modifier.padding(horizontal = Margen), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Campo(name, { name = it }, "Nombre", Modifier.weight(1f)); Campo(ini, { ini = it.take(2) }, "Inicial", Modifier.width(76.dp))
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth().height(48.dp)) {
            Ink.voces.forEachIndexed { i, c -> Box(Modifier.weight(1f).fillMaxHeight().background(c).clickable { a.editVoice(v.copy(name = name, initial = ini, colorIndex = i)) }, contentAlignment = Alignment.Center) { if (i == v.colorIndex) Glyph(G.CHECK, Ink.fondo) } }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.padding(horizontal = 8.dp)) { GlyphButton(G.UP, "Subir en la lista", { a.move(v.id, -1) }); GlyphButton(G.DOWN, "Bajar en la lista", { a.move(v.id, 1) }) }
        if (s.sources.any { it.voiceId == v.id } && v.partId == null) Opcion("Sacar las notas de la pista", { a.transcribe(v.id); close() }, detail = "Escucho el audio y escribo la melodía")
        Opcion("Doblar esta voz", { a.duplicateVoice(v.id); close() }, G.PLUS, "Otra fila con la misma melodía, para cantarla dos veces")
        Opcion("Quitar voz", { del = true }, G.TRASH, danger = true)
    }
    if (del) Confirmar("¿Quitar ${v.name}?", if (v.takes.isEmpty()) null else "Se borran también sus ${v.takes.size} tomas.", "Quitar", { a.removeVoice(v.id); close() }, { del = false }, danger = true)
}

@Composable
private fun AddVoiceSheet(s: Song, a: SongActions, close: () -> Unit) {
    var name by remember { mutableStateOf("") }
    Hoja(close, "Agregar voz", pie = { Banda("Agregar", { a.addVoice(name.trim(), name.trim().take(1).uppercase()); close() }, enabled = name.isNotBlank()) }) {
        val sug = listOf("Soprano" to "S", "Mezzo" to "Mz", "Contralto" to "C", "Tenor" to "T", "Barítono" to "Br", "Bajo" to "B", "Percusión" to "P").filter { (n, _) -> s.voices.none { it.name == n } }
        for (row in sug.chunked(2)) Row(Modifier.fillMaxWidth().padding(horizontal = Margen, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            row.forEach { (n, i) -> Tecla(n, { a.addVoice(n, i); close() }, Modifier.weight(1f)) }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
        Spacer(Modifier.height(16.dp))
        Campo(name, { name = it }, "U otro nombre", Modifier.padding(horizontal = Margen))
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun LyricsSheet(a: SongActions, close: () -> Unit) {
    var text by remember { mutableStateOf("") }
    Hoja(close, "La letra", pie = { Banda("Poner la letra", { a.pasteLyrics(text); close() }, enabled = text.isNotBlank()) }) {
        T("Un renglón por frase. Si pegás un .lrc con tiempos, los respeto.", Tipo.cuerpo, Modifier.padding(horizontal = Margen), Ink.tenue)
        Spacer(Modifier.height(12.dp))
        Campo(text, { text = it }, "Letra", Modifier.padding(horizontal = Margen), lines = 7)
        Spacer(Modifier.height(20.dp))
    }
}
