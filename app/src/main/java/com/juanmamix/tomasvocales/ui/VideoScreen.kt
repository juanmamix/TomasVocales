package com.juanmamix.tomasvocales.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.juanmamix.tomasvocales.data.Aspect
import com.juanmamix.tomasvocales.data.Framing
import com.juanmamix.tomasvocales.data.SilentMode
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.Template
import com.juanmamix.tomasvocales.data.VideoLayout
import com.juanmamix.tomasvocales.jobs.JobInfo
import com.juanmamix.tomasvocales.jobs.JobStatus
import com.juanmamix.tomasvocales.video.Cell
import com.juanmamix.tomasvocales.video.GridLayouts

data class VideoUi(val song: Song, val playing: Boolean = false, val job: JobInfo? = null)

class VideoActions(
    val back: () -> Unit = {}, val play: () -> Unit = {}, val seek: (Long) -> Unit = {}, val layout: ((VideoLayout) -> VideoLayout) -> Unit = {},
    val swap: (String, String) -> Unit = { _, _ -> }, val framing: (String, Framing) -> Unit = { _, _ -> }, val export: () -> Unit = {}, val cancel: () -> Unit = {},
    val watch: (String) -> Unit = {}, val share: (String) -> Unit = {}, val dismiss: () -> Unit = {}, val record: (String) -> Unit = {}, val parts: () -> Unit = {},
)

@Composable
fun VideoScreen(ui: VideoUi, clock: State<Long>, a: VideoActions, preview: @Composable (Modifier) -> Unit) {
    val s = ui.song; val l = s.layout
    val voices = s.videoOrder().filter { it.finalTake != null }
    var frame by remember { mutableStateOf<String?>(null) }
    var warn by remember { mutableStateOf(false) }
    val missing = s.voices.filter { it.finalTake == null }

    val job = ui.job
    if (job != null) { Exportando(ui, job, a); return }

    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1.15f).background(Ink.hondo), contentAlignment = Alignment.Center) {
            val ar = l.aspect.w.toFloat() / l.aspect.h
            val w = minOf(maxWidth, maxHeight * ar); val h = w / ar
            Box(Modifier.size(w, h).background(Ink.superficie)) {
                preview(Modifier.fillMaxSize())
                Celdas(s, l, voices.map { it.id }, clock, frame, { frame = if (frame == it) null else it }, a, Modifier.fillMaxSize())
            }
            Box(Modifier.align(Alignment.TopStart).padding(top = 28.dp).background(Ink.fondo)) { GlyphButton(G.BACK, "Volver", a.back) }
        }
        Row(Modifier.fillMaxWidth().height(48.dp).background(Ink.superficie), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(if (ui.playing) G.PAUSE else G.PLAY, if (ui.playing) "Pausar" else "Ver", a.play)
            Tira(clock, s.durationMs, a.seek, Modifier.weight(1f).height(48.dp).padding(vertical = 10.dp)) { melodia(s.score?.parts?.firstOrNull()?.notes.orEmpty(), s.durationMs, Ink.linea); fuera(s, Ink.superficie) }
            Spacer(Modifier.width(Margen))
        }
        val f = frame
        val fv = s.voice(f)
        if (f != null && fv?.finalTake != null) Row(Modifier.fillMaxWidth().background(Ink.voz(fv.colorIndex)).padding(start = Margen), verticalAlignment = Alignment.CenterVertically) {
            T("${fv.name}: arrastrá y pellizcá para encuadrar", Tipo.fila, Modifier.weight(1f), Ink.fondo, maxLines = 2)
            GlyphButton(G.RESTORE, "Volver al encuadre original", { a.framing(f, Framing()) }, color = Ink.fondo); GlyphButton(G.CHECK, "Listo", { frame = null }, color = Ink.fondo)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Margen), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((asp, name) in listOf(Aspect.VERTICAL to "Vertical", Aspect.PORTRAIT_4_5 to "4:5", Aspect.SQUARE to "Cuadrado", Aspect.WIDE to "Horizontal")) Silueta(name, asp == l.aspect, Modifier.weight(1f), asp, l.copy(aspect = asp), voices.map { it.id }) { a.layout { it.copy(aspect = asp) } }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = Margen), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((t, name) in listOf(Template.GRID to "Grilla", Template.LEAD to "Solista", Template.STRIPS to "Franjas", Template.ENTRANCES to "Entradas")) Silueta(name, t == l.template, Modifier.weight(1f), l.aspect, l.copy(template = t), voices.map { it.id }) { a.layout { it.copy(template = t) } }
            }
            if (l.template == Template.LEAD && voices.isNotEmpty()) Riel(voices.map { it.id to it.initial }, l.leadVoiceId ?: voices.first().id, { id -> a.layout { it.copy(leadVoiceId = id) } }, Modifier.padding(horizontal = Margen))
            if (l.template == Template.ENTRANCES) T("Cada celda aparece cuando esa voz empieza a cantar.", Tipo.dato, Modifier.padding(horizontal = Margen))
            Opcion(s.focus?.let { "Solo «${it.name}»" } ?: "Toda la canción", a.parts, G.LOOP, s.focus?.let { "${reloj(it.inMs)} a ${reloj(it.outMs)} · tocá para cambiar de parte" } ?: "${reloj(s.durationMs)} · tocá para hacer un video corto")
            Column {
                Interruptor("Letra sincronizada", l.showLyrics, { v -> a.layout { it.copy(showLyrics = v) } })
                Interruptor("Título al empezar", l.showTitle, { v -> a.layout { it.copy(showTitle = v) } })
                Interruptor("Inicial de cada voz", l.showInitials, { v -> a.layout { it.copy(showInitials = v) } })
                Interruptor("Separar las celdas", l.gap > 0, { v -> a.layout { it.copy(gap = if (v) 8 else 0) } })
            }
            T("Cuando una voz calla", Tipo.dato, Modifier.padding(horizontal = Margen))
            Riel(listOf(SilentMode.PLATE to "Su inicial", SilentMode.DIM to "En penumbra", SilentMode.ALWAYS to "Se la ve igual"), l.silentMode, { v -> a.layout { it.copy(silentMode = v) } }, Modifier.padding(horizontal = Margen))
            T("Calidad", Tipo.dato, Modifier.padding(horizontal = Margen))
            Riel(listOf(720 to "720 · rápido", 1080 to "1080 · mejor"), l.quality, { v -> a.layout { it.copy(quality = v) } }, Modifier.padding(horizontal = Margen))
            T("Mantené apretada una celda para cambiarla de lugar; tocala para encuadrarla.", Tipo.dato, Modifier.padding(start = Margen, end = Margen, bottom = 16.dp))
        }
        Banda("Exportar video", { if (missing.isEmpty()) a.export() else warn = true }, enabled = voices.isNotEmpty(), glyph = G.SHARE)
    }
    if (warn) Confirmar("Falta${if (missing.size > 1) "n" else ""} ${lista(missing.map { it.name })}", "El video sale con las ${voices.size} voces que ya tienen toma final.", "Exportar igual", a.export, { warn = false })
}

