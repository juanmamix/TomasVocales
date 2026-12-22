package com.juanmamix.tomasvocales.data

import com.juanmamix.tomasvocales.music.FitSuggestion

/** Reglas para crear y ampliar canciones. Puro: no toca disco. */
object Songs {
    /** Sin guía ni partitura no hay largo conocido: tres minutos alcanzan para cantar a capella. */
    const val BLANK_MS = 180_000L
    private const val TAIL_MS = 1500L

    fun length(sources: List<AudioSource>, score: Score?, sampleRate: Int): Long {
        val audio = sources.maxOfOrNull { it.offsetFrames + it.frames } ?: 0
        val notes = score?.let { (it.endMs + TAIL_MS) * sampleRate / 1000 } ?: 0
        return maxOf(audio, notes).takeIf { it > 0 } ?: (BLANK_MS * sampleRate / 1000)
    }

    /** Suma pistas y recalcula el largo. Nunca acorta una canción que ya tiene tomas. */
    fun extend(s: Song, sources: List<AudioSource> = s.sources, score: Score? = s.score): Song {
        val l = length(sources, score, s.sampleRate)
        return s.copy(sources = sources, score = score, lengthFrames = if (s.voices.any { it.takes.isNotEmpty() }) maxOf(l, s.lengthFrames) else l)
    }

    /** Une dos partituras: las partes nuevas se suman, los pulsos se conservan si ya había. */
    fun merge(a: Score?, b: Score): Score =
        if (a == null) b else Score(a.parts + b.parts, a.beats.ifEmpty { b.beats }, maxOf(a.endMs, b.endMs))

    /** Pasa a trabajar en otro tramo (null = entera). Cada tramo recuerda sus tomas finales. */
    fun focus(s: Song, id: String?): Song {
        if (id == s.focusId || id != null && s.fragments.none { it.id == id }) return s
        val finals = s.voices.mapNotNull { v -> v.finalTakeId?.let { v.id to it } }.toMap()
        val next = s.stash[id ?: ""].orEmpty()
        val f = s.fragments.firstOrNull { it.id == id }
        return s.copy(
            focusId = id, stash = s.stash - (id ?: "") + ((s.focusId ?: "") to finals),
            voices = s.voices.map { it.copy(finalTakeId = next[it.id]) },
            layout = s.layout.copy(rangeInFrame = f?.let { s.msToFrame(it.inMs) }, rangeOutFrame = f?.let { minOf(s.msToFrame(it.outMs), s.lengthFrames) }),
        )
    }

    fun addFragment(s: Song, name: String, inMs: Long, outMs: Long): Song {
        val old = s.fragments.firstOrNull { kotlin.math.abs(it.inMs - inMs) < 100 && kotlin.math.abs(it.outMs - outMs) < 100 }
        if (old != null) return focus(s, old.id)
        val f = Fragment(SongRepository.newId("f"), name.ifBlank { "Parte ${s.fragments.size + 1}" }, inMs, outMs)
        return focus(s.copy(fragments = (s.fragments + f).sortedBy { it.inMs }), f.id)
    }

    /** Quita el tramo. Las tomas no se borran: siguen en cada voz. */
    fun removeFragment(s: Song, id: String): Song {
        val b = if (s.focusId == id) focus(s, null) else s
        return b.copy(fragments = b.fragments.filter { it.id != id }, stash = b.stash - id)
    }

    /** Tomas de la voz que sirven para el tramo activo: cubren al menos la mitad. */
    fun takesInFocus(s: Song, v: Voice): List<Take> {
        val f = s.focus ?: return v.activeTakes
        val a = s.msToFrame(f.inMs); val b = s.msToFrame(f.outMs)
        return v.activeTakes.filter { t -> minOf(b, t.effectiveOut(s.sampleRate, s.lengthFrames)) - maxOf(a, t.effectiveIn(s.sampleRate)) > (b - a) / 2 }
    }

    fun freeColor(s: Song): Int = (0..9).firstOrNull { c -> s.voices.none { it.colorIndex == c } } ?: (s.voices.size % 10)

    /** Abre el coro: la primera voz algo a la izquierda, la última a la derecha. */
    fun spread(voices: List<Voice>, width: Float = .6f): List<Voice> =
        if (voices.size < 2) voices.map { it.copy(pan = 0f) }
        else voices.mapIndexed { i, v -> v.copy(pan = Math.round((-width + 2 * width * i / (voices.size - 1)) * 100) / 100f) }

    fun applyFit(s: Song, f: FitSuggestion): Song =
        s.copy(transpose = f.transpose, voices = s.voices.map { v -> f.octaveShifts[v.partId]?.let { v.copy(octaveShift = it) } ?: v })

    fun initial(name: String, taken: Set<String>): String {
        val w = name.trim().ifBlank { "V" }
        val one = w.take(1).uppercase()
        if (one !in taken) return one
        val digit = w.firstOrNull { it.isDigit() }
        val c = listOfNotNull(digit?.let { "$one$it" }) + (1 until w.length).filter { w[it].isLetter() }.map { one + w[it].lowercase() } + (2..99).map { "$it" }
        return c.first { it !in taken }
    }
}
