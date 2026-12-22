package com.juanmamix.tomasvocales.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.juanmamix.tomasvocales.data.GuidePreset
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.Voice
import com.juanmamix.tomasvocales.music.NoteNames
import com.juanmamix.tomasvocales.music.TimedLine
import com.juanmamix.tomasvocales.record.RecPhase
import com.juanmamix.tomasvocales.record.RecState
import com.juanmamix.tomasvocales.record.TakeWarnings as W

data class RecordUi(
    val song: Song, val voice: Voice, val rec: RecState, val lines: List<TimedLine>,
    val preset: GuidePreset, val metronome: Boolean, val countIn: Int, val startMs: Long = 0, val permission: Boolean = true,
    /** Ensayando: suena su voz, se ve la afinación y no se graba. [backing]: con el resto de fondo. */
    val rehearsing: Boolean = false, val backing: Boolean = false,
)

class RecordActions(
    val back: () -> Unit = {}, val start: () -> Unit = {}, val stop: () -> Unit = {}, val discard: () -> Unit = {},
    val preset: (GuidePreset) -> Unit = {}, val metronome: (Boolean) -> Unit = {}, val countIn: (Int) -> Unit = {}, val from: (Long) -> Unit = {},
    val calibrate: () -> Unit = {}, val askPermission: () -> Unit = {}, val listen: () -> Unit = {}, val again: () -> Unit = {}, val makeFinal: () -> Unit = {},
    val rehearse: (Boolean) -> Unit = {}, val backing: (Boolean) -> Unit = {}, val jump: (Long) -> Unit = {},
)

private val Velo = Ink.fondo.copy(alpha = .86f)

