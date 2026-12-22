package com.juanmamix.tomasvocales.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp

class CalibrationTest {
    private val p = ClapPattern(SR)

    /** Grabación simulada: aplausos con demora [lat] y pulso humano, ruido de sala y, si se pide, fuga de la pista. */
    private fun record(lat: (Int) -> Double?, jitter: Double, leak: Float = 0f, leakMs: Double = 0.0, extra: List<Double> = emptyList(), seed: Long = 1): List<Pair<Double, Float>> {
        val r = Random(seed)
        val n = p.totalFrames.toInt()
        val x = FloatArray(n) { (r.nextGaussian() * 0.0015).toFloat() }
        fun clap(ms: Double) {
            val a = 0.25 + r.nextDouble() * 0.4; val s = (ms * SR / 1000).toInt()
            for (i in 0 until 3000) if (s + i in 0 until n) x[s + i] += (a * r.nextGaussian() * 0.5 * exp(-i / 350.0) * minOf(1.0, i / 20.0)).toFloat()
        }
        p.clapMs.forEachIndexed { i, c -> lat(i)?.let { clap(c + it + r.nextGaussian() * jitter) } }
        extra.forEach { clap(it) }
        if (leak > 0) {
            val b = FloatArray(n * 2); p.render(0, b, n); val d = (leakMs * SR / 1000).toInt()
            for (i in d until n) x[i] += b[2 * (i - d)] * leak
        }
        val det = ClapDetector(SR); val s = shorts(x)
        for (q in 0 until n - 960 step 960) det.feed(s.copyOfRange(q, q + 960), 960)
        return det.claps.map { it.frame * 1000.0 / SR to it.amp }
    }

    @Test fun `mide de -50 a 700 ms, con y sin fuga de la pista`() {
        for (lat in listOf(-50.0, 40.0, 184.0, 320.0, 700.0)) for (leak in listOf(0f, 0.5f)) {
            val c = record({ lat }, 12.0, leak, 25.0, seed = lat.toLong() + 100)
            val r = LatencyEstimator.estimate(p.clapMs, c)
            assertTrue("lat $lat leak $leak: ${(r as? CalibrationResult.Bad)?.message}", r is CalibrationResult.Ok)
            r as CalibrationResult.Ok
            println("calibración $lat fuga=$leak: ${"%.1f".format(r.latencyMs)} ±${"%.1f".format(r.spreadMs)} (${c.size} golpes, ${r.matched.size} emparejados)")
            assertEquals(lat, r.latencyMs, 10.0)
            assertEquals(12, r.matched.size)
        }
    }
    @Test fun `la pista sola no se confunde con aplausos`() {
        val c = record({ null }, 0.0, 0.9f, 10.0)
        assertEquals(0, c.size); assertTrue(LatencyEstimator.estimate(p.clapMs, c) is CalibrationResult.Bad)
    }
    @Test fun `faltan algunos y sobra ruido`() {
        val c = record({ if (it in listOf(2, 7, 9)) null else 210.0 }, 14.0, extra = listOf(6000.0, 11111.0))
        assertEquals(210.0, (LatencyEstimator.estimate(p.clapMs, c) as CalibrationResult.Ok).latencyMs, 14.0)
    }
    @Test fun `rechaza bimodal, disperso y pocos aplausos`() {
        fun bad(l: (Int) -> Double?, j: Double, e: List<Double> = emptyList()) {
            val r = LatencyEstimator.estimate(p.clapMs, record(l, j, extra = e))
            println((r as? CalibrationResult.Bad)?.message ?: "ACEPTÓ ${(r as CalibrationResult.Ok).latencyMs}")
            assertTrue(r is CalibrationResult.Bad)
        }
        bad({ if (it % 2 == 0) 100.0 else 190.0 }, 6.0)
        bad({ if (it % 2 == 0) 80.0 else 400.0 }, 6.0)
        bad({ 150.0 }, 75.0)
        bad({ if (it < 4) 150.0 else null }, 8.0)
        bad({ 100.0 }, 8.0, p.clapMs.map { it + 450 })
    }
    @Test fun `los intervalos no se confunden entre si`() {
        for (i in p.clapMs.indices) for (j in 0 until i) assertTrue(abs(p.clapMs[i] - p.clapMs[j]) > LatencyEstimator.MAX_LAG - LatencyEstimator.MIN_LAG)
    }
    @Test fun `con toques mide igual y habla de toques`() {
        val r = Random(3)
        for (lat in listOf(40.0, 184.0, 320.0)) {
            // El dedo se escapa en uno de los tics y se saltea un golpe.
            val t = p.clapMs.filterIndexed { i, _ -> i != 5 }.map { it + lat + r.nextGaussian() * 15 to 1f } + (p.clapMs[7] - ClapPattern.TICK + lat to 1f)
            val m = LatencyEstimator.estimate(p.clapMs, t.sortedBy { it.first }, touch = true)
            assertEquals(lat, (m as CalibrationResult.Ok).latencyMs, 12.0)
        }
        for (t in listOf(emptyList(), p.clapMs.take(4).map { it + 100 to 1f }, p.clapMs.map { it + 100 + r.nextGaussian() * 80 to 1f })) {
            val m = (LatencyEstimator.estimate(p.clapMs, t, touch = true) as CalibrationResult.Bad).message
            println(m); assertTrue(m, "plau" !in m && "palma" !in m && ("toc" in m || "toque" in m))
        }
    }
}
