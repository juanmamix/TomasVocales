package com.juanmamix.tomasvocales

import com.juanmamix.tomasvocales.data.*
import com.juanmamix.tomasvocales.music.Fragments
import org.junit.Assert.*
import org.junit.Test

class FragmentsTest {
    /** Compases de 2 s; cada voz canta negras de 500 ms en los compases dados. */
    private fun part(id: String, pitch: Int, bars: List<Int>) = Part(id, id, bars.flatMap { b -> (0..3).map { Note(b * 2000 + it * 500, b * 2000 + it * 500 + 480, pitch + it, lyric = "la", newLine = it == 0) } })
    private val beats = (0..119).map { Beat(it * 500, it % 4 == 0) }

    @Test fun encuentraElCoro() {
        // Solista siempre; el coro completo entra del compás 12 al 19 (24 s a 40 s).
        val ps = listOf(part("a", 72, (0..29).toList()), part("b", 67, (12..19).toList()), part("c", 64, (12..19).toList()), part("d", 48, (12..19) + (25..26)))
        val top = Fragments.suggest(ps, beats).first()
        assertEquals(24000, top.startMs); assertEquals(40000, top.endMs, ); assertEquals(4, top.voices)
    }
    private fun assertEquals(a: Int, b: Int, t: Int = 60) = assertTrue("$a != $b", kotlin.math.abs(a - b) <= t)
    private operator fun IntRange.plus(o: IntRange) = toList() + o.toList()

    @Test fun elUnisonoValeMenosQueLaArmonia() {
        val uni = (0..7).toList(); val arm = (12..19).toList()
        val ps = listOf(part("a", 72, uni + arm), Part("b", "b", part("b", 72, uni).notes + part("b", 67, arm).notes))
        assertTrue(Fragments.suggest(ps, beats).first().startMs >= 23900)
    }

    @Test fun sinArmoniaNoSugiere() {
        assertTrue(Fragments.suggest(listOf(part("a", 60, (0..9).toList())), beats).isEmpty())
        assertTrue(Fragments.suggest(listOf(part("a", 60, listOf(0, 1, 2, 3, 4)), part("b", 60, listOf(5, 6, 7, 8, 9))), beats).isEmpty())
    }

    @Test fun rapidoConCancionGrande() {
        val ps = (0..19).map { part("p$it", 40 + it, (0..179).toList()) }
        val t = System.nanoTime(); Fragments.suggest(ps, emptyList()); assertTrue((System.nanoTime() - t) / 1e9 < 5)
    }

    @Test fun cadaTramoRecuerdaSusFinales() {
        fun tk(id: String, a: Long, b: Long) = Take(id, 1, 0, 0, 0.0, 0.0, vocalFrames = 48000L * 60, inFrame = a * 48, outFrame = b * 48)
        val v = Voice("v", "Soprano", "S", 0, takes = listOf(tk("larga", 0, 60000), tk("corta", 24000, 40000)), finalTakeId = "larga")
        val s0 = Song("s", title = "x", lengthFrames = 48000L * 60, createdAt = 0, voices = listOf(v))
        val s1 = Songs.addFragment(s0, "Coro", 24000, 40000)
        assertNull(s1.voices[0].finalTakeId); assertEquals(24000L * 48, s1.layout.rangeInFrame)
        assertEquals(listOf("larga", "corta"), Songs.takesInFocus(s1, s1.voices[0]).map { it.id }.sortedDescending())
        val s2 = s1.copy(voices = listOf(s1.voices[0].copy(finalTakeId = "corta")))
        val s3 = Songs.focus(s2, null)
        assertEquals("larga", s3.voices[0].finalTakeId); assertNull(s3.layout.rangeInFrame)
        assertEquals("corta", Songs.focus(s3, s1.focusId).voices[0].finalTakeId)
        assertEquals(s0.voices, Songs.removeFragment(s2, s1.focusId!!).voices)
    }
}
