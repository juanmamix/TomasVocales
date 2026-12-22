package com.juanmamix.tomasvocales.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

class MixEngineTest {
    private fun render(e: MixEngine, max: Int = Int.MAX_VALUE, chunk: Int = 480, each: (Int) -> Unit = {}): FloatArray {
        val out = ArrayList<FloatArray>(); val b = FloatArray(chunk * 2); var t = 0
        while (t < max) { each(t); val n = e.render(b, chunk); if (n <= 0) break; out += b.copyOf(n * 2); t += n }
        val r = FloatArray(out.sumOf { it.size }); var p = 0
        for (o in out) { System.arraycopy(o, 0, r, p, o.size); p += o.size }
        return r
    }
    private fun dc(n: Int, v: Float) = pcmFile("dc", FloatArray(n) { v })
    private fun ramp(n: Int) = pcmFile("ramp", FloatArray(n) { it / 100000f })

    @Test fun `offset, arranque negativo y exactitud con limitador`() {
        // Un impulso en el frame 1000 del archivo, ubicado en -300: tiene que salir en la canción en 700.
        val imp = FloatArray(5000); imp[1000] = 0.5f
        val t = MixTrack("src:x", pcmFile("imp", imp), 1, -300, Bus.GUIDE)
        for (start in listOf(-2000L, 0L, 250L)) {
            val y = render(MixEngine(SR, listOf(t), start, 4000))
            assertEquals((4000 - start).toInt(), y.size / 2)
            val at = (0 until y.size / 2).maxByOrNull { abs(y[2 * it]) }!!
            assertEquals(700L, at + start)
            assertEquals(0.5f * 0.70711f, y[2 * at], 2e-4f)
            assertEquals(y[2 * at], y[2 * at + 1], 1e-6f)
        }
    }

    @Test fun `recorte con fundidos de 30 ms`() {
        val t = MixTrack("take:x", dc(SR, 0.5f), 1, 0, Bus.VOICE, inFrame = 10000, outFrame = 30000)
        val y = render(MixEngine(SR, listOf(t), 0, SR.toLong()))
        for (i in 0 until 10000) assertEquals(0f, y[2 * i], 0f)
        for (i in 30000 until SR) assertEquals(0f, y[2 * i], 0f)
        assertEquals(0.5f * 0.7071f, y[2 * 20000], 1e-3f)
        var step = 0f
        for (i in 1 until SR) step = max(step, abs(y[2 * i] - y[2 * i - 2]))
        assertTrue("escalón $step", step < 0.001f)
        assertEquals(0.5f * 0.7071f / 2, y[2 * (10000 + 720)], 0.01f)
    }

    @Test fun `rampas de volumen y silencio sin clicks`() {
        val t = MixTrack("src:x", dc(SR * 2, 0.5f), 1, 0, Bus.GUIDE)
        val y = render(MixEngine(SR, listOf(t), 0, SR.toLong())) { when (it) { 9600 -> t.muted = true; 19200 -> t.muted = false; 28800 -> t.gain = 2f; 38400 -> { t.gain = 1f; t.pan = 1f } } }
        var step = 0f
        for (i in 1 until y.size / 2) step = max(step, abs(y[2 * i] - y[2 * i - 2]))
        assertTrue("escalón $step", step < 0.004f)
        val full = 0.5f * 0.7071f
        assertTrue(abs(y[2 * (9600 + 960 + 240)]) < full * 0.08f)       // ~20 ms (+ la anticipación del limitador)
        assertEquals(0f, y[2 * 18000], 1e-4f)
        assertEquals(full, y[2 * 28000], 1e-3f)
        assertEquals(full * 2, y[2 * 38000], 1e-3f)
        assertEquals(0f, y[2 * 47000], 1e-3f); assertEquals(0.5f, y[2 * 47000 + 1], 1e-3f)
        assertTrue(t.level > 0.4f)
    }

    @Test fun `mover la toma mientras suena no hace click y queda en el lugar nuevo`() {
        val t = MixTrack("src:x", ramp(SR), 1, 0, Bus.GUIDE)
        val y = render(MixEngine(SR, listOf(t), 0, 40000)) { if (it == 9600) t.offsetFrames = 3000; if (it == 24000) t.inFrame = 26000; if (it == 28800) t.outFrame = 29900 }
        fun v(i: Int) = y[2 * i] / 0.70711f * 100000
        assertEquals(9000f, v(9000), 8f)
        assertEquals(12000f - 3000, v(12000), 8f)
        assertEquals(0f, v(25000), 0f)
        assertEquals(28000f - 3000, v(28000), 8f)
        assertEquals(0f, v(31000), 0f)
        var step = 0f
        for (i in 1 until 32000) step = max(step, abs(y[2 * i] - y[2 * i - 2]))
        assertTrue("escalón $step", step < 0.002f)
    }

    @Test fun `bucle exacto y mapa de posicion`() {
        val t = MixTrack("src:x", ramp(SR), 1, 0, Bus.GUIDE)
        val e = MixEngine(SR, listOf(t), 5000, SR.toLong())
        e.loop = MixEngine.Loop(8000, 11000)
        val y = render(e, 30000, chunk = 441)
        for (o in listOf(0, 2999, 5000, 5999, 6000, 6500, 7499, 10500, 16499, 25000)) {
            val exp = if (o < 6000) 5000.0 + o else 8000.0 + (o - 6000) % 3000
            assertEquals(exp, e.songFrameAt(o.toDouble()), 0.0)
            if ((o - 6000).mod(3000) in 200..2800) assertEquals("o=$o", exp.toFloat(), y[2 * o] / 0.70711f * 100000, 6f)
        }
    }