private fun lista(l: List<String>) = if (l.size < 2) l.joinToString() else l.dropLast(1).joinToString(", ") + " y " + l.last()

@Composable
private fun Silueta(name: String, on: Boolean, modifier: Modifier, asp: Aspect, l: VideoLayout, ids: List<String>, onClick: () -> Unit) {
    Column(modifier.background(if (on) Ink.texto else Ink.superficie).clickable(onClick = onClick).padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val cells = remember(l, ids) { celdas(l, ids.ifEmpty { listOf("1", "2", "3", "4") }) }
        val h = 44.dp; val ar = asp.w.toFloat() / asp.h
        Box(Modifier.height(h), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(minOf(h * ar, 60.dp), minOf(h, 60.dp / ar))) {
                val c = if (on) Ink.fondo else Ink.tenue; val g = 1.5.dp.toPx()
                cells.forEachIndexed { i, k ->
                    // En «Entradas» las celdas se van sumando.
                    val alpha = if (l.template == Template.ENTRANCES) (1f - i * .22f).coerceAtLeast(.2f) else 1f
                    drawRect(c, Offset(k.x * size.width + g / 2, k.y * size.height + g / 2), Size(k.w * size.width - g, k.h * size.height - g), alpha)
                }
            }
        }
        T(name, Tipo.dato, color = if (on) Ink.fondo else Ink.texto, maxLines = 1)
    }
}

private fun celdas(l: VideoLayout, ids: List<String>): List<Cell> = runCatching { GridLayouts.cells(l, ids) }.getOrElse {
    val cols = kotlin.math.ceil(kotlin.math.sqrt(ids.size.toDouble())).toInt().coerceAtLeast(1); val rows = (ids.size + cols - 1) / cols
    ids.mapIndexed { i, id -> Cell(id, (i % cols) / cols.toFloat(), (i / cols) / rows.toFloat(), 1f / cols, 1f / rows) }
}

