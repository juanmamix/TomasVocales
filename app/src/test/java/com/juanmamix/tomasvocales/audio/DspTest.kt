package com.juanmamix.tomasvocales.audio

import com.juanmamix.tomasvocales.data.Take
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.max

class DspTest {
    private fun resample(x: FloatArray, inR: Int, outR: Int): FloatArray {
        val out = ArrayList<Float>()
        val rs = SincResampler(inR.toDouble() / outR, 1)
        var p = 0
        val rnd = Random(4)
        while (p < x.size) { val n = minOf(1 + rnd.nextInt(3000), x.size - p); rs.process(x.copyOfRange(p, p + n), n) { b, m -> for (i in 0 until m) out += b[i] }; p += n }
        rs.flush(x.size.toLong() * outR / inR) { b, m -> for (i in 0 until m) out += b[i] }
        return out.toFloatArray()
    }

    @Test fun `remuestreo conserva tono, fase y largo, y no deja alias`() {
        for ((a, b) in listOf(44100 to 48000, 48000 to 44100, 22050 to 48000, 96000 to 48000)) {
            val f = 997.0
            val y = resample(sine(f, a * 2, 0.5, a), a, b)
            assertEquals(2 * b, y.size)
            val ref = sine(f, 2 * b, 0.5, b)
            var e = 0f
            for (i in 500 until y.size - 500) e = max(e, abs(y[i] - ref[i]))
            println("remuestreo $a-$b error máx ${db(e.toDouble())} dB")
            assertTrue("$a-$b $e", e < 0.002f)
        }
        val alias = resample(sine(30000.0, 96000, 0.5, 96000), 96000, 48000)
        assertTrue(db(rms(alias, 1000, alias.size - 1000)) < -65)
    }

    @Test fun `el limitador nunca pasa de -1 dBFS y no toca lo que ya entra`() {
        val r = Random(2)
        val lim = Limiter(SR)
        val n = SR * 3
        val b = FloatArray(n * 2) { i -> val t = i / 2; (if (t in SR..2 * SR) 3.0 else 0.2).toFloat() * r.nextGaussian().toFloat().coerceIn(-3f, 3f) / 3f * (if (t % 9973 == 0) 6f else 1f) }
        val src = b.copyOf()
        lim.process(b, n)
        assertTrue(b.maxOf { abs(it) } <= 0.89126f)
        val quiet = Limiter(SR); val q = FloatArray(4000) { 0.4f * src[it].coerceIn(-1f, 1f) }; val q0 = q.copyOf()
        quiet.process(q, 2000)
        for (i in quiet.latency until 2000) assertEquals(q0[2 * (i - quiet.latency)], q[2 * i], 1e-6f)
    }

