package com.juanmamix.tomasvocales.video

import com.juanmamix.tomasvocales.data.Aspect
import com.juanmamix.tomasvocales.data.Framing
import com.juanmamix.tomasvocales.data.SilentMode
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.Template
import com.juanmamix.tomasvocales.data.VideoLayout
import com.juanmamix.tomasvocales.data.Voice
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt

/** Celda en coordenadas normalizadas del lienzo (0..1, y hacia abajo). */
data class Cell(val voiceId: String, val x: Float, val y: Float, val w: Float, val h: Float)

/** Puro (sin Android): lo usan la pantalla, la vista previa y el export, así lo que se ve es lo que sale. */
object GridLayouts {
    /** Duración del reacomodo de ENTRANCES; termina justo cuando la voz nueva empieza a cantar. */
    const val ENTER_MS = 500
    /** Voces que entran con menos de esta diferencia entran juntas. */
    private const val GROUP_MS = 600

    /** Tramo que se exporta, en frames de la canción: [first, second). */
    fun range(song: Song): Pair<Long, Long> =
        (song.layout.rangeInFrame ?: 0L).coerceIn(0L, song.lengthFrames) to (song.layout.rangeOutFrame ?: song.lengthFrames).coerceIn(0L, song.lengthFrames)

    /**
     * Voces que salen en el video, en orden: las que tienen toma final y no están silenciadas. Si se exporta un
     * tramo, las que no cantan nada ahí tampoco van (serían una placa todo el video), salvo con SilentMode.ALWAYS.
     */
    fun voicesInVideo(song: Song): List<Voice> {
        val ready = song.videoOrder().filter { it.finalTake != null }
        val heard = ready.filter { !it.muted }.ifEmpty { ready }
        if (song.layout.silentMode == SilentMode.ALWAYS) return heard
        val (from, to) = range(song)
        return heard.filter { v ->
            val t = v.finalTake!!
            t.effectiveIn(song.sampleRate) < to && t.effectiveOut(song.sampleRate, song.lengthFrames) > from
        }.ifEmpty { heard }
    }

    /** Celdas para las voces dadas, en orden. En ENTRANCES es el estado con todas adentro. */
    fun cells(layout: VideoLayout, voiceIds: List<String>): List<Cell> {
        if (voiceIds.isEmpty()) return emptyList()
        val n = voiceIds.size
        val ids: List<String>
        val boxes: List<Box>
        when (layout.template) {
            Template.GRID, Template.ENTRANCES -> { ids = voiceIds; boxes = grid(layout.aspect, n) }
            Template.STRIPS -> {
                ids = voiceIds
                boxes = List(n) { i ->
                    val a = i / n.toFloat(); val b = (i + 1) / n.toFloat()
                    if (layout.aspect.h > layout.aspect.w) Box(0f, a, 1f, b) else Box(a, 0f, b, 1f)
                }
            }
            Template.LEAD -> {
                val lead = layout.leadVoiceId.takeIf { it in voiceIds } ?: voiceIds.first()
                ids = listOf(lead) + voiceIds.filter { it != lead }
                boxes = lead(layout.aspect, n)
            }
        }
        val short = min(layout.aspect.w, layout.aspect.h).toFloat()
        val g = layout.gap.coerceIn(0, 100) / 1000f / 2
        val gx = g * short / layout.aspect.w
        val gy = g * short / layout.aspect.h
        return ids.zip(boxes) { id, b ->
            val l = if (b.l > EPS) b.l + gx else 0f
            val t = if (b.t > EPS) b.t + gy else 0f
            val r = if (b.r < 1 - EPS) b.r - gx else 1f
            val bo = if (b.b < 1 - EPS) b.b - gy else 1f
            Cell(id, l, t, (r - l).coerceAtLeast(0.001f), (bo - t).coerceAtLeast(0.001f))
        }
    }

    /**
     * Celdas en un instante: solo cambia en ENTRANCES (la grilla se reacomoda, animada, cuando entra una voz).
     * Las entradas se cuentan desde el comienzo del tramo: quien ya venía cantando está desde el primer cuadro.
     * Hay que dibujarlas en el orden de la lista: la voz que entra va primero, y las demás la destapan al achicarse.
     */
    fun cellsAt(layout: VideoLayout, song: Song, frame: Long): List<Cell> {
        val voices = voicesInVideo(song)
        val ids = voices.map { it.id }
        if (layout.template != Template.ENTRANCES || voices.size < 2) return cells(layout, ids)

        val sr = song.sampleRate
        val dur = sr.toLong() * ENTER_MS / 1000
        val span = sr.toLong() * GROUP_MS / 1000
        val from = range(song).first
        val groups = ArrayList<Pair<Long, HashSet<String>>>()
        for ((id, at) in voices.map { it.id to maxOf(from, it.finalTake!!.effectiveIn(sr)) }.sortedBy { it.second }) {
            val last = groups.lastOrNull()
            if (last != null && at - last.first < span) last.second.add(id) else groups.add(at to hashSetOf(id))
        }
        val k = groups.indexOfLast { it.first - dur <= frame }.coerceAtLeast(0)
        val inside = HashSet<String>()
        for (i in 0 until k) inside.addAll(groups[i].second)
        val target = cells(layout, ids.filter { it in inside || it in groups[k].second })
        if (k == 0) return target
        val p = ease(((frame - (groups[k].first - dur)).toFloat() / dur).coerceIn(0f, 1f))
        if (p >= 1f) return target
        val before = cells(layout, ids.filter { it in inside }).associateBy { it.voiceId }
        val (old, new) = target.partition { it.voiceId in before }
        return new + old.map { c ->
            val b = before.getValue(c.voiceId)
            Cell(c.voiceId, mix(b.x, c.x, p), mix(b.y, c.y, p), mix(b.w, c.w, p), mix(b.h, c.h, p))
        }
    }