    @Test fun `la guia de un fragmento termina con fundido y sigue en silencio`() {
        // Como al grabar: cuenta previa, fragmento [12000, 24000) y cola en silencio mientras sigue el micrófono.
        val t = MixTrack("src:x", dc(SR, 0.5f), 1, 0, Bus.GUIDE)
        val e = MixEngine(SR, listOf(t), 2400, 24000, tailFrames = 12000, endFade = 2400)
        val y = render(e)
        assertEquals(24000 - 2400 + 12000, y.size / 2)
        assertEquals(0.35355f, y[2 * 18000], 1e-3f)
        assertTrue(y[2 * (24000 - 2400 - 1200)] in 0.15f..0.2f)
        for (i in 24000 - 2400 until y.size / 2) assertEquals(0f, y[2 * i], 0f)
        assertEquals(24000.0, e.songFrameAt(25000.0), 0.0); assertEquals(27400.0, e.songFrameAt(25000.0, clamp = false), 0.0)
    }

    @Test fun `paneo de potencia constante y estereo intacto al centro`() {
        for (p in listOf(-1f, -0.5f, 0f, 0.3f, 1f)) assertEquals(1f, panLeft(p) * panLeft(p) + panRight(p) * panRight(p), 1e-5f)
        val st = FloatArray(4000) { if (it % 2 == 0) 0.3f else -0.2f }
        val y = render(MixEngine(SR, listOf(MixTrack("src:s", pcmFile("st", st), 2, 0, Bus.GUIDE)), 0, 2000))
        assertEquals(0.3f, y[2000], 1e-3f); assertEquals(-0.2f, y[2001], 1e-3f)
    }

    @Test fun `la reverb solo toca voces y sintetizador, y el export tiene cola`() {
        val x = FloatArray(SR); System.arraycopy(sine(300.0, 4800), 0, x, 20000, 4800)
        val f = pcmFile("burst", x)
        fun tail(id: String, bus: Bus) = rms(render(MixEngine(SR, listOf(MixTrack(id, f, 1, 0, bus)), 0, SR.toLong(), wet = 0.8f, size = 0.7f)), 2 * 30000, 2 * 40000)
        assertEquals(0.0, tail("src:a", Bus.GUIDE), 1e-9); assertEquals(0.0, tail("click", Bus.CLICK), 1e-9)
        assertTrue(tail("part:a", Bus.GUIDE) > 0.005); assertTrue(tail("voice:a", Bus.VOICE) > 0.005)

        val loud = pcmFile("loud", sine(300.0, SR * 2, 0.9))
        val tr = (0 until 8).map { MixTrack("voice:$it", loud, 1, 0, Bus.VOICE) }
        val src = OfflineMix.source(tr, SR, 0, SR * 2L, SR.toLong(), 0.4f, 0.8f)
        val b = ShortArray(2048); val all = ArrayList<Short>()
        while (true) { val n = src.read(b, 1024); if (n <= 0) break; for (i in 0 until n * 2) all += b[i] }
        assertEquals(SR * 3, all.size / 2)
        val pk = all.maxOf { abs(it.toInt()) }
        println("export pico ${db(pk / 32767.0)} dBFS")
        assertTrue(db(pk / 32767.0) <= -0.99 && db(pk / 32767.0) > -1.6)
        assertTrue(all.subList(2 * (SR * 2 + 4800), 2 * (SR * 2 + 9600)).any { abs(it.toInt()) > 300 })
        assertTrue(all.takeLast(20).all { abs(it.toInt()) < 4 })
        assertTrue(abs(all[0].toInt()) < 10)
    }

    @Test fun `ganancia master llega a -1 dBFS sin pasarse de empuje`() {
        assertEquals(Limiter.MINUS_1_DB / 0.5f, OfflineMix.masterGain(0.5f, -8.0), 1e-4f)
        assertEquals(Limiter.MINUS_1_DB / 0.5f * 1.78f, OfflineMix.masterGain(0.5f, -40.0), 1e-3f)
        assertEquals(1f, OfflineMix.masterGain(0f, -70.0), 0f)
        val l = Loudness(SR); val s = sine(997.0, SR * 5, 1.0); l.feed(FloatArray(s.size * 2) { if (it % 2 == 0) s[it / 2] else 0f }, s.size)
        assertEquals(-3.01, l.lufs(), 0.1) // referencia de BS.1770: seno de 997 Hz a 0 dBFS en un canal
    }

    @Test fun `picos de onda`() {
        val f = pcmFile("w", FloatArray(1000) { if (it == 500) 0.8f else 0.1f })
        val p = Waveform.peaks(f, 1, -500, 1500, 4)
        assertEquals(0f, p[0], 0f); assertEquals(0.1f, p[1], 1e-3f); assertEquals(0.8f, p[2], 1e-3f); assertEquals(0f, p[3], 0f)
    }
}