    @Test fun `reverb estable, decae segun el tamaño y es estereo`() {
        for (size in listOf(0f, 0.6f, 1f)) {
            val rv = Reverb(SR, 1f, size)
            val n = 480
            val y = FloatArray(SR * 8 * 2)
            for (k in 0 until y.size / (2 * n)) {
                val send = FloatArray(n * 2); if (k == 0) { send[200] = 1f; send[201] = 1f }
                val out = FloatArray(n * 2)
                rv.process(send, out, n)
                System.arraycopy(out, 0, y, k * n * 2, n * 2)
            }
            // Pendiente de la curva de Schroeder entre -5 y -25 dB.
            val e = DoubleArray(y.size / 2); var acc = 0.0
            for (i in e.indices.reversed()) { acc += y[2 * i] * y[2 * i]; e[i] = acc }
            val t5 = e.indexOfFirst { it < e[0] * 0.316 }; val t25 = e.indexOfFirst { it < e[0] * 0.00316 }
            val rt = (t25 - t5) * 3.0 / SR
            var lr = 0.0; var ll = 0.0; var rr = 0.0
            for (i in 0 until SR) { lr += y[2 * i] * y[2 * i + 1]; ll += y[2 * i] * y[2 * i]; rr += y[2 * i + 1] * y[2 * i + 1] }
            val corr = lr / Math.sqrt(ll * rr)
            println("reverb size=$size rt60 nominal ${rv.rt60} medido $rt correlación L/R $corr balance ${ll / rr}")
            assertTrue(rt in rv.rt60 * 0.45..rv.rt60 * 1.3)
            assertTrue(abs(corr) < 0.4)
            assertTrue(ll / rr in 0.5..2.0)
        }
        // Un minuto de ruido fuerte con parámetros moviéndose: no explota.
        val rv = Reverb(SR, 1f, 1f); val r = Random(1); var pk = 0f
        repeat(6000) { k ->
            rv.size = (k % 100) / 100f
            val s = FloatArray(960) { r.nextFloat() * 2 - 1 }; val o = FloatArray(960)
            rv.process(s, o, 480); pk = max(pk, o.maxOf { abs(it) })
        }
        println("reverb pico con ruido a fondo $pk"); assertTrue(pk < 6f)
        for (w in listOf(0.25f, 0.5f, 1f)) for (size in listOf(0.2f, 0.9f)) {
            val v = Reverb(SR, w, size); var sIn = 0.0; var sOut = 0.0
            repeat(800) { k ->
                val s = FloatArray(960) { (r.nextGaussian() * 0.1).toFloat() }; val o = FloatArray(960)
                v.process(s, o, 480)
                if (k > 400) { sIn += s.sumOf { (it * it).toDouble() }; sOut += o.sumOf { (it * it).toDouble() } }
            }
            println("reverb wet=$w size=$size: ${10 * Math.log10(sOut / sIn)} dB respecto de la seca")
        }
    }

    @Test fun `cambio de altura mantiene duracion, tono y ataques`() {
        val n = SR * 3
        for (st in listOf(-12, -5, -1, 1, 3, 7, 12)) {
            val x = FloatArray(n * 2)
            val a = sine(440.0, n, 0.4); val b = sine(660.0, n, 0.3)
            for (i in 0 until n) { x[2 * i] = a[i]; x[2 * i + 1] = b[i] }
            val out = tmp("ps")
            val t0 = System.nanoTime()
            AudioImport.pitchShift(pcmFile("in", x), 2, SR, st, out)
            val ms = (System.nanoTime() - t0) / 1e6
            val y = readAll(out)
            assertEquals(x.size, y.size)
            val l = FloatArray(n) { y[2 * it] }; val r = FloatArray(n) { y[2 * it + 1] }
            val k = Math.pow(2.0, st / 12.0)
            val c1 = 1200 * Math.log(freqOf(l, SR, 2 * SR) / (440 * k)) / Math.log(2.0)
            val c2 = 1200 * Math.log(freqOf(r, SR, 2 * SR) / (660 * k)) / Math.log(2.0)
            println("pitchShift $st: ${"%.2f %.2f".format(c1, c2)} cents, nivel ${"%.2f".format(db(rms(l, SR, 2 * SR) / rms(a)))} dB, $ms ms para 3 s")
            assertTrue(abs(c1) < 3 && abs(c2) < 3)
            assertTrue(abs(db(rms(l, SR, 2 * SR) / rms(a))) < 1)
        }
        // Golpes: la posición no se corre.
        val hit = FloatArray(n); val rnd = Random(5)
        for (h in 1..4) for (i in 0 until 2000) hit[h * SR / 2 + i] = (rnd.nextGaussian() * 0.3 * Math.exp(-i / 300.0)).toFloat()
        for (st in listOf(-7, 5)) {
            val out = tmp("hit"); AudioImport.pitchShift(pcmFile("h", hit), 1, SR, st, out)
            val y = readAll(out)
            for (h in 1..4) {
                val c = h * SR / 2
                val pk = (c - 4000 until c + 4000).maxByOrNull { i -> var e = 0f; for (j in 0 until 96) e += y[i + j] * y[i + j]; e }!!
                println("golpe st=$st corrido ${(pk - c) * 1000.0 / SR} ms")
                assertTrue(abs(pk - c) < SR * 0.02)
            }
        }
    }