/** Capa táctil sobre la vista previa: intercambiar y encuadrar. */
@Composable
private fun Celdas(s: Song, l: VideoLayout, ids: List<String>, clock: State<Long>, frame: String?, onTap: (String) -> Unit, a: VideoActions, modifier: Modifier) {
    val cells = remember(l, ids) { celdas(l, ids) }
    var drag by remember { mutableStateOf<String?>(null) }
    var at by remember { mutableStateOf(Offset.Zero) }
    val song by rememberUpdatedState(s)
    fun hit(o: Offset, w: Int, h: Int) = cells.firstOrNull { o.x / w >= it.x && o.x / w < it.x + it.w && o.y / h >= it.y && o.y / h < it.y + it.h }?.voiceId
    Canvas(
        modifier.pointerInput(cells) { detectTapGestures { o -> hit(o, size.width, size.height)?.let(onTap) } }
            .then(if (frame == null) Modifier.pointerInput(cells) {
                detectDragGesturesAfterLongPress(onDragStart = { at = it; drag = hit(it, size.width, size.height) }, onDragCancel = { drag = null }, onDragEnd = {
                    val to = hit(at, size.width, size.height); val from = drag; if (from != null && to != null && from != to) a.swap(from, to); drag = null
                }) { c, d -> c.consume(); at += d }
            } else Modifier.pointerInput(cells, frame) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val k = cells.firstOrNull { it.voiceId == frame } ?: return@detectTransformGestures
                    val f = song.voice(frame)?.finalTake?.framing ?: return@detectTransformGestures
                    val z = (f.zoom * zoom).coerceIn(1f, 4f)
                    a.framing(frame, Framing(z, (f.cx - pan.x / (k.w * size.width) / z).coerceIn(0f, 1f), (f.cy - pan.y / (k.h * size.height) / z).coerceIn(0f, 1f)))
                }
            }),
    ) {
        for (k in cells) {
            val c = Ink.voz(s.voice(k.voiceId)?.colorIndex ?: 0)
            val o = Offset(k.x * size.width, k.y * size.height); val z = Size(k.w * size.width, k.h * size.height)
            if (k.voiceId == frame) drawRect(c, o, z, style = Stroke(6.dp.toPx())) else if (frame != null) drawRect(Ink.fondo, o, z, .6f)
            if (drag != null && k.voiceId != drag && hit(at, size.width.toInt(), size.height.toInt()) == k.voiceId) drawRect(Ink.texto, o, z, style = Stroke(6.dp.toPx()))
        }
        drag?.let { d -> val c = Ink.voz(s.voice(d)?.colorIndex ?: 0); val r = 36.dp.toPx(); drawRect(c, at - Offset(r, r), Size(2 * r, 2 * r), .9f) }
    }
}

/** Exportando: la grilla se llena de tinta. */
@Composable
private fun Exportando(ui: VideoUi, j: JobInfo, a: VideoActions) {
    val s = ui.song; val st = j.status
    val voices = s.videoOrder().filter { it.finalTake != null }
    Column(Modifier.fillMaxSize()) {
        Encabezado(when (st) { is JobStatus.Done -> "Tu coro está listo"; is JobStatus.Failed -> "No salió"; else -> "Armando el video" }, a.back, s.title)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(Margen), contentAlignment = Alignment.Center) {
            val ar = s.layout.aspect.w.toFloat() / s.layout.aspect.h; val w = minOf(maxWidth, maxHeight * ar); val h = w / ar
            Box(Modifier.size(w, h)) {
                celdas(s.layout, voices.map { it.id }).forEachIndexed { i, k ->
                    val v = s.voice(k.voiceId)!!
                    val f = if (st is JobStatus.Done) 1f else if (st is JobStatus.Failed) 0f else (j.fraction * voices.size - i).coerceIn(0f, 1f)
                    CeldaTinta(v.initial, Ink.voz(v.colorIndex), f, Modifier.padding(start = w * k.x, top = h * k.y).size(w * k.w, h * k.h).padding(1.dp))
                }
            }
        }
        when (st) {
            is JobStatus.Running -> {
                Row(Modifier.padding(horizontal = Margen, vertical = 12.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) { T("${(j.fraction * 100).toInt()} %", Tipo.lejos); T(j.label, Tipo.cuerpo, Modifier.padding(bottom = 6.dp), Ink.tenue, maxLines = 2) }
                T("Podés salir de la app: te queda la notificación.", Tipo.dato, Modifier.padding(horizontal = Margen)); Spacer(Modifier.height(16.dp))
                Banda("Cancelar", a.cancel, bg = Ink.superficie, fg = Ink.texto)
            }
            is JobStatus.Failed -> { T(st.message, Tipo.cuerpo, Modifier.padding(Margen), Ink.rubrica); Banda("Volver a la edición", a.dismiss) }
            is JobStatus.Done -> {
                T("Está en tu galería, en Películas / TomasVocales.", Tipo.cuerpo, Modifier.padding(Margen), Ink.tenue)
                Row(Modifier.fillMaxWidth().height(56.dp)) { Tecla("Verlo", { a.watch(st.result ?: "") }, Modifier.weight(1f), glyph = G.PLAY, height = 56.dp); Tecla("Seguir editando", a.dismiss, Modifier.weight(1f), height = 56.dp) }
                Banda("Compartir", { a.share(st.result ?: "") }, glyph = G.SHARE)
            }
        }
    }
}