@Composable
fun RecordScreen(ui: RecordUi, clock: State<Long>, trail: () -> List<PitchPoint>, a: RecordActions, camera: @Composable (Modifier) -> Unit) {
    val s = ui.song; val v = ui.voice; val color = Ink.voz(v.colorIndex); val part = s.partOf(v); val tr = s.transposeOf(v)
    val phase = ui.rec.phase
    val live = phase == RecPhase.RECORDING || phase == RecPhase.COUNT_IN
    var options by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf(false) }

    androidx.activity.compose.BackHandler(enabled = live || phase == RecPhase.SAVING) { if (live) leave = true }

    val ensayo = ui.rehearsing
    BoxWithConstraints(Modifier.fillMaxSize().background(Ink.hondo)) {
        // En pantallas bajas o con letra grande cede el pentagrama: los botones de abajo nunca se corren.
        val rollo = (maxHeight - 340.dp - (200 * androidx.compose.ui.platform.LocalDensity.current.fontScale).dp).coerceIn(84.dp, 188.dp)
        if (ui.permission) camera(Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize()) {
            // Atril: pegado a la cámara, para que leer la nota sea mirar al lente.
            Column(Modifier.fillMaxWidth().background(Velo).windowInsetsPadding(WindowInsets.statusBars)) {
                Row(Modifier.fillMaxWidth().height(88.dp), verticalAlignment = Alignment.CenterVertically) {
                    Capitular(v, 88.dp, Modifier.compartida("cap-${v.id}"), fill = if (live || ensayo) 1f else llenado(v))
                    if ((live || ensayo) && part != null) Afinador(ui, clock, Modifier.weight(1f).padding(horizontal = 16.dp))
                    else {
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            T(v.name, Tipo.accion, maxLines = 1)
                            T(ui.rec.route?.let { if (it.isHeadphones) it.label else "Ponete los auriculares" } ?: "Buscando auriculares…", Tipo.dato, color = if (ui.rec.route?.isHeadphones == false) Ink.rubrica else Ink.tenue, maxLines = 1)
                        }
                    }
                    if (!live) GlyphButton(G.CLOSE, "Cerrar", a.back)
                }
                if (part != null) PianoRoll(part, tr, s.score?.beats.orEmpty(), clock, trail, color, Modifier.fillMaxWidth().height(rollo))
                Letra(ui.lines, clock, color, Modifier.fillMaxWidth().padding(start = Margen, end = Margen, top = 10.dp, bottom = 14.dp).height((if (part != null) 62.dp else 100.dp) * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)), withNext = true)
            }
            if (!live && !ensayo && !ui.rec.calibrated && ui.rec.route?.isHeadphones == true) Aviso("Estos auriculares no están calibrados: la toma puede quedar corrida.", a.calibrate, Ink.rubrica, "Calibrar")
            Spacer(Modifier.weight(1f))

            if (ensayo) Column(Modifier.fillMaxWidth().background(Velo)) {
                Riel(listOf(false to "Solo ${v.name}", true to "Con el resto"), ui.backing, a.backing)
                Tira(clock, s.durationMs, a.jump, Modifier.fillMaxWidth().height(44.dp).semantics { contentDescription = "Saltar a otra parte" }) { melodia(part?.notes.orEmpty(), s.durationMs, color); fuera(s, Ink.hondo) }
                Vumetro(ui.rec.level, Modifier.fillMaxWidth().height(6.dp))
            } else if (!live) Column(Modifier.fillMaxWidth().background(Velo)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).background(Ink.alta).clickable(enabled = ui.permission && phase != RecPhase.SAVING && phase != RecPhase.PREPARING, role = androidx.compose.ui.semantics.Role.Button) { a.rehearse(true) }.padding(horizontal = Margen, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        T(if (ui.rec.lap == null) "Escuchar y ensayar" else "Seguir ensayando", Tipo.fila, maxLines = 1)
                        T(ui.rec.lap?.tuning?.let { "La última vuelta te salió $it % afinada" } ?: "Suena solo ${v.name}. No se graba.", Tipo.dato, maxLines = 1)
                    }
                    Glyph(G.EAR)
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { options = true }.padding(horizontal = Margen), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        T("Escuchás: ${nombre(ui.preset).lowercase()}", Tipo.fila, maxLines = 1)
                        T((if (ui.startMs > 0 && ui.startMs != s.focus?.inMs) "Desde ${reloj(ui.startMs)}" else if (s.focus != null) "Solo «${s.focus!!.name}»" else "Desde el principio") + " · cuenta ${ui.countIn}" + if (ui.metronome) " · metrónomo" else "", Tipo.dato)
                    }
                    Glyph(G.MIX, Ink.tenue)
                }
                Vumetro(ui.rec.level, Modifier.fillMaxWidth().height(6.dp))
            }
            Row(Modifier.fillMaxWidth().background(Velo).sobreLaBarra().padding(start = Margen, end = Margen, top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val t by remember { derivedStateOf { reloj(clock.value) } }
                    T(t, Tipo.lejos)
                    if (ensayo) T(textoEnsayo(ui), Tipo.dato, maxLines = 3, color = Ink.texto)
                    else T(when {
                        phase == RecPhase.RECORDING && ui.rec.level < .004f -> "No te escucho"
                        phase == RecPhase.SAVING -> "Guardando la toma…"
                        phase == RecPhase.PREPARING -> "Preparando…"
                        phase == RecPhase.ERROR -> ui.rec.error ?: "Algo falló"
                        !live && ui.rec.error != null -> ui.rec.error
                        s.focus != null -> "hasta ${reloj(s.focus!!.outMs)} · ${s.focus!!.name}"
                        else -> "de ${reloj(s.durationMs)}"
                    }, Tipo.dato, maxLines = 3, color = if (!live && ui.rec.error != null || phase == RecPhase.RECORDING && ui.rec.level < .004f) Ink.rubrica else Ink.tenue)
                }
                if (ensayo) { Tecla("Parar", { a.rehearse(false) }, glyph = G.PAUSE, height = 88.dp); Spacer(Modifier.width(8.dp)) }
                BotonGrabar(live, enabled = ui.permission && (ui.rec.cameraReady || ui.rec.error != null) && phase != RecPhase.SAVING && (ensayo || phase != RecPhase.PREPARING), if (live) a.stop else a.start)
            }
        }
        if (live) Box(Modifier.fillMaxSize().border(if (phase == RecPhase.RECORDING) 8.dp else 2.dp, Ink.rubrica))
        if (phase == RecPhase.COUNT_IN) Cuenta(ui.rec.countdown, a.discard)
        if (!ui.permission) Column(Modifier.align(Alignment.Center).padding(Margen).background(Ink.superficie).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            T("Necesito cámara y micrófono para grabarte", Tipo.accion); Tecla("Dar permiso", a.askPermission, on = true)
        }
        if (phase == RecPhase.SAVED) Guardada(ui, a, Modifier.align(Alignment.BottomCenter))
    }

    if (options) Hoja({ options = false }, "Qué escuchás", pie = { Banda("Listo", { options = false }) }) {
        for (p in GuidePreset.entries) {
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable { a.preset(p) }.background(if (p == ui.preset) Ink.alta else Color.Transparent).padding(horizontal = Margen), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { T(nombre(p), Tipo.fila); T(detalle(p), Tipo.dato) }
                if (p == ui.preset) Glyph(G.CHECK)
            }
        }
        Interruptor("Metrónomo durante toda la toma", ui.metronome, a.metronome)
        T("Pulsos de cuenta antes de entrar", Tipo.dato, Modifier.padding(horizontal = Margen, vertical = 8.dp))
        Riel(listOf(2 to "2", 3 to "3", 4 to "4", 8 to "8"), ui.countIn, a.countIn, Modifier.padding(horizontal = Margen))
        T("Empezar desde ${reloj(ui.startMs)}", Tipo.dato, Modifier.padding(start = Margen, end = Margen, top = 16.dp, bottom = 8.dp))
        val c = remember(ui.startMs) { mutableStateOf(ui.startMs) }
        Tira(c, s.durationMs, a.from, Modifier.fillMaxWidth().height(56.dp).background(Ink.hondo).padding(horizontal = 0.dp), Ink.rubrica) { melodia(part?.notes.orEmpty(), s.durationMs, color); fuera(s, Ink.hondo) }
        Spacer(Modifier.height(20.dp))
    }
    if (leave) Confirmar("¿Descartar esta toma?", "Si la querés guardar, tocá Cancelar y después el botón de detener.", "Descartar", a.discard, { leave = false }, danger = true)
}

