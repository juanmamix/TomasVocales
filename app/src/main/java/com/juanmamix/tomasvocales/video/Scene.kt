package com.juanmamix.tomasvocales.video

import com.juanmamix.tomasvocales.data.Framing
import com.juanmamix.tomasvocales.data.SilentMode
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.Take
import com.juanmamix.tomasvocales.music.Lyrics
import com.juanmamix.tomasvocales.music.TimedLine
import com.juanmamix.tomasvocales.music.TimedSyllable
import kotlin.math.roundToInt

/** Una celda lista para dibujar, en píxeles del lienzo. */
internal data class SceneCell(
    val voiceId: String,
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val framing: Framing,
    /** 0 = se ve el video, 1 = placa con la inicial. */
    val plate: Float,
    /** 0 = normal, 1 = atenuado. */
    val dim: Float,
) {
    val width get() = right - left
    val height get() = bottom - top
}

internal data class LyricMoment(val line: Int, val alpha: Float, val ms: Int)
internal data class Scene(val cells: List<SceneCell>, val title: Float = 0f, val lyric: LyricMoment? = null)

/** Cuánto (0..1) está callada una toma en [frame], con fundido de [FADE_MS] hacia afuera del recorte. */
internal fun silence(take: Take, sampleRate: Int, songFrames: Long, frame: Long): Float {
    val fade = sampleRate * FADE_MS / 1000f
    val a = take.effectiveIn(sampleRate)
    val b = take.effectiveOut(sampleRate, songFrames)
    return when {
        frame < a -> ((a - frame) / fade).coerceIn(0f, 1f)
        frame >= b -> ((frame - b) / fade).coerceIn(0f, 1f)
        else -> 0f
    }
}

internal const val FADE_MS = 250
internal const val FPS = 30

/**
 * Qué momento de la canción muestra cada cuadro del export. Después del tramo [from, to) sigue la cola de
 * la reverb ([tail] frames): el video sostiene el último cuadro y se funde al fondo, para durar lo mismo que el audio.
 */
internal class ExportClock(private val from: Long, private val to: Long, private val tail: Long, private val sampleRate: Int) {
    val audioFrames = to - from + tail
    val frames = ((audioFrames * FPS + sampleRate - 1) / sampleRate).toInt()
    fun songFrame(i: Int): Long = minOf(from + i.toLong() * sampleRate / FPS, to - 1)
    /** 0 = se ve todo, 1 = solo el fondo. */
    fun fade(i: Int): Float {
        if (tail <= 0) return 0f
        val p = ((i.toLong() * sampleRate / FPS - (to - from)) / tail.toFloat()).coerceIn(0f, 1f)
        val q = ((p - 0.12f) / 0.8f).coerceIn(0f, 1f)
        return q * q * (3 - 2 * q)
    }
}

/**
 * Qué se ve en cada instante. Pura: la vista previa y el export dibujan exactamente lo mismo.
 * [noVideo]: voces cuya toma no tiene video utilizable (placa siempre).
 */
internal class SceneBuilder(
    private val song: Song,
    private val canvasW: Int,
    private val canvasH: Int,
    private val noVideo: Set<String> = emptySet(),
    val lyrics: List<TimedLine> = if (song.layout.showLyrics) lyricsOf(song) else emptyList(),
) {
    private val layout = song.layout
    private val sr = song.sampleRate
    private val takes = GridLayouts.voicesInVideo(song).associate { it.id to it.finalTake!! }
    private val rangeIn = GridLayouts.range(song).first

    fun at(frame: Long): Scene {
        val cells = GridLayouts.cellsAt(layout, song, frame).map { c ->
            val take = takes.getValue(c.voiceId)
            val s = silence(take, sr, song.lengthFrames, frame)
            SceneCell(
                c.voiceId,
                (c.x * canvasW).roundToInt(), (c.y * canvasH).roundToInt(),
                ((c.x + c.w) * canvasW).roundToInt(), ((c.y + c.h) * canvasH).roundToInt(),
                take.framing,
                plate = if (c.voiceId in noVideo) 1f else if (layout.silentMode == SilentMode.PLATE) s else 0f,
                dim = if (layout.silentMode == SilentMode.DIM) s else 0f,
            )
        }
        return Scene(cells, titleAlpha(frame), lyricAt(frame))
    }

    private fun titleAlpha(frame: Long): Float {
        if (!layout.showTitle || song.title.isBlank()) return 0f
        val ms = (frame - rangeIn) * 1000f / sr
        if (ms < 0 || ms >= TITLE_MS) return 0f
        return minOf(ms / 350f + 0.15f, (TITLE_MS - ms) / 500f, 1f)
    }

    private fun lyricAt(frame: Long): LyricMoment? {
        if (lyrics.isEmpty()) return null
        val ms = (frame * 1000 / sr).toInt()
        // El renglón aparece un poco antes de cantarse y se queda un poco más, sin pisar al siguiente.
        val i = lyrics.indexOfLast { it.startMs - LEAD_MS <= ms }
        if (i < 0) return null
        val line = lyrics[i]
        val end = minOf(line.endMs + 600, lyrics.getOrNull(i + 1)?.let { it.startMs - LEAD_MS } ?: Int.MAX_VALUE)
        if (ms >= end) return null
        val a = minOf((ms - (line.startMs - LEAD_MS)) / 150f, (end - ms) / 150f, 1f).coerceAtLeast(0f)
        return LyricMoment(i, a, ms)
    }

    companion object {
        const val TITLE_MS = 3000
        const val LEAD_MS = 300

        /** Letra de la voz solista; si no tiene, la de la primera voz que tenga; si no hay partitura, los renglones con tiempo. */
        fun lyricsOf(song: Song): List<TimedLine> = runCatching {
            val score = song.score ?: return@runCatching looseLines(song)
            fun hasText(partId: String?) = score.part(partId)?.takeIf { p -> p.notes.any { !it.lyric.isNullOrBlank() } }
            val part = hasText(song.voice(song.layout.leadVoiceId)?.partId)
                ?: song.videoOrder().firstNotNullOfOrNull { hasText(it.partId) }
                ?: score.parts.firstNotNullOfOrNull { hasText(it.id) }
                ?: return@runCatching looseLines(song)
            Lyrics.lines(score, part).filter { it.text.isNotBlank() }.sortedBy { it.startMs }
        }.getOrElse { emptyList() }

        private fun looseLines(song: Song): List<TimedLine> {
            val l = song.lyrics.filter { it.startMs != null }.sortedBy { it.startMs }
            return l.mapIndexedNotNull { i, x ->
                val end = minOf(l.getOrNull(i + 1)?.startMs ?: Int.MAX_VALUE, x.startMs!! + 6000)
                if (x.text.isBlank()) null else TimedLine(x.startMs, end, listOf(TimedSyllable(x.text.trim(), x.startMs, end)))
            }
        }
    }
}
