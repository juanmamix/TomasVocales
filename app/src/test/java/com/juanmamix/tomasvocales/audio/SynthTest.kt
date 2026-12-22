package com.juanmamix.tomasvocales.audio

import com.juanmamix.tomasvocales.data.AudioSource
import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.GuidePreset
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.SourceRole
import com.juanmamix.tomasvocales.data.Take
import com.juanmamix.tomasvocales.data.Voice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class SynthTest {
    private val scale = listOf(60, 62, 64, 65, 67, 69, 71, 72)
    private val syl = listOf("la", "me", "sol", "quie", "ro", "luz", "ti", null)
    private val part = Part("p", "S", scale.mapIndexed { i, m -> Note(i * 600, i * 600 + 600, m, lyric = syl[i]) })

    @Test fun `coro y piano afinados, sin recorte y con silencio al final`() {
        for (tb in Timbre.values()) for (tr in listOf(-12, 0, 5)) {
            val f = tmp("syn"); val len = SR * 7L
            val t0 = System.nanoTime()
            Synth.renderPart(part, tr, SR, len, tb, f)
            val ms = (System.nanoTime() - t0) / 1e6
            assertEquals(len * 2, f.length())
            val y = readAll(f); val s = shorts(y); val t = PitchTracker(SR)
            val err = ArrayList<Double>()
            for (p in 0..s.size - 480 step 480) {
                val r = t.feed(s.copyOfRange(p, p + 480), 480) ?: continue
                val c = (p + 480 - t.delayFrames) * 1000.0 / SR
                val i = (c / 600).toInt(); val inNote = c - i * 600
                if (i < scale.size && inNote in 130.0..560.0) err += 100.0 * (r.midi - scale[i] - tr)
            }
            val pk = y.maxOf { abs(it) }
            println("$tb $tr: ${err.size} lecturas, medio ${"%.1f".format(err.average())}, peor ${"%.1f".format(err.maxOf { abs(it) })} cents, pico $pk, rms ${"%.1f".format(db(rms(y, 0, SR * 4)))} dB, $ms ms")
            assertTrue(err.size > 250); assertTrue(abs(err.average()) < 5); assertTrue(err.maxOf { abs(it) } < 35)
            assertTrue(pk in 0.1f..0.95f)
            assertTrue(rms(y, SR * 6, SR * 7) < 0.001)
        }
    }
    @Test fun `ligado - la voz no se corta entre notas y no hay clicks`() {
        val f = tmp("leg"); Synth.renderPart(part, 0, SR, SR * 6L, Timbre.CHOIR, f)
        val y = readAll(f); val w = SR / 50
        val e = (0 until y.size / w).map { rms(y, it * w, it * w + w) }
        val mean = e.subList(10, 230).average()
        println("ligado: mínimo/medio ${e.subList(10, 230).min() / mean}")
        assertTrue(e.subList(10, 230).min() > mean * 0.25)
        var d2 = 0f; for (i in 2 until y.size) d2 = maxOf(d2, abs(y[i] - 2 * y[i - 1] + y[i - 2]))
        println("segunda diferencia máx $d2"); assertTrue(d2 < 0.35f)
    }
    @Test fun `vocales castellanas`() {
        for ((s, v) in mapOf("que" to 'e', "gui-" to 'i', "ción" to 'o', "guar" to 'a', "Tú" to 'u', "y" to 'i', "mm" to null)) assertEquals(s, v, Synth.vowelOf(s))
    }
    @Test fun `acordes en lineas separadas y cache por contenido`() {
        val ch = listOf(Note(0, 1000, 60), Note(0, 1000, 64), Note(0, 1000, 67), Note(1000, 2000, 62), Note(1000, 2000, 65))
        assertEquals(3, Synth.lanes(ch).size); assertEquals(1, Synth.lanes(part.notes).size)
        val a = Synth.cacheName(part, 0, SR, 1000, Timbre.CHOIR)
        assertEquals(a, Synth.cacheName(part.copy(id = "otra", name = "x"), 0, SR, 1000, Timbre.CHOIR))
        assertNotEquals(a, Synth.cacheName(part, 1, SR, 1000, Timbre.CHOIR)); assertNotEquals(a, Synth.cacheName(part, 0, SR, 1000, Timbre.PIANO))
    }
    @Test fun `metronomo en su lugar`() {
        val f = tmp("clk"); Synth.renderClicks(listOf(Beat(0, true), Beat(500, false), Beat(1000, false)), SR, SR * 2L, f)
        val y = readAll(f); assertEquals(SR * 2, y.size)
        for (b in listOf(0, 24000, 48000)) assertTrue(rms(y, b, b + 500) > 0.05)
        assertEquals(0.0, rms(y, 5000, 23999), 0.0)
        assertTrue(y.take(500).maxOf { abs(it) } > y.slice(24000..24500).maxOf { abs(it) })
    }

    // ---- Pistas de una canción ----
    private fun song(repo: SongRepository, bases: Boolean, transpose: Int = 0): Song {
        val id = "s${System.nanoTime()}"
        repo.dir(id).mkdirs()
        val n = SR * 3
        fun put(f: File, data: FloatArray) = PcmWriter(f).use { it.write(data, data.size) }
        put(repo.file(id, "base.pcm"), FloatArray(n * 2) { (0.2 * Math.sin(2 * Math.PI * 440 * (it / 2) / SR)).toFloat() })
        put(repo.file(id, "stem.pcm"), sine(330.0, n, 0.2))
        put(repo.takeVocal(id, "tA"), sine(300.0, n, 0.05))
        val p2 = part.copy(id = "p2", notes = part.notes.map { it.copy(pitch = it.pitch - 7) })
        val src = listOf(AudioSource("stem", "S", "stem.pcm", 1, n.toLong(), SourceRole.VOICE, "B")) + if (bases) listOf(AudioSource("base", "B", "base.pcm", 2, n.toLong())) else emptyList()
        val take = Take("tA", 1, 0, audioStartFrame = -4800, videoStartMs = 0.0, latencyMs = 100.0, vocalFrames = n.toLong())
        return repo.create(Song(id, title = "x", lengthFrames = n.toLong(), createdAt = 0, sources = src, score = Score(listOf(part, p2), listOf(Beat(0, true)), 4800),
            voices = listOf(Voice("A", "A", "A", 0, "p", takes = listOf(take), finalTakeId = "tA"), Voice("B", "B", "B", 1, "p2"), Voice("C", "C", "C", 2)), transpose = transpose))
    }
    private fun repo() = SongRepository(File.createTempFile("repo", "").let { it.delete(); it.mkdirs(); it })

    @Test fun `full - una sola guia por voz`() {
        val r = repo(); val s = song(r, true); val t = SongTracks.full(r, s).associateBy { it.id }
        assertEquals(setOf("voice:A", "part:A", "part:B", "src:stem", "src:base", "click"), t.keys)
        assertEquals(setOf("voice:A", "src:stem", "src:base"), t.values.filter { !it.muted }.map { it.id }.toSet())
        val v = t.getValue("voice:A")
        assertEquals(-9600L, v.offsetFrames); assertEquals(0L, v.inFrame)
        val stats = r.get(s.id)!!.voice("A")!!.finalTake!!
        assertEquals(0.05f, stats.peak, 0.001f); assertEquals(0.0354f, stats.rms, 0.001f)
        assertEquals(0.085f, stats.rms * v.baseGain * 0.7071f, 0.002f)
        // Ajuste fino en vivo.
        val moved = r.updateTake(s.id, "A", "tA") { it.copy(nudgeMs = 50.0, inFrame = 20000) }
        SongTracks.sync(t.values.toList(), moved, false)
        assertEquals(-12000L, v.offsetFrames); assertEquals(20000L, v.inFrame)
    }
    @Test fun `guias segun preset`() {
        val r = repo(); val s = song(r, true); val nb = song(r, false)
        fun ids(x: Song, v: String, p: GuidePreset, m: Boolean = false) = SongTracks.guideFor(r, x, v, p, m).map { it.id }.toSet()
        assertEquals(setOf("part:A"), ids(s, "A", GuidePreset.MY_LINE)); assertEquals(setOf("src:base", "click"), ids(s, "C", GuidePreset.MY_LINE, true))
        assertEquals(setOf("part:B", "src:base"), ids(s, "B", GuidePreset.MY_LINE_AND_BASE)); assertEquals(setOf("part:B", "part:A"), ids(nb, "B", GuidePreset.MY_LINE_AND_BASE))
        assertEquals(setOf("voice:A", "part:B"), ids(s, "B", GuidePreset.RECORDED_CHOIR)); assertEquals(setOf("part:B", "voice:A", "src:base"), ids(s, "B", GuidePreset.EVERYTHING))
    }
    @Test fun `export y transposicion de bases cacheada`() {
        val r = repo(); val s = song(r, true, transpose = 3)
        assertEquals(listOf("voice:A"), SongTracks.forExport(r, s).map { it.id })
        val s2 = s.copy(mix = s.mix.copy(guideGain = 0.5f))
        val g = SongTracks.forExport(r, s2)
        assertEquals(listOf("voice:A", "src:base"), g.map { it.id })
        val b = g[1]; assertEquals("cache", b.file.parentFile!!.name); assertEquals(0.5f, b.gain, 0f); assertEquals(false, b.muted)
        val y = readAll(b.file); assertEquals(440 * Math.pow(2.0, 0.25), freqOf(FloatArray(y.size / 2) { y[2 * it] }, SR, 2 * SR), 0.5)
        assertEquals(b.file, SongTracks.forExport(r, s2)[1].file)
        val src = OfflineMix.forExport(r, s, SR.toLong(), SR * 2L); val buf = ShortArray(2048); var n = 0L
        while (true) { val k = src.read(buf, 1024); if (k <= 0) break; n += k }
        assertEquals(SR + OfflineMix.tailFrames(s), n)
    }
}

