package com.juanmamix.tomasvocales.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.music.TimedLine
import kotlin.math.abs

/** Reloj de pantalla: lee [now] una vez por cuadro mientras [running]. Se consume dentro de draw, sin recomponer. */
@Composable
fun rememberClock(running: Boolean, now: () -> Long): State<Long> {
    val f by rememberUpdatedState(now)
    val s = remember { mutableLongStateOf(now()) }
    LaunchedEffect(running) {
        s.longValue = f()
        while (running) withFrameNanos { s.longValue = f() }
    }
    return s
}

/** Melodía en miniatura con cabezal. */
fun DrawScope.melodia(notes: List<Note>, lengthMs: Long, color: Color, alpha: Float = 1f) {
    if (notes.isEmpty() || lengthMs <= 0) {
        var x = 0f
        while (x < size.width) { drawRect(Ink.linea.copy(alpha = .5f), Offset(x, size.height / 2), Size(4.dp.toPx(), 1.dp.toPx())); x += 9.dp.toPx() }
        return
    }
    val lo = notes.minOf { it.pitch }; val hi = notes.maxOf { it.pitch }
    val h = 3.dp.toPx(); val span = maxOf(hi - lo, 7)
    for (n in notes) {
        val x = n.startMs.toFloat() / lengthMs * size.width
        val w = maxOf(1.5f, (n.endMs - n.startMs).toFloat() / lengthMs * size.width - 1f)
        val y = (size.height - h) * (1 - (n.pitch - lo) / span.toFloat())
        drawRect(color, Offset(x, y), Size(w, h), alpha)
    }
}

fun DrawScope.onda(peaks: FloatArray, color: Color, alpha: Float = 1f) {
    if (peaks.isEmpty()) return
    val w = size.width / peaks.size
    for (i in peaks.indices) {
        val h = maxOf(1.dp.toPx(), peaks[i] * size.height)
        drawRect(color, Offset(i * w, (size.height - h) / 2), Size(maxOf(1f, w - 1f), h), alpha)
    }
}

data class PitchPoint(val ms: Int, val midi: Float)

/**
 * Piano roll que se desplaza: el cabezal está fijo al 30 % y la partitura viene hacia vos. La altura se
 * ajusta sola a la frase. La nota se RELLENA mientras la cantás afinada; el trazo hueso es tu voz.
 * En el borde derecho, el custos: una nota chica que anticipa la altura de lo que viene, como en los
 * libros de coro.
 */
