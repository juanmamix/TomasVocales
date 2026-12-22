package com.juanmamix.tomasvocales.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MusicXmlTest {
    private fun doc(parts: String, list: String = """<score-part id="P1"><part-name>Voz</part-name></score-part>""") =
        """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE score-partwise PUBLIC "-//Recordare//DTD MusicXML 3.1 Partwise//EN" "http://www.musicxml.org/dtds/partwise.dtd">
<score-partwise version="3.1"><work><work-title>Prueba</work-title></work><part-list>$list</part-list>$parts</score-partwise>""".toByteArray()
    private val attrs = """<attributes><divisions>2</divisions><time><beats>4</beats><beat-type>4</beat-type></time></attributes><direction><sound tempo="120"/></direction>"""
    private fun n(step: String, oct: Int, dur: Int, extra: String = "", alter: Int = 0, pre: String = "") =
        "<note>$pre<pitch><step>$step</step>${if (alter != 0) "<alter>$alter</alter>" else ""}<octave>$oct</octave></pitch><duration>$dur</duration>$extra</note>"
    private fun lyr(t: String, syl: String = "single", verse: Int = 1) = """<lyric number="$verse"><syllabic>$syl</syllabic><text>$t</text></lyric>"""
    private fun parse(x: ByteArray, name: String = "x.musicxml") = ScoreImport.parse(x, name)

    @Test fun ligadurasPuntillosYLetra() {
        val s = parse(doc("""<part id="P1"><measure number="1">$attrs${n("C", 4, 3, lyr("No", "begin"))}${n("D", 4, 1, lyr("che", "end"))}${n("F", 4, 4, """<tie type="start"/>""" + lyr("paz"), 1)}</measure>
            <measure number="2">${n("F", 4, 4, """<tie type="stop"/>""", 1)}<note><rest/><duration>4</duration></note></measure></part>"""))
        assertEquals("Prueba", s.title)
        assertEquals(listOf(listOf(0, 750, 60), listOf(750, 1000, 62), listOf(1000, 3000, 66)), s.score.parts[0].notes.map { listOf(it.startMs, it.endMs, it.pitch) })
        assertEquals(listOf("No-", "che", "paz"), s.score.parts[0].notes.map { it.lyric })
        assertEquals(4000, s.score.endMs)
        assertEquals(listOf(0, 4), s.score.beats.indices.filter { s.score.beats[it].downbeat })
    }

    @Test fun anacrusaTresillosYTransposicion() {
        val s = parse(doc("""<part id="P1"><measure number="0" implicit="yes"><attributes><divisions>6</divisions><time><beats>3</beats><beat-type>4</beat-type></time><transpose><chromatic>-2</chromatic></transpose></attributes>
            <direction><direction-type><metronome><beat-unit>quarter</beat-unit><per-minute>60</per-minute></metronome></direction-type></direction>${n("G", 4, 6)}</measure>
            <measure number="1">${n("C", 5, 2)}${n("D", 5, 2)}${n("E", 5, 2)}${n("C", 5, 12)}</measure></part>"""))
        assertEquals(listOf(0 to 65, 1000 to 70, 1333 to 72, 1667 to 74, 2000 to 70), s.score.parts[0].notes.map { it.startMs to it.pitch })
        assertEquals(listOf(false, true, false, false), s.score.beats.map { it.downbeat })
    }

    @Test fun repeticionConCasillasYEstrofas() {
        val s = parse(doc("""<part id="P1"><measure number="1">$attrs<barline location="left"><repeat direction="forward"/></barline>${n("C", 4, 8, lyr("uno") + lyr("dos", verse = 2))}</measure>
            <measure number="2"><barline location="left"><ending number="1" type="start"/></barline>${n("D", 4, 8)}<barline location="right"><ending number="1" type="stop"/><repeat direction="backward"/></barline></measure>
            <measure number="3"><barline location="left"><ending number="2" type="start"/></barline>${n("E", 4, 8)}</measure></part>"""))
        assertEquals(listOf(60, 62, 60, 64), s.score.parts[0].notes.map { it.pitch })
        assertEquals(listOf("uno", null, "dos", null), s.score.parts[0].notes.map { it.lyric })
        assertEquals(8000, s.score.endMs)
    }

    private fun v(x: Int, st: Int) = "<voice>$x</voice><staff>$st</staff>"
    @Test fun satbEnDosPentagramas() {
        val back = "<backup><duration>8</duration></backup>"
        val x = doc("""<part id="P1"><measure number="1">$attrs${n("G", 4, 8, v(1, 1) + lyr("la"))}$back${n("E", 4, 8, v(2, 1))}$back${n("C", 4, 8, v(5, 2))}$back${n("C", 3, 8, v(6, 2))}</measure></part>""")
        val s = parse(x)
        assertEquals(listOf(67, 64, 60, 48), s.score.parts.map { it.notes.single().pitch })
        assertEquals(listOf("Soprano", "Contralto", "Tenor", "Bajo"), s.tracks.map { it.suggestedName })
        // El mismo archivo comprimido.
        val o = ByteArrayOutputStream()
        ZipOutputStream(o).use { z ->
            z.putNextEntry(ZipEntry("META-INF/container.xml"))
            z.write("""<container><rootfiles><rootfile full-path="p/a.xml"/></rootfiles></container>""".toByteArray())
            z.putNextEntry(ZipEntry("p/a.xml")); z.write(x)
        }
        assertEquals(s, parse(o.toByteArray(), "x.mxl"))
    }

    @Test fun acordes() {
        val s = parse(doc("""<part id="P1"><measure number="1">$attrs${n("G", 4, 8)}${n("E", 4, 8, pre = "<chord/>")}${n("C", 4, 8, pre = "<chord/>")}</measure></part>"""))
        assertEquals(3, s.tracks[0].polyphony)
        assertEquals(setOf(0), s.score.parts[0].notes.map { it.startMs }.toSet())
    }

    /** Coral exportado con music21; el .mid lo escribió también music21, así que es una lectura independiente. */
    @Test fun coralDeMusic21() {
        fun res(n: String) = javaClass.classLoader!!.getResourceAsStream("partituras/$n")!!.readBytes()
        val xml = parse(res("coral.musicxml"))
        assertEquals(xml.score, parse(res("coral.mxl"), "coral.mxl").score)
        assertEquals(listOf("S", "C", "T", "B"), xml.tracks.map { it.suggestedInitial })
        val mid = ScoreImport.parse(res("coral.mid"), "coral.mid")
        assertEquals(xml.score.parts.size, mid.score.parts.size)
        for ((a, b) in xml.score.parts.zip(mid.score.parts)) {
            assertEquals(b.notes.map { it.pitch }, a.notes.map { it.pitch })
            for ((x, y) in a.notes.zip(b.notes)) assertTrue("${x.startMs} ${y.startMs}", kotlin.math.abs(x.startMs - y.startMs) <= 3)
        }
    }
}