/** Una sola frase: qué hacer ahora o cómo salió la vuelta anterior. */
private fun textoEnsayo(ui: RecordUi): String {
    val lap = ui.rec.lap
    return when {
        ui.rec.route?.isHeadphones == false -> "Sin auriculares no puedo medirte: el micrófono escucha la guía"
        lap?.tuning != null && lap.tuning >= 80 -> "Vuelta anterior: ${lap.tuning} % afinada. ¡Grabala!"
        lap?.tuning != null -> "Vuelta anterior: ${lap.tuning} % afinada"
        lap != null -> "Cantá encima y te digo cómo sale"
        else -> "Escuchá primero y cantá cuando quieras. No se graba."
    }
}

fun nombre(p: GuidePreset) = when (p) {
    GuidePreset.MY_LINE -> "Solo mi línea"
    GuidePreset.MY_LINE_AND_BASE -> "Mi línea y la base"
    GuidePreset.RECORDED_CHOIR -> "El coro que ya grabé"
    GuidePreset.EVERYTHING -> "Todo junto"
}
private fun detalle(p: GuidePreset) = when (p) {
    GuidePreset.MY_LINE -> "Para aprenderla"
    GuidePreset.MY_LINE_AND_BASE -> "Tu melodía adelante, el resto atrás"
    GuidePreset.RECORDED_CHOIR -> "Tus otras voces, y tu línea bajita"
    GuidePreset.EVERYTHING -> "Guía, base y voces grabadas"
}

/** Nota objetivo enorme y una sola indicación. Se lee a un metro. */
@Composable
private fun Afinador(ui: RecordUi, clock: State<Long>, modifier: Modifier) {
    val v = ui.voice; val tr = ui.song.transposeOf(v); val notes = ui.song.partOf(v)?.notes.orEmpty()
    val note by remember(notes) { derivedStateOf { val t = clock.value; notes.firstOrNull { t < it.endMs } } }
    val sounding by remember(notes) { derivedStateOf { val t = clock.value; note?.let { t >= it.startMs } ?: false } }
    val target = note?.let { it.pitch + tr }
    val p = ui.rec.pitch
    val diff = if (target != null && p != null && sounding) fold(p.midi, target.toFloat()) - target else null
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        T(target?.let { runCatching { NoteNames.of(it) }.getOrDefault("") } ?: "", Tipo.nota.copy(fontSize = 64.sp, lineHeight = 72.sp), Modifier.weight(1f), if (sounding) Ink.texto else Ink.linea, maxLines = 1)
        T(when { diff == null -> ""; diff < -.4f -> "Subí ↑"; diff > .4f -> "Bajá ↓"; else -> "Ahí" }, Tipo.lejos.copy(fontSize = 40.sp), color = if (diff != null && kotlin.math.abs(diff) <= .4f) Ink.voz(v.colorIndex) else Ink.texto, maxLines = 1)
    }
}