@Composable
fun PianoRoll(
    part: Part?, transpose: Int, beats: List<Beat>, clock: State<Long>, trail: () -> List<PitchPoint>, color: Color, modifier: Modifier = Modifier,
    msPerWidth: Int = 5200, showLyrics: Boolean = true,
) {
    val notes = remember(part) { part?.notes.orEmpty() }
    val tm = rememberTextMeasurer(256)
    val range = remember(part, transpose) { floatArrayOf(Float.NaN, Float.NaN) }
    Canvas(modifier.semantics { contentDescription = "Guía de notas" }) {
        val now = clock.value
        val head = size.width * .30f
        val pxMs = size.width / msPerWidth
        fun x(ms: Number) = head + (ms.toLong() - now) * pxMs
        val from = now - (head / pxMs).toLong(); val to = now + ((size.width - head) / pxMs).toLong()
        val vis = notes.filter { it.endMs > from && it.startMs < to }
        val next = notes.firstOrNull { it.startMs >= to }
        val near = if (vis.isNotEmpty()) vis else listOfNotNull(next)
        val tLo = (near.minOfOrNull { it.pitch } ?: 60) + transpose - 3.5f
        val tHi = maxOf((near.maxOfOrNull { it.pitch } ?: 67) + transpose + 3.5f, tLo + 13f)
        // Seguimiento suave del rango (independiente de la composición).
        if (range[0].isNaN()) { range[0] = tLo; range[1] = tHi } else { range[0] += (tLo - range[0]) * .06f; range[1] += (tHi - range[1]) * .06f }
        val lo = range[0]; val hi = range[1]
        fun y(m: Float) = size.height * (1 - (m - lo) / (hi - lo))

        // Una línea por cada Do y Sol: referencia, no cuaderno rayado.
        for (m in lo.toInt()..hi.toInt()) {
            val pc = Math.floorMod(m, 12)
            if (pc == 0 || pc == 7) drawRect(Ink.linea.copy(alpha = if (pc == 0) .55f else .28f), Offset(0f, y(m.toFloat())), Size(size.width, 1.dp.toPx()))
        }
        for (b in beats) if (b.ms in from..to) drawRect(Ink.linea.copy(alpha = if (b.downbeat) .45f else .15f), Offset(x(b.ms), 0f), Size(1.dp.toPx(), size.height))

        val nh = 22.dp.toPx()
        val points = trail()
        for (n in vis) {
            val m = (n.pitch + transpose).toFloat()
            val x0 = x(n.startMs); val x1 = x(n.endMs) - 2.dp.toPx(); val top = y(m) - nh / 2
            val past = n.endMs < now
            drawRect(color.copy(alpha = if (past) .16f else .30f), Offset(x0, top), Size(x1 - x0, nh))
            // Tramos cantados a ±40 cents: relleno pleno.
            var run = Float.NaN; var last = 0
            fun flush(endMs: Int) { if (!run.isNaN()) { val a = maxOf(run, x0); val b = minOf(x(endMs), x1); if (b > a) drawRect(color, Offset(a, top), Size(b - a, nh)); run = Float.NaN } }
            for (p in points) {
                if (p.ms < n.startMs - 60 || p.ms > n.endMs + 60) continue
                val ok = abs(fold(p.midi, m) - m) <= .4f
                if (ok && !run.isNaN() && p.ms - last > 160) flush(last)
                if (ok && run.isNaN()) run = x(p.ms) else if (!ok) flush(p.ms)
                last = p.ms
            }
            flush(last + 25)
            drawRect(color, Offset(x0, top), Size(x1 - x0, nh), style = Stroke(1.5.dp.toPx()), alpha = if (past) .5f else 1f)
            if (showLyrics && !n.lyric.isNullOrBlank()) {
                val l = tm.measure(n.lyric, Tipo.fila.copy(fontSize = 18.sp), softWrap = false)
                val ty = if (top + nh + l.size.height < size.height) top + nh else top - l.size.height
                drawText(l, if (now in n.startMs..n.endMs) Ink.texto else if (past) Ink.linea else Ink.tenue, Offset(x0, ty))
            }
        }
        // Tu voz.
        val path = Path(); var open = false; var prev = 0
        for (p in points) {
            if (p.ms < from) { prev = p.ms; continue }
            val target = notes.firstOrNull { p.ms >= it.startMs - 80 && p.ms <= it.endMs + 80 }?.let { it.pitch + transpose.toFloat() }
            val o = Offset(x(p.ms), y(if (target != null) fold(p.midi, target) else p.midi).coerceIn(0f, size.height))
            if (!open || p.ms - prev > 160) { path.moveTo(o.x, o.y); open = true } else path.lineTo(o.x, o.y)
            prev = p.ms
        }
        drawPath(path, Ink.texto, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawRect(Ink.texto, Offset(head - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
        // Custos
        if (next != null && next.startMs - to < 8000) {
            val cy = y((next.pitch + transpose).toFloat()).coerceIn(8.dp.toPx(), size.height - 8.dp.toPx()); val s = 9.dp.toPx(); val cx = size.width - s - 4.dp.toPx()
            drawPath(Path().apply { moveTo(cx - s, cy); lineTo(cx, cy - s); lineTo(cx + s, cy); lineTo(cx, cy + s); close() }, color)
            drawLine(color, Offset(cx + s, cy), Offset(cx + s, cy - 20.dp.toPx()), 2.dp.toPx())
        }
    }
}

/** Trae una altura a la octava más cercana del objetivo: quien canta una octava abajo igual ve si afina. */
fun fold(midi: Float, target: Float): Float { var m = midi; while (m - target > 6) m -= 12; while (target - m > 6) m += 12; return m }

/** Letra: renglón actual grande con la sílaba encendida, y el siguiente a la espera. */
@Composable
fun Letra(lines: List<TimedLine>, clock: State<Long>, color: Color, modifier: Modifier = Modifier, big: TextStyle = Tipo.accion.copy(fontSize = 26.sp, lineHeight = 31.sp), withNext: Boolean = true) {
    if (lines.isEmpty()) return
    val idx by remember(lines) { derivedStateOf { val t = clock.value; lines.indexOfLast { it.startMs - 900 <= t }.coerceAtLeast(0) } }
    val syl by remember(lines) { derivedStateOf { val t = clock.value; lines[idx].syllables.indexOfLast { it.startMs <= t } } }
    Column(modifier) {
        T(buildAnnotatedString {
            lines[idx].syllables.forEachIndexed { i, s ->
                withStyle(SpanStyle(color = when { i < syl -> Ink.tenue; i == syl -> color; else -> Ink.texto })) { append(s.text) }
            }
        }, big, maxLines = 2)
        if (withNext) T(lines.getOrNull(idx + 1)?.text ?: "", Tipo.cuerpo.copy(fontSize = 17.sp), Modifier.padding(top = 4.dp), Ink.tenue, maxLines = 1)
    }
}

/** Línea de tiempo tocable: arrastrar recorre la canción. [draw] dibuja la melodía u onda. */
@Composable
fun Tira(clock: State<Long>, lengthMs: Long, onSeek: (Long) -> Unit, modifier: Modifier = Modifier, headColor: Color = Ink.texto, draw: DrawScope.() -> Unit) {
    val seek by rememberUpdatedState(onSeek)
    Canvas(modifier.pointerInput(lengthMs) { detectTapGestures { seek((it.x / size.width * lengthMs).toLong().coerceIn(0, lengthMs)) } }
        .pointerInput(lengthMs) { detectHorizontalDragGestures { c, _ -> c.consume(); seek((c.position.x / size.width * lengthMs).toLong().coerceIn(0, lengthMs)) } }) {
        draw()
        if (lengthMs > 0) drawRect(headColor, Offset((clock.value.toFloat() / lengthMs).coerceIn(0f, 1f) * (size.width - 2.dp.toPx()), 0f), Size(2.dp.toPx(), size.height))
    }
}

/**
 * Onda con recorte. Dos manijas en forma de coma de respiración (la marca con que el coro anota dónde
 * tomar aire). Pellizcar acerca; arrastrar el fondo mueve el cabezal.
 */
@Composable
fun OndaRecorte(
    peaks: FloatArray, color: Color, clock: State<Long>, lengthMs: Long, inMs: Long, outMs: Long,
    onTrim: (Long, Long, Boolean) -> Unit, onSeek: (Long) -> Unit, modifier: Modifier = Modifier,
) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var left by remember { mutableFloatStateOf(0f) } // 0..1 de la canción en el borde izquierdo
    val trim by rememberUpdatedState(onTrim); val seek by rememberUpdatedState(onSeek)
    val curIn by rememberUpdatedState(inMs); val curOut by rememberUpdatedState(outMs)
    Box(modifier.fillMaxWidth().height(120.dp)) {
        Canvas(Modifier.matchParentSize().semantics { contentDescription = "Recorte: entrás ${relojFino(inMs)}, cortás ${relojFino(outMs)}" }
            .pointerInput(lengthMs) {
                detectTransformGestures { c, pan, z, _ ->
                    if (z != 1f) {
                        val at = left + c.x / size.width / zoom
                        zoom = (zoom * z).coerceIn(1f, 40f)
                        left = (at - c.x / size.width / zoom)
                    }
                    left = (left - (if (z != 1f) pan.x / size.width / zoom else 0f)).coerceIn(0f, 1 - 1 / zoom)
                }
            }
            .pointerInput(lengthMs) {
                awaitEachGesture {
                    val d = awaitFirstDown(requireUnconsumed = false)
                    fun ms(x: Float) = ((left + x / size.width / zoom) * lengthMs).toLong().coerceIn(0, lengthMs)
                    fun px(ms: Long) = (ms.toFloat() / lengthMs - left) * zoom * size.width
                    val near = 30.dp.toPx()
                    val di = abs(d.position.x - px(curIn)); val dO = abs(d.position.x - px(curOut))
                    val grab = when { di <= near && di <= dO -> 1; dO <= near -> 2; else -> 0 }
                    var x = if (grab == 1) px(curIn) else if (grab == 2) px(curOut) else d.position.x
                    var a = curIn; var b = curOut
                    if (grab == 0) seek(ms(x)) else d.consume()
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.changes.count { it.pressed } > 1) return@awaitEachGesture
                        val c = e.changes.firstOrNull { it.id == d.id } ?: break
                        if (!c.pressed) { if (grab != 0) trim(a, b, true); break }
                        x += c.positionChange().x; if (c.positionChange() != Offset.Zero) c.consume()
                        when (grab) {
                            1 -> { a = ms(x).coerceAtMost(b - 200); trim(a, b, false) }
                            2 -> { b = ms(x).coerceAtLeast(a + 200); trim(a, b, false) }
                            else -> seek(ms(x))
                        }
                    }
                }
            }) {
            val top = 24.dp.toPx(); val h = size.height - top
            fun px(ms: Long) = (ms.toFloat() / lengthMs.coerceAtLeast(1) - left) * zoom * size.width
            drawRect(Ink.hondo, Offset(0f, top), Size(size.width, h))
            val xi = px(inMs); val xo = px(outMs)
            val n = peaks.size
            if (n > 0) {
                val cols = (size.width / 3.dp.toPx()).toInt()
                for (i in 0 until cols) {
                    val a = ((left + i / cols.toFloat() / zoom) * n).toInt(); val b = maxOf(a + 1, ((left + (i + 1) / cols.toFloat() / zoom) * n).toInt())
                    var p = 0f; for (k in a until minOf(b, n)) if (peaks[k] > p) p = peaks[k]
                    val x = i * 3.dp.toPx(); val ph = maxOf(1.dp.toPx(), p * h * .92f)
                    drawRect(color, Offset(x, top + (h - ph) / 2), Size(2.dp.toPx(), ph), alpha = if (x in xi..xo) 1f else .25f)
                }
            }
            for ((x, dir) in listOf(xi to 1f, xo to -1f)) {
                if (x < -20.dp.toPx() || x > size.width + 20.dp.toPx()) continue
                val xx = x.coerceIn(2.dp.toPx(), size.width - 2.dp.toPx())
                drawRect(Ink.texto, Offset(xx - 2.dp.toPx(), 8.dp.toPx()), Size(4.dp.toPx(), size.height - 8.dp.toPx()))
                // La coma de respiración.
                val r = 8.dp.toPx(); val cx = xx + dir * r * .9f; val cy = 9.dp.toPx()
                drawPath(Path().apply {
                    addOval(androidx.compose.ui.geometry.Rect(Offset(cx, cy), r))
                    moveTo(cx + r, cy); quadraticTo(cx + r, cy + r * 1.7f, cx - r * .4f, cy + r * 2.1f); quadraticTo(cx + r * .3f, cy + r * 1.2f, cx, cy + r * .5f); close()
                }, Ink.texto)
            }
            val h0 = px(clock.value)
            if (h0 in 0f..size.width) drawRect(Ink.rubrica, Offset(h0, top), Size(2.dp.toPx(), h))
        }
    }
}
