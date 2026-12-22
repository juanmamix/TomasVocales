package com.juanmamix.tomasvocales.ui

import com.juanmamix.tomasvocales.data.*
import com.juanmamix.tomasvocales.music.TimedLine
import com.juanmamix.tomasvocales.music.TimedSyllable

/** Datos de muestra para las capturas (Noche de Paz, dominio público). */
object Fake {
    private val mel = listOf(67 to 3, 69 to 1, 67 to 2, 64 to 6, 67 to 3, 69 to 1, 67 to 2, 64 to 6, 74 to 4, 74 to 2, 71 to 6, 72 to 4, 72 to 2, 67 to 6)
    private val silabas = listOf("No-", "che ", "de ", "paz, ", "no-", "che ", "de ", "a-", "mor, ", "to-", "do ", "duer-", "me ", "ya")
    fun part(id: String, d: Int): Part {
        var t = 0
        val notes = mutableListOf<Note>()
        repeat(4) { rep -> mel.forEachIndexed { i, (p, n) -> val e = t + n * 300; notes += Note(t, e - 20, p + d + (if (d < 0 && i % 3 == 1) -2 else 0) + (if (rep == 2) 2 else 0), lyric = silabas[i]); t = e } }
        return Part(id, id, notes)
    }
    val parts = listOf(part("s", 0), part("a", -5), part("t", -10), part("b", -19))
    val end = parts[0].notes.last().endMs + 1000
    private fun take(id: String, n: Int) = Take(id, n, 0, 0, 0.0, 0.0, vocalFrames = end * 48L, inFrame = 48000, outFrame = (end - 1500) * 48L, tuning = 91)
    val voices = listOf(
        Voice("v1", "Soprano", "S", 0, "s", takes = listOf(take("t1", 1), take("t2", 2), take("t3", 3)), finalTakeId = "t3", pan = -.4f),
        Voice("v2", "Contralto", "C", 1, "a", takes = listOf(take("t4", 1)), finalTakeId = "t4", pan = .3f),
        Voice("v3", "Tenor", "T", 2, "t", takes = listOf(take("t5", 1), take("t6", 2)), gain = .7f),
        Voice("v4", "Bajo", "B", 3, "b", octaveShift = 1),
    )
    val song = Song(
        "x", title = "Noche de paz", subtitle = "Franz Gruber", lengthFrames = end * 48L, createdAt = 0,
        score = Score(parts, (0..end step 900).mapIndexed { i, ms -> Beat(ms, i % 3 == 0) }, end), voices = voices, transpose = 2, catalogId = "noche",
    )
    val range = VocalRange(43, 67, 46, 63)
    val lines = parts[0].notes.chunked(7).map { c -> TimedLine(c.first().startMs, c.last().endMs, c.map { TimedSyllable(it.lyric!!.removeSuffix("-"), it.startMs, it.endMs) }) }
    val library = listOf(
        LibraryItem.Ok(song),
        LibraryItem.Ok(song.copy(id = "y", title = "Adeste fideles", voices = voices.map { it.copy(finalTakeId = it.takes.firstOrNull()?.id) + null })),
        LibraryItem.Ok(song.copy(id = "z", title = "Shalom chaverim", voices = voices.take(3).map { it.copy(takes = emptyList(), finalTakeId = null) })),
        LibraryItem.Broken("w", "El archivo está incompleto"),
    )
    private operator fun Voice.plus(n: Nothing?) = this
    fun peaks(n: Int = 1200) = FloatArray(n) { i -> val ph = i / n.toFloat() * 14; (Math.abs(Math.sin(ph * Math.PI)).toFloat() * .7f + .06f) * (.55f + .45f * Math.abs(Math.sin(i * 1.7)).toFloat()) * (if (i < 60 || i > n - 70) .08f else 1f) }
}