    @Test fun `relojes - regresion con jitter y atipicos`() {
        val r = Random(9)
        for (ppm in listOf(0.0, 80.0, -120.0)) {
            val c = StreamClock(SR)
            val rate = SR * (1 + ppm / 1e6)
            val t0 = 5_000_000_000_000L
            for (i in 0 until 3000) {
                val t = t0 + i * 20_000_000L
                var f = 1000 + (t - t0) / 1e9 * rate + r.nextGaussian() * 0.0008 * SR
                if (i < 10) f -= SR * 0.06            // arranque Bluetooth: las primeras vienen corridas
                if (i % 37 == 0) f += SR * 0.03
                c.add(f.toLong(), t)
            }
            val line = c.line()!!
            for (s in listOf(0, 30, 60)) {
                val e = (line.frameAt((t0 + s * 1_000_000_000L).toDouble()) - (1000 + s * rate)) * 1000 / SR
                println("reloj ppm=$ppm t=${s}s error ${"%.3f".format(e)} ms"); assertTrue(abs(e) < 0.4)
            }
        }
        // Toma corta: usa la pendiente nominal.
        val c = StreamClock(SR); for (i in 0 until 40) c.add((i * 960 + r.nextGaussian() * 40).toLong(), i * 20_000_000L)
        assertEquals(-4800.0, c.line()!!.frameAt(-1e8), 60.0)
    }

    @Test fun `posicion en vivo suave y monotona`() {
        val r = Random(11); val c = StreamClock(SR)
        var last = 0.0; var worst = 0.0; var f0 = 0.0
        assertEquals(0.0, c.live(0), 0.0)
        for (i in 0 until 4000) {
            val t = i * 8_333_333L
            if (i % 3 == 0 && i > 12) c.add((t / 1e9 * SR - 4800 + r.nextGaussian() * 0.002 * SR).toLong().coerceAtLeast(1), t)
            val p = c.live(t)
            assertTrue(p >= last)
            if (i > 60) worst = max(worst, abs((p - last) - SR / 120.0) / (SR / 120.0))
            last = p; f0 = t / 1e9 * SR - 4800
        }
        println("peor variación de velocidad ${worst * 100} %")
        assertTrue(worst < 0.08)
        assertEquals(f0, last, SR * 0.002)
    }

    @Test fun `audioStartFrame con startFrame distinto de cero y cuenta previa`() {
        // Se graba desde los 12 s con 2 s de cuenta: el stream arranca en la canción a los 10 s. En el
        // instante t (s) se oye 10 + (t - 0,44); el micrófono captura desde t = 0.
        val play = StreamClock(SR); val rec = StreamClock(SR); val r = Random(3)
        val songZero = 10L * SR
        for (i in 0 until 1500) {
            val t = i * 0.02
            if (t > 0.5) play.add(((t - 0.44) * SR + r.nextGaussian() * 30).toLong(), (t * 1e9).toLong())
            if (t > 0.02) rec.add((t * SR + r.nextGaussian() * 30).toLong(), (t * 1e9).toLong())
        }
        val got = TakeSync.audioStartFrame(play.line()!!, rec.line()!!, songZero, 30L * SR)
        assertEquals((10 - 0.44) * SR, got.toDouble(), 20.0)
        val take = Take(id = "t", number = 1, createdAt = 0, audioStartFrame = got, videoStartMs = 0.0, latencyMs = 180.0)
        // Lo cantado al oír la canción en 15 s (llega 180 ms tarde) queda en el frame de 15 s.
        val vocalFrame = ((15 - 10 + 0.44 + 0.18) * SR).toLong()
        assertEquals(15.0 * SR, (take.audioOffsetFrames(SR) + vocalFrame).toDouble(), 20.0)
        assertEquals((10 - 0.44 - 0.2) * 1000, TakeSync.videoStartMs(play.line()!!, songZero, -200_000_000L, SR), 0.5)
        assertEquals(0.0, TakeSync.driftMs(play.line()!!, rec.line()!!, 30L * SR, SR), 0.5)
    }
}
