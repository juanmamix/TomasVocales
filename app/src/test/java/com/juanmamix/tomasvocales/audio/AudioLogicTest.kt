package com.juanmamix.tomasvocales.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.random.Random

class AudioLogicTest {

    @Test
    fun detectaAplausosConPrecision() {
        val sr = 48000
        val pcm = ShortArray(sr * 6)
        val rnd = Random(1)
        for (i in pcm.indices) pcm[i] = (rnd.nextInt(-200, 200)).toShort()
        val claps = listOf(24_000L, 60_123L, 95_500L, 140_001L, 200_777L)
        for (c in claps) for (k in 0 until 1500) {
            val v = (20000 * Math.exp(-k / 200.0) * (if (k % 2 == 0) 1 else -1)).toInt()
            pcm[(c + k).toInt()] = v.toShort()
        }
        val found = ClapDetector.detect(pcm, sr)
        assertEquals(claps.size, found.size)
        claps.zip(found).forEach { (e, f) -> assertTrue("esperado $e, detectado $f", abs(e - f) < sr / 1000) }
    }

    @Test
    fun remuestreoMantieneLaDuracion() {
        val r = LinearResampler(22050, 48000)
        var out = 0
        val l = FloatArray(1000) { 0.5f }
        repeat(22) { r.process(l, l, 1000) { _, _ -> out++ } }
        assertTrue("salieron $out", abs(out - 22000 * 48000 / 22050) < 5)
    }

    @Test
    fun mezclaUbicaLaVozEnSuDesfasaje() {
        val sr = 1000
        val voice = File.createTempFile("voz", ".pcm")
        val bb = ByteBuffer.allocate(200).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 100) bb.putShort(if (i == 10) 16000 else 0)
        voice.writeBytes(bb.array())
        // Voz con desfasaje 50: su sample 10 cae en el frame 60 de la guía.
        check(MixSource(sr, null, 0f, listOf(Voice(voice, 50, 1f)), 300, softClip = false), 60)
        // Desfasaje negativo: el sample 10 cae en el frame 5.
        check(MixSource(sr, null, 0f, listOf(Voice(voice, -5, 1f)), 300, softClip = false), 5)
        voice.delete()
    }

    private fun check(src: MixSource, expectedFrame: Int) {
        val all = ShortArray(600)
        var pos = 0
        val buf = ShortArray(2 * 37)
        while (true) {
            val n = src.read(buf, 37)
            if (n <= 0) break
            System.arraycopy(buf, 0, all, pos * 2, n * 2); pos += n
        }
        assertEquals(300, pos)
        val peakFrame = (0 until 300).maxByOrNull { all[it * 2].toInt() }
        assertEquals(expectedFrame, peakFrame)
    }
}