/** Escribe ejemplos para escuchar o analizar con otras herramientas: -Dejemplos=carpeta (no corre por defecto). */
class SynthSamples {
    @Test fun ejemplos() {
        val dir = System.getenv("TV_EJEMPLOS")?.let { File(it) } ?: return
        val soprano = listOf(67, 67, 69, 71, 72, 71, 69, 67); val alto = listOf(62, 64, 64, 67, 67, 67, 66, 62); val tenor = listOf(59, 60, 60, 62, 64, 62, 60, 59); val bajo = listOf(43, 48, 45, 43, 40, 43, 38, 43)
        val syl = listOf("ah", null, "o", "la", "luz", "que", "vi", "ah")
        for ((n, l) in mapOf("s" to soprano, "a" to alto, "t" to tenor, "b" to bajo)) {
            val p = Part(n, n, l.mapIndexed { i, m -> Note(i * 900, (i + 1) * 900 + if (i == 7) 1200 else 0, m, lyric = syl[i]) })
            Synth.renderPart(p, 0, SR, SR * 10L, Timbre.CHOIR, File(dir, "$n.pcm"))
        }
        Synth.renderPart(Part("l", "l", listOf(Note(0, 8000, 60, lyric = "ah"))), 0, SR, SR * 10L, Timbre.CHOIR, File(dir, "largo.pcm"))
        val tr = listOf("s" to -0.4f, "a" to 0.3f, "t" to -0.15f, "b" to 0.1f).map { (n, p) -> MixTrack("part:$n", File(dir, "$n.pcm"), 1, 0, Bus.GUIDE, pan = p) }
        val src = OfflineMix.source(tr, SR, 0, SR * 9L, SR * 2L, 0.3f, 0.6f)
        PcmWriter(File(dir, "coro_estereo.pcm")).use { w ->
            val b = ShortArray(2048)
            while (true) { val n = src.read(b, 1024); if (n <= 0) break; w.write(FloatArray(n * 2) { b[it] / 32767f }, n * 2) }
        }
    }
}