    /** Tamaño del lienzo (ancho, alto). [quality] es el lado corto. */
    fun canvasSize(aspect: Aspect, quality: Int): Pair<Int, Int> {
        val q = quality.coerceIn(240, 2160) / 2 * 2
        val short = min(aspect.w, aspect.h)
        fun side(v: Int) = (q.toFloat() * v / short / 2).roundToInt() * 2
        return side(aspect.w) to side(aspect.h)
    }

    // ---- Geometría ----

    private const val EPS = 1e-4f
    /** Proporción ideal de una celda con una persona filmada en vertical. */
    private const val IDEAL = 0.65f

    private class Box(val l: Float, val t: Float, val r: Float, val b: Float)
    private val FULL = Box(0f, 0f, 1f, 1f)

    private fun mix(a: Float, b: Float, p: Float) = a + (b - a) * p
    private fun ease(p: Float) = if (p < 0.5f) 4 * p * p * p else 1 - (2 - 2 * p).let { it * it * it } / 2

    private fun grid(aspect: Aspect, n: Int): List<Box> = when {
        n == 1 -> listOf(FULL)
        aspect == Aspect.VERTICAL -> when (n) {
            2 -> rows(FULL, listOf(1, 1))
            3 -> rows(FULL, listOf(1, 2))
            4 -> even(FULL, n, 2)
            5, 6 -> even(FULL, n, 3)
            7, 8 -> even(FULL, n, 4)
            9 -> even(FULL, n, 3)
            10, 11, 12 -> even(FULL, n, 4)
            else -> best(FULL, n, aspect)
        }
        aspect == Aspect.WIDE -> when (n) {
            in 2..4 -> even(FULL, n, 1)
            in 5..12 -> even(FULL, n, 2)
            else -> best(FULL, n, aspect)
        }
        else -> when (n) { // 1:1 y 4:5
            2 -> even(FULL, n, 1)
            3 -> listOf(Box(0f, 0f, 0.5f, 1f)) + even(Box(0.5f, 0f, 1f, 1f), 2, 2)
            in 4..6 -> even(FULL, n, 2)
            in 7..12 -> even(FULL, n, 3)
            else -> best(FULL, n, aspect)
        }
    }

    private fun lead(aspect: Aspect, n: Int): List<Box> {
        val m = n - 1
        if (m == 0) return listOf(FULL)
        if (aspect == Aspect.VERTICAL) {
            val f = if (m == 1) 0.62f else if (m <= 4) 0.58f else 0.55f
            return listOf(Box(0f, 0f, 1f, f)) + best(Box(0f, f, 1f, 1f), m, aspect)
        }
        val f = if (aspect == Aspect.WIDE) (if (m == 1) 0.55f else 0.38f) else 0.6f
        return listOf(Box(0f, 0f, f, 1f)) + best(Box(f, 0f, 1f, 1f), m, aspect)
    }

    /** Reparte n celdas en [rowCount] filas parejas; las filas con menos celdas (las últimas) se estiran. */
    private fun even(area: Box, n: Int, rowCount: Int): List<Box> =
        rows(area, List(rowCount) { n / rowCount + if (it < n % rowCount) 1 else 0 })

    private fun rows(area: Box, counts: List<Int>): List<Box> = counts.flatMapIndexed { r, c ->
        val t = mix(area.t, area.b, r / counts.size.toFloat())
        val b = mix(area.t, area.b, (r + 1) / counts.size.toFloat())
        List(c) { i -> Box(mix(area.l, area.r, i / c.toFloat()), t, mix(area.l, area.r, (i + 1) / c.toFloat()), b) }
    }

    /** Elige la cantidad de filas que deja las celdas más parecidas a una persona de pie. */
    private fun best(area: Box, n: Int, aspect: Aspect): List<Box> {
        val areaAspect = (area.r - area.l) * aspect.w / ((area.b - area.t) * aspect.h)
        val rowCount = (1..n).minByOrNull { r ->
            val cols = ceil(n / r.toFloat())
            abs(ln(areaAspect * r / cols / IDEAL)) + 0.05f * (cols * r - n)
        }!!
        return even(area, n, rowCount)
    }
}

/** Parte visible del video (normalizada, visto derecho, y hacia abajo). */
data class Crop(val l: Float, val t: Float, val r: Float, val b: Float) {
    companion object {
        /**
         * Recorte que llena una celda de proporción [cellAspect] con un video de proporción [videoAspect],
         * según el encuadre. El centro se limita para que nunca se vea fuera del video.
         */
        fun of(videoAspect: Float, cellAspect: Float, framing: Framing = Framing()): Crop {
            val z = framing.zoom.coerceIn(1f, 8f)
            val w = min(1f, cellAspect / videoAspect) / z
            val h = min(1f, videoAspect / cellAspect) / z
            val cx = framing.cx.coerceIn(w / 2, 1 - w / 2)
            val cy = framing.cy.coerceIn(h / 2, 1 - h / 2)
            return Crop(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        }
    }
}
