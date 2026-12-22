package com.juanmamix.tomasvocales.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class PitchTest {
    private val normal = DoubleArray(12) { 1.0 / (it + 1) }
    private val weakFund = doubleArrayOf(0.08, 1.0, 0.7, 0.5, 0.4, 0.2, 0.1)
    private val strong2 = doubleArrayOf(0.35, 1.0, 0.25, 0.3, 0.1)

    private fun track(x: FloatArray, sr: Int = SR, block: Int = 960): List<Pair<Double, PitchReading?>> {
        val t = PitchTracker(sr); val s = shorts(x)
        return (0..(s.size - block) step block).map { p -> (p + block - t.delayFrames).toDouble() / sr to t.feed(s.copyOfRange(p, p + block), block) }
    }

    private fun check(name: String, x: FloatArray, midiAt: (Double) -> Double, sr: Int = SR, limit: Double = 20.0) {
        val rd = track(x, sr).filter { it.first > 0.12 }
        val got = rd.filter { it.second != null }
        val errs = got.map { (t, r) -> 100 * (r!!.midi - midiAt(t)) }
        val worst = errs.maxOfOrNull { abs(it) } ?: 999.0
        println("pitch $name: cobertura ${got.size * 100 / rd.size} %, medio ${"%.1f".format(errs.average())}, peor ${"%.1f".format(worst)} cents")
        assertTrue("$name cobertura ${got.size}/${rd.size}", got.size >= rd.size * 0.93)
        assertTrue("$name peor $worst", worst < limit)
    }

    @Test fun `notas sostenidas de 60 a 1100 Hz, en 48 y 44,1 kHz`() {
        for (sr in listOf(48000, 44100)) for (m in 35..84) {
            val mid = m + 0.23
            val x = voice(0.6, { mid }, if (m > 74) doubleArrayOf(1.0, 0.4, 0.15) else normal, sr = sr)
            val e = track(x, sr).filter { it.first > 0.12 }.map { it.second }
            assertTrue("midi $m sr $sr ${e.map { it?.midi }}", e.all { it != null && abs(it.midi - mid) < 0.05 })
        }
    }
    @Test fun `fundamental debil y segundo armonico fuerte`() {
        for (m in listOf(41.0, 48.5, 57.0, 64.0, 70.0)) {
            check("fund. débil $m", voice(1.5, { m }, weakFund, noise = 0.01), { m })
            check("2o fuerte $m", voice(1.5, { m }, strong2, noise = 0.01), { m })
        }
    }
    @Test fun `senoide pura`() {
        for (m in 36..84 step 3) check("senoide $m", voice(0.6, { m.toDouble() }, doubleArrayOf(1.0)), { m.toDouble() }, limit = 6.0)
    }
    @Test fun `vibrato, ruido y glissando`() {
        val vib = { t: Double -> 62 + 0.5 * Math.sin(2 * Math.PI * 5.5 * t) }
        check("vibrato ±50", voice(3.0, { 62.0 }, normal, vibSemis = 0.5), vib)
        check("ruido 20 dB", voice(3.0, { 57.0 }, normal, noise = 0.025), { 57.0 })
        check("ruido 14 dB", voice(3.0, { 50.0 }, normal, noise = 0.05), { 50.0 }, limit = 30.0)
        check("glissando", voice(4.0, { 48 + 6 * it }, normal), { 48 + 6 * it }, limit = 25.0)
    }
    @Test fun `melodia sin saltos de octava falsos y con octavas de verdad`() {
        val notes = listOf(60.0, 72.0, 60.0, 67.0, 55.0, 67.0, 48.0, 60.0)
        val rd = track(voice(4.0, { t -> notes[(t / 0.5).toInt().coerceAtMost(notes.size - 1)] }, strong2, noise = 0.005), block = 480)
        var maxLag = 0.0
        for (i in notes.indices) {
            val seg = rd.filter { it.first >= i * 0.5 && it.first < (i + 1) * 0.5 - 0.02 }
            val ok = seg.first { it.second != null && abs(it.second!!.midi - notes[i]) < 0.3 }.first - i * 0.5
            maxLag = maxOf(maxLag, ok)
            assertTrue("nota $i ${seg.map { it.second?.midi }}", seg.filter { it.first > i * 0.5 + 0.08 }.all { it.second != null && abs(it.second!!.midi - notes[i]) < 0.3 })
        }
        println("cambio de nota: ${maxLag * 1000} ms después del centro de análisis")
    }
    @Test fun `silencio y ruido no son notas`() {
        val r = Random(1)
        assertTrue(track(FloatArray(SR)).all { it.second == null })
        val n = track(FloatArray(SR * 5) { (r.nextGaussian() * 0.05).toFloat() }).count { it.second != null }
        println("falsos en ruido: $n de 250"); assertTrue(n < 5)
        // Deja de informar enseguida al callarse.
        val x = voice(0.5, { 60.0 }, normal) + FloatArray(SR / 2)
        val t = PitchTracker(SR); val s = shorts(x); var end = 0
        for (p in 0 until s.size - 480 step 480) if (t.feed(s.copyOfRange(p, p + 480), 480) != null) end = p
        println("retardo del centro: ${t.delayFrames * 1000 / SR} ms; se apaga a los ${(end - SR / 2) * 1000 / SR} ms")
        assertTrue((end - SR / 2) < SR * 0.08)
        assertTrue(t.delayFrames <= SR * 0.06)
    }
    @Test fun `costo de proceso`() {
        val s = shorts(voice(20.0, { 57.0 }, normal)); val t = PitchTracker(SR)
        repeat(2) {
            val a = System.nanoTime(); val b = ShortArray(960)
            for (p in 0..s.size - 960 step 960) { System.arraycopy(s, p, b, 0, 960); t.feed(b, 960) }
            println("pitch: 20 s de audio en ${(System.nanoTime() - a) / 1e6} ms")
        }
    }

    // ---- Rango ----
    private fun range(x: FloatArray): RangeDetector {
        val d = RangeDetector(); val t = PitchTracker(SR); val s = shorts(x)
        for (p in 0..s.size - 960 step 960) d.add((p + 960.0) / SR, t.feed(s.copyOfRange(p, p + 960), 960))
        return d
    }
    @Test fun `barrido por notas`() {
        val lo = 43; val hi = 67
        val seq = (55 downTo lo) + (55..hi)
        val x = voice(seq.size * 0.7, { seq[(it / 0.7).toInt().coerceAtMost(seq.size - 1)].toDouble() }, strong2, vibSemis = 0.3, noise = 0.004)
        for (i in x.indices) if (i.toDouble() / SR % 0.7 > 0.6) x[i] *= 0.001f
        val r = range(x).result(0)
        println("rango $r")
        assertNotNull(r); assertEquals(lo, r!!.low); assertEquals(hi, r.high); assertTrue(r.comfortLow in lo + 2..lo + 3); assertTrue(r.comfortHigh in hi - 4..hi - 3)
    }
    @Test fun `glissando lento, extremos sostenidos`() {
        val at = { t: Double -> when { t < 1.5 -> 45.0; t < 9.5 -> 45 + (t - 1.5) * 3; else -> 69.0 } }
        val r = range(voice(11.0, at, normal))
        println("glissando ${r.held.keys} ${r.result(0)}")
        assertEquals(45, r.low); assertEquals(69, r.high)
        assertEquals(46, r.result(0)!!.comfortLow); assertEquals(67, r.result(0)!!.comfortHigh)
    }
    @Test fun `un solo tono, silencio, ruidos cortos y octavas falsas no cuentan`() {
        assertNull(range(FloatArray(SR * 2)).result(0))
        assertNull(range(voice(3.0, { 57.0 }, normal)).result(0))
        // Chillido corto muy arriba de una escala chica.
        val x = voice(4.2, { if (it < 3.5) 50.0 + (it / 0.5).toInt() else if (it < 3.65) 80.0 else 56.0 }, normal)
        assertEquals(56, range(x).high)
        val d = RangeDetector(); var t = 0.0
        for (i in 0 until 400) { t += 0.02; val n = 50 + i / 40; d.add(t, PitchReading(if (i in 200..215) n + 12f else n.toFloat(), 0.95f, 0.1f)) }
        assertEquals(59, d.high); assertEquals(50, d.low)
    }
}
