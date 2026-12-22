package com.juanmamix.tomasvocales.ai

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class SeparatorTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Modelo que devuelve lo que recibe, con las mismas formas que el verdadero: prueba todo menos la red. */
    private val identity = resource("ai/identidad.onnx")
    private val real = File(lab, "dl/orig/UVR_MDXNET_9482.onnx")

    private fun sum(r: MdxSeparator.Stems): List<Int> {
        val v = shorts(r.vocals); val i = shorts(r.instrumental)
        return v.indices.map { v[it] + i[it] }
    }
    private fun shorts(f: File) = f.readBytes().let { b -> IntArray(b.size / 2) { (b[2 * it].toInt() and 0xff) or (b[2 * it + 1].toInt() shl 8) } }

    @Test fun largoSumaYAlineacionExactos() {
        for (rate in listOf(44100, 48000)) for (n in listOf(1, 1000, 123_904 - 1024, rate * 7 + 13)) {
            val x = arrayOf(FloatArray(n) { (.45 * sin(2 * PI * 330 * it / rate)).toFloat() }, FloatArray(n) { (.45 * sin(2 * PI * 5000 * it / rate)).toFloat() })
            val pcm = tmp.newFile().also { writePcm(it, *x) }
            val r = MdxSeparator(MdxParams.MDX_9482) { identity }.separate(pcm, rate, tmp.newFolder(), listOf(128), job())
            assertEquals(n.toLong(), r.frames)
            assertEquals(pcm.length(), r.vocals.length()); assertEquals(pcm.length(), r.instrumental.length())
            assertEquals(shorts(pcm).toList(), sum(r))
            if (n > rate) { // con la identidad, la "voz" es la mezcla por la compensación: ni retardo ni marcas en las uniones
                val v = readPcm(r.vocals).map { c -> FloatArray(n) { c[it] / 1.035f }.copyOfRange(4000, n - 4000) }.toTypedArray()
                val s = sdr(x.map { it.copyOfRange(4000, n - 4000) }.toTypedArray(), v)
                assertTrue("$rate Hz: $s dB", s > 60)
            }
        }
    }

    @Test fun mezclaSaturadaConservaLaSuma() {
        val n = 100_000
        val pcm = tmp.newFile().also { f -> writePcm(f, FloatArray(n) { if (it / 50 % 2 == 0) 1f else -1f }, FloatArray(n) { if (it / 70 % 2 == 0) 1f else -1f }) }
        assertEquals(shorts(pcm).toList(), sum(MdxSeparator(MdxParams.MDX_9482) { identity }.separate(pcm, 44100, tmp.newFolder(), listOf(128), job())))
    }

    @Test fun silencioYVacio() {
        for (n in listOf(0, 200_000)) {
            val pcm = tmp.newFile().also { writePcm(it, FloatArray(n), FloatArray(n)) }
            val r = MdxSeparator(MdxParams.MDX_9482) { identity }.separate(pcm, 48000, tmp.newFolder(), listOf(128), job())
            assertEquals(pcm.length(), r.vocals.length())
            assertTrue(shorts(r.vocals).all { it == 0 })
        }
    }

    @Test fun cancelarNoDejaArchivos() {
        val pcm = tmp.newFile().also { f -> writePcm(f, FloatArray(900_000) { .3f * sin(it * .05f) }, FloatArray(900_000)) }
        val out = tmp.newFolder()
        var on = true
        val e = runCatching { MdxSeparator(MdxParams.MDX_9482) { identity }.separate(pcm, 44100, out, listOf(128), job({ on }) { f, _ -> if (f > .3f) on = false }) }.exceptionOrNull()
        assertTrue("$e", e is CancellationException)
        assertEquals(0, out.list()!!.size)
    }

    @Test fun siElParcheNoAplicaUsaElModeloOriginal() {
        val patched = identity.copyOf().also { MdxModel.freeTimeAxis(it) }
        val pcm = tmp.newFile().also { f -> writePcm(f, FloatArray(50_000) { .3f * sin(it * .05f) }, FloatArray(50_000)) }
        assertEquals(50_000L, MdxSeparator(MdxParams.MDX_9482) { patched.copyOf() }.separate(pcm, 44100, tmp.newFolder(), listOf(128), job()).frames)
        val e = runCatching { MdxSeparator(MdxParams.MDX_9482) { ByteArray(5000) }.separate(pcm, 44100, tmp.newFolder(), listOf(128), job()) }.exceptionOrNull()
        assertTrue("$e", e!!.message!!.startsWith("No se pudo separar"))
    }

    @Test fun parcheDelEjeDeTiempo() {
        val m = identity.copyOf()
        assertTrue(MdxModel.freeTimeAxis(m))
        assertEquals(identity.size, m.size)
        assertFalse(MdxModel.freeTimeAxis(m)) // ya no queda nada para cambiar
        assertFalse(MdxModel.freeTimeAxis(ByteArray(2000)))
    }

    @Test fun separacionRealIgualQueLaReferencia() {
        val wav = File(lab, "audio/mix.wav")
        assumeTrue(real.exists() && wav.exists())
        val m = Wav(wav); val truth = Wav(File(lab, "audio/t_voc.wav")).ch; val py = Wav(File(lab, "out/d256UVR_MDXNET_9482_vocals.wav")).ch
        assertEquals(ModelStore.SEPARATION_SHA, sha256(real.readBytes()))
        for (rate in listOf(44100, 48000)) for (t in listOf(128, 256)) {
            val x = m.ch.map { resample(it, m.rate, rate) }.toTypedArray()
            val pcm = tmp.newFile().also { writePcm(it, *x) }
            val a = System.nanoTime()
            val r = MdxSeparator(MdxParams.MDX_9482) { real.readBytes() }.separate(pcm, rate, tmp.newFolder(), listOf(t), job())
            val secs = (System.nanoTime() - a) / 1e9
            assertEquals(pcm.length(), r.vocals.length()); assertEquals(shorts(pcm).toList(), sum(r))
            val v = readPcm(r.vocals).map { resample(it, rate, m.rate) }.toTypedArray()
            val q = sdr(truth, v)
            // El primer bloque cae en el mismo lugar en las dos versiones; los siguientes no (acá hay fundido entre bloques).
            val first = { c: Array<FloatArray> -> c.map { it.copyOfRange(0, 5 * m.rate) }.toTypedArray() }
            val p = sdr(first(py), first(v))
            println("IA separación %d Hz T=%d: voz %.2f dB contra la verdad, %.1f dB contra Python, %.1f s para %.1f s, %s".format(rate, t, q, p, secs, x[0].size / rate.toDouble(), File("/proc/self/status").readLines().first { "VmHWM" in it }))
            assertTrue(q > 15.8)
            if (t == 256) assertTrue(p > 45)
        }
    }

    /** Seis minutos con el modelo verdadero; solo si se pide (TOMAS_IA_LARGO=1), porque tarda varios minutos. */
    @Test fun memoriaAcotadaEnCancionLarga() {
        assumeTrue(System.getenv("TOMAS_IA_LARGO") == "1" && real.exists())
        val w = Wav(File(lab, "audio/mix.wav")); val n = 48000 * 360
        val pcm = tmp.newFile().also { writePcm(it, *w.ch.map { c -> FloatArray(n) { i -> c[i % c.size] } }.toTypedArray()) }
        val used = ArrayList<Long>(); var next = .1f
        val r = MdxSeparator(MdxParams.MDX_9482) { real.readBytes() }.separate(pcm, 48000, tmp.newFolder(), listOf(128), job { f, label ->
            if (f >= next) {
                next += .2f
                System.gc()
                val heap = Runtime.getRuntime().run { totalMemory() - freeMemory() }
                used += heap
                println("IA larga %.0f %%: %s; heap %d MB; %s".format(f * 100, label, heap shr 20, File("/proc/self/status").readLines().first { "RssAnon" in it }))
            }
        })
        assertEquals(n.toLong(), r.frames)
        assertTrue("$used", used.last() - used.first() < 5_000_000)
    }
}
