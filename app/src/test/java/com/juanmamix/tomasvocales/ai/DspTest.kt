package com.juanmamix.tomasvocales.ai

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class DspTest {
    private val rnd = Random(1)
    private fun noise(n: Int) = FloatArray(n) { rnd.nextFloat() * 2 - 1 }

    @Test fun fftIgualALaDefinicion() {
        for (n in listOf(6, 48, 2048, 6144)) {
            val re = noise(n); val im = noise(n)
            val a = re.copyOf(); val b = im.copyOf()
            val fft = ComplexFft(n)
            fft.forward(a, b)
            for (k in listOf(0, 1, 2, n / 3, n / 2, n - 1)) {
                var x = 0.0; var y = 0.0
                for (i in 0 until n) { val w = -2 * PI * (i.toLong() * k % n) / n; x += re[i] * cos(w) - im[i] * sin(w); y += re[i] * sin(w) + im[i] * cos(w) }
                assertTrue("n=$n k=$k: ${a[k]} $x", kotlin.math.abs(a[k] - x) < 2e-3 && kotlin.math.abs(b[k] - y) < 2e-3)
            }
            fft.inverseUnscaled(a, b)
            assertTrue(sdr(arrayOf(re, im), arrayOf(FloatArray(n) { a[it] / n }, FloatArray(n) { b[it] / n })) > 110)
        }
    }

    @Test fun stftIdaYVuelta() {
        val st = MdxStft(6144, 1024, 2048, 64)
        // Tonos por debajo de los 14,7 kHz que conserva el modelo.
        fun tone(f: Double) = FloatArray(st.chunk) { (.4 * sin(2 * PI * f * it / 44100) + .2 * sin(2 * PI * 3.1 * f * it / 44100)).toFloat() }
        val x = arrayOf(tone(220.0), tone(1234.5))
        val y = arrayOf(FloatArray(st.chunk), FloatArray(st.chunk)); val t = FloatArray(st.tensorSize)
        st.forward(x[0], x[1], t)
        st.inverse(t, y[0], y[1])
        val mid = { a: FloatArray -> a.copyOfRange(3072, st.chunk - 3072) }
        val s = sdr(Array(2) { mid(x[it]) }, Array(2) { mid(y[it]) })
        assertTrue("$s dB", s > 90)
    }

    @Test fun velocidadStft() {
        val st = MdxStft(6144, 1024, 2048, 256)
        val l = noise(st.chunk); val r = noise(st.chunk); val t = FloatArray(st.tensorSize)
        var best = Double.MAX_VALUE
        repeat(8) { val a = System.nanoTime(); st.forward(l, r, t); st.inverse(t, l, r); best = minOf(best, (System.nanoTime() - a) / 1e9) }
        println("IA STFT+ISTFT estéreo: %.2f ms por segundo de audio".format(1000 * best / (st.chunk / 44100.0)))
        assertTrue(best < 3) // holgado: solo avisa si algo se rompió feo
    }

    @Test fun remuestreoSinRetardoNiPerdida() {
        for ((a, b) in listOf(48000 to 44100, 44100 to 48000, 44100 to 22050, 48000 to 22050)) {
            val top = minOf(a, b) * .4
            for (f in listOf(55.0, 997.0, top)) {
                val y = resample(FloatArray(a / 2) { (.5 * sin(2 * PI * f * it / a)).toFloat() }, a, b)
                val ref = FloatArray(y.size) { (.5 * sin(2 * PI * f * it / b)).toFloat() }
                val cut = { v: FloatArray -> arrayOf(v.copyOfRange(500, v.size - 500)) }
                val s = sdr(cut(ref), cut(y))
                assertTrue("$a→$b $f Hz: $s dB", s > 75)
            }
        }
        // Lo que no entra en la frecuencia nueva se elimina, no se pliega.
        val y = resample(FloatArray(24000) { sin(2 * PI * 23500 * it / 48000).toFloat() }, 48000, 44100)
        assertTrue(y.copyOfRange(500, y.size - 500).maxOf { kotlin.math.abs(it) } < 1e-3)
    }
}