@Composable
private fun BotonGrabar(live: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val f by androidx.compose.animation.core.animateFloatAsState(if (live) 1f else 0f, tween(200, easing = Curva), label = "rec")
    Box(Modifier.size(88.dp).clickable(enabled = enabled, onClick = onClick).semantics { contentDescription = if (live) "Detener" else "Grabar" }.drawBehind {
        val c = if (enabled) Ink.rubrica else Ink.linea
        drawRect(if (live) Ink.texto else c)
        val m = 22.dp.toPx() + 6.dp.toPx() * f
        if (!live) drawCircle(Ink.texto, size.width / 2 - m) else drawRect(c, Offset(m, m), Size(size.width - 2 * m, size.height - 2 * m))
    })
}

@Composable
private fun Cuenta(n: Int, cancel: () -> Unit) {
    val a = remember(n) { Animatable(1.25f) }
    LaunchedEffect(n) { a.animateTo(1f, tween(260, easing = Curva)) }
    Box(Modifier.fillMaxSize().clickable(indication = null, interactionSource = null, onClick = cancel), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (n > 0) T("$n", Tipo.titulo.copy(fontSize = (280 * a.value).sp, lineHeight = 300.sp))
            T("Tocá para cancelar", Tipo.dato, color = Ink.texto)
        }
    }
}

@Composable
fun Vumetro(level: Float, modifier: Modifier) = Canvas(modifier) {
    val db = if (level < 1e-5f) 0f else ((20 * kotlin.math.log10(level) + 60) / 60).coerceIn(0f, 1f)
    drawRect(Ink.linea.copy(alpha = .3f)); drawRect(if (db > .97f) Ink.rubrica else Ink.texto, size = Size(size.width * db, size.height))
}

@Composable
private fun Guardada(ui: RecordUi, a: RecordActions, modifier: Modifier) {
    val t = ui.rec.saved
    Column(modifier.fillMaxWidth().background(Ink.superficie)) {
        Row(Modifier.fillMaxWidth().padding(Margen), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T("Toma ${t?.number ?: ""}", Tipo.titulo2)
                T(t?.tuning?.let { "$it % afinada" } ?: "Guardada", Tipo.cuerpo, color = Ink.tenue)
                t?.warnings?.mapNotNull(::avisoToma)?.forEach { T(it, Tipo.dato, Modifier.padding(top = 4.dp), Ink.rubrica) }
            }
        }
        Row(Modifier.fillMaxWidth().sobreLaBarra().height(IntrinsicSize.Min)) {
            for ((label, act, on) in listOf(Triple("Otra vez", a.again, 0), Triple("Escuchar", a.listen, 0), Triple("Es la final", a.makeFinal, 1)))
                MediaBanda(label, if (on == 1) Ink.voz(ui.voice.colorIndex) else Ink.alta, if (on == 1) Ink.fondo else Ink.texto, act)
        }
    }
}

fun avisoToma(w: String): String? = when (w) {
    W.NO_VIDEO -> "Quedó solo el audio: el video falló"
    W.SHORT_VIDEO -> "El video se cortó antes que la voz"
    W.NO_TIMESTAMPS -> "La sincronía es aproximada: escuchala antes de elegirla"
    W.ROUTE_CHANGED -> "Cambiaron los auriculares a mitad de la toma"
    W.HEADPHONES_UNPLUGGED -> "Se desconectaron los auriculares"
    W.FOCUS_LOST -> "Otra app o una llamada la interrumpió"
    W.DISK_FULL -> "Se llenó la memoria del teléfono"
    W.MIC_FAILED -> "El micrófono dejó de responder"
    W.AUDIO_FAILED -> "Se cortó el sonido de la guía"
    W.UNDERRUN -> "La guía se entrecortó: revisá la sincronía"
    W.SILENT -> "No se escuchó tu voz: revisá el micrófono"
    W.CLIPPED -> "La voz satura: alejate un poco"
    W.NOT_CALIBRATED -> "Grabada sin calibrar estos auriculares"
    W.NO_HEADPHONES -> "Sin auriculares: se cuela la guía"
    W.CLOCK_DRIFT -> "Puede correrse un poco hacia el final"
    W.RECOVERED -> "Recuperada después de un cierre inesperado"
    else -> null
}
