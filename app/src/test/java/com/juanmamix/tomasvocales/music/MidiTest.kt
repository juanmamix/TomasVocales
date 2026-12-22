package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/** Archivos MIDI armados byte por byte. */
class MidiTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun vl(n: Int): ByteArray {
        var x = n ushr 7
        var out = b(n and 0x7F)
        while (x > 0) { out = b((x and 0x7F) or 0x80) + out; x = x ushr 7 }
        return out
    }
    private fun meta(type: Int, d: ByteArray) = b(0xFF, type) + vl(d.size) + d
    private fun text(type: Int, s: String, cs: java.nio.charset.Charset = Charsets.UTF_8) = meta(type, s.toByteArray(cs))
    private fun chunk(id: String, d: ByteArray) = id.toByteArray() + b(d.size ushr 24, d.size ushr 16, d.size ushr 8, d.size) + d
    private fun head(fmt: Int, n: Int, division: Int) = chunk("MThd", b(0, fmt, 0, n, division ushr 8, division))
    private fun track(vararg ev: Pair<Int, ByteArray>, end: Boolean = true): ByteArray {
        val o = ByteArrayOutputStream()
        for ((dt, d) in ev) { o.write(vl(dt)); o.write(d) }
        if (end) o.write(b(0, 0xFF, 0x2F, 0))
        return chunk("MTrk", o.toByteArray())
    }
    private fun Part.times() = notes.map { Triple(it.startMs, it.endMs, it.pitch) }

    @Test fun formato0RunningStatusYCambioDeTempo() {
        val f = head(0, 1, 480) + track(
            0 to meta(0x51, b(0x07, 0xA1, 0x20)), // 120
            0 to meta(0x58, b(3, 2, 24, 8)),
            0 to b(0x90, 60, 100), 480 to b(60, 0), 0 to b(62, 100), 480 to b(62, 0),
            0 to meta(0x51, b(0x0F, 0x42, 0x40)), // 60
            0 to b(0x90, 64, 100), 480 to b(0x80, 64, 0),
        )
        val s = ScoreImport.parse(f, "mi_tema.mid")
        assertEquals("Mi tema", s.title)
        assertEquals(listOf(Triple(0, 500, 60), Triple(500, 1000, 62), Triple(1000, 2000, 64)), s.tracks.single().part.times())
        assertEquals(listOf(0 to true, 500 to false, 1000 to false), s.score.beats.take(3).map { it.ms to it.downbeat })
        assertEquals(1, s.tracks[0].polyphony)
    }

    @Test fun separaCanalesYDejaAfueraLaPercusion() {
        val f = head(0, 1, 96) + track(
            0 to b(0x90, 72, 90), 0 to b(0x91, 48, 90), 0 to b(0x99, 38, 90),
            96 to b(0x80, 72, 0), 0 to b(0x81, 48, 0), 0 to b(0x89, 38, 0),
        )
        val s = ScoreImport.parse(f, "x.mid")
        assertEquals(3, s.tracks.size)
        assertEquals(2, s.score.parts.size)
        assertEquals("Percusión", s.tracks.single { !it.likelyVocal }.suggestedName)
    }

    @Test fun smpte() {
        // 25 cuadros/s × 40 subcuadros = 1 tick por milisegundo, sin importar el tempo.
        val f = head(0, 1, (0xE7 shl 8) or 40) + track(0 to b(0x90, 60, 90), 750 to b(0x80, 60, 0))
        assertEquals(listOf(Triple(0, 750, 60)), ScoreImport.parse(f, "x.mid").tracks[0].part.times())
    }

    @Test fun notasColgadasYRepetidas() {
        val f = head(0, 1, 480) + track(0 to b(0x90, 60, 90), 480 to b(60, 90), 480 to b(60, 0), 0 to b(65, 90), 480 to text(1, "fin"))
        val n = ScoreImport.parse(f, "x.mid").tracks[0].part.notes
        assertEquals(listOf(60, 60, 65), n.map { it.pitch })
        assertTrue(n.all { it.endMs > it.startMs })
        for ((x, y) in n.zipWithNext()) assertTrue(x.endMs <= y.startMs)
        assertEquals(1500, n.last().endMs)
    }

    @Test fun truncadoSeAprovechaHastaDondeSePuede() {
        val whole = head(0, 1, 480) + track(0 to b(0x90, 60, 90), 480 to b(60, 0), 0 to b(62, 90), 480 to b(62, 0))
        val n = ScoreImport.parse(whole.copyOf(whole.size - 9), "x.mid").tracks[0].part.notes
        assertEquals(listOf(60, 62).take(n.size), n.map { it.pitch })
        assertTrue(n.isNotEmpty())
        for (cut in 0 until whole.size) try { ScoreImport.parse(whole.copyOf(cut), "x.mid") } catch (e: IllegalArgumentException) { assertTrue(e.message!!.isNotBlank()) }
    }

    @Test fun basuraDaErrorClaro() {
        for (x in listOf(ByteArray(0), ByteArray(50) { 7 }, "hola".toByteArray(), "<html></html>".toByteArray(), b(0x50, 0x4B, 3, 4, 9, 9))) try {
            ScoreImport.parse(x, "x.mid"); fail()
        } catch (e: IllegalArgumentException) { assertTrue(e.message!!.length > 10) }
        val r = java.util.Random(4)
        repeat(300) {
            val x = head(1, 2, 480) + ByteArray(200).also(r::nextBytes)
            try { ScoreImport.parse(x, "x.mid") } catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun letraEnLatin1ConGuiones() {
        val l1 = Charsets.ISO_8859_1
        val f = head(0, 1, 480) + track(
            0 to text(3, "Voz"),
            0 to text(5, "Ni-", l1), 0 to b(0x90, 60, 90), 480 to b(60, 0),
            0 to text(5, "ño", l1), 0 to b(0x90, 62, 90), 480 to b(62, 0),
        )
        val t = ScoreImport.parse(f, "x.mid").tracks[0]
        assertEquals(listOf("Ni-", "ño"), t.part.notes.map { it.lyric })
        assertTrue(t.hasLyrics && t.likelyVocal && t.part.notes[0].newLine)
    }

    @Test fun karaokeConLetraEnPistaAparte() {
        val words = listOf("\\No", "che ", "de ", "paz", "/to", "do ", "duer", "me")
        val pitches = listOf(67, 69, 67, 64, 67, 69, 67, 64)
        val lyr = track(0 to text(3, "Words"), 0 to text(1, "@TNoche"), *words.mapIndexed { i, w -> (if (i == 0) 0 else 480) to text(1, w) }.toTypedArray())
        val mel = track(0 to text(3, "Melodia"), *pitches.flatMap { listOf(0 to b(0x93, it, 90), 480 to b(0x83, it, 0)) }.toTypedArray())
        val bass = track(0 to text(3, "Bass"), 0 to b(0xC1, 33), *List(4) { listOf(0 to b(0x91, 36, 90), 960 to b(0x81, 36, 0)) }.flatten().toTypedArray())
        val s = ScoreImport.parse(head(1, 3, 480) + lyr + bass + mel, "a.kar")
        assertEquals("Noche", s.title)
        val m = s.tracks.single { it.hasLyrics }
        assertEquals(pitches, m.part.notes.map { it.pitch })
        assertEquals(listOf("No-", "che", "de", "paz", "to-", "do", "duer-", "me"), m.part.notes.map { it.lyric })
        assertEquals(listOf(0, 4), m.part.notes.indices.filter { m.part.notes[it].newLine })
        assertEquals(listOf("Noche de paz", "todo duerme"), Lyrics.lines(s.score, m.part).map { it.text })
        // Una parte sin letra toma la de la melodía.
        val other = s.score.parts.first { it.id != m.part.id }
        assertEquals("Noche de paz", Lyrics.lines(s.score, other)[0].text)
        assertFalse(s.tracks.single { it.part.id == other.id }.likelyVocal)
    }

    @Test fun nombresDeCoro() {
        val names = listOf("SOPRANO", "Alto", "tenor", "Bass")
        val f = head(1, 4, 480) + names.mapIndexed { i, n -> track(0 to text(3, n), 0 to b(0x90, 72 - 7 * i, 90), 480 to b(72 - 7 * i, 0)) }.reduce { x, y -> x + y }
        val t = ScoreImport.parse(f, "x.mid").tracks
        assertEquals(listOf("S", "C", "T", "B"), t.map { it.suggestedInitial })
        assertTrue(t.all { it.likelyVocal })
    }

    @Test fun idaYVueltaDeTodoElRepertorio() {
        for (e in Catalog.entries()) {
            val s = Catalog.score(e.id)
            val r = ScoreImport.parse(MidiExport.write(s), "x.mid").score
            assertEquals(e.id, s.parts.map { it.name }, r.parts.map { it.name })
            for ((p, q) in s.parts.zip(r.parts)) {
                assertEquals("${e.id} ${p.id}", p.notes.map { it.pitch }, q.notes.map { it.pitch })
                assertEquals("${e.id} ${p.id}", p.notes.map { it.lyric }, q.notes.map { it.lyric })
                assertEquals("${e.id} ${p.id}", p.notes.map { it.newLine }, q.notes.map { it.newLine })
                for ((x, y) in p.notes.zip(q.notes)) assertTrue("${e.id} ${x.startMs} ${y.startMs}", abs(x.startMs - y.startMs) <= 3 && abs(x.endMs - y.endMs) <= 3)
            }
            // Si la anacrusa no llega a un pulso, el MIDI agrega uno en el tick 0.
            val back = r.beats.filter { it.ms >= s.beats[0].ms - 3 }
            val n = minOf(s.beats.size, back.size)
            assertTrue(e.id, abs(s.beats.size - back.size) <= 1)
            for (i in 0 until n) assertTrue("${e.id} pulso $i", abs(s.beats[i].ms - back[i].ms) <= 3)
            assertEquals(e.id, s.beats.take(n).map { it.downbeat }, back.take(n).map { it.downbeat })
        }
    }

    @Test fun transposicionYTempoVariable() {
        val beats = listOf(0, 500, 1000, 1500, 2500, 3500, 4500, 5500).mapIndexed { i, t -> Beat(t, i % 4 == 0) }
        val s = Score(listOf(Part("a", "Voz", listOf(Note(250, 1000, 60, lyric = "la"), Note(2000, 4000, 62)))), beats, 6500)
        val n = ScoreImport.parse(MidiExport.write(s, mapOf("a" to -3)), "x.mid").score.parts[0].notes
        assertEquals(listOf(Triple(250, 1000, 57), Triple(2000, 4000, 59)), n.map { Triple(it.startMs, it.endMs, it.pitch) })
        assertNull(n[1].lyric)
    }
}
