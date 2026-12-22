package com.juanmamix.tomasvocales.ai

import com.juanmamix.tomasvocales.data.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

class TranscriberTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rate = BasicPitch.RATE
    private val tr = Transcriber(asset("basic_pitch.onnx").readBytes())

    /** Nota de referencia; [pitch] puede ser fraccionario. */
    class Ref(val a: Double, val b: Double, val pitch: Double)

    /** Voz sintética: formantes, vibrato, portamento desde la nota anterior y aire. */
    private fun sing(notes: List<Ref>, vibrato: Double = .4, scoop: Double = 0.0, noise: Double = .001, seed: Int = 0): FloatArray {
        val rnd = Random(seed)
        val y = FloatArray(((notes.maxOf { it.b } + .5) * rate).toInt()) { (noise * (rnd.nextDouble() * 2 - 1)).toFloat() }
        for (n in notes) {
            var ph = rnd.nextDouble()
            val len = ((n.b - n.a) * rate).toInt()
            for (i in 0 until len) {
                val t = i / rate.toDouble()
                val m = n.pitch + vibrato * sin(2 * PI * 5.5 * t) * minOf(1.0, t / .3) - scoop * exp(-t / .04)
                val f = 440 * 2.0.pow((m - 69) / 12)
                ph += f / rate
                var s = 0.0
                for (k in 1..12) { if (k * f > rate * .45) break; s += sin(2 * PI * k * ph) / k * (exp(-((k * f - 700) / 300).pow(2)) + .6 * exp(-((k * f - 1200) / 400).pow(2)) + .15) }
                y[(n.a * rate).toInt() + i] += (s * .3 * minOf(1.0, t / .03, (n.b - n.a - t) / .05)).toFloat()
            }
        }
        return y
    }

    private fun melody(base: Int, gap: Double): List<Ref> {
        var t = .5
        return listOf(0, 2, 4, 5, 7, 9, 7, 4, 0, 0, -5, -3, -1, 0, 12, 11, 7).mapIndexed { i, p -> val d = listOf(.8, .45, .3)[i % 3]; Ref(t, t + d - gap, (base + p).toDouble()).also { t += d } }
    }

    /** F de notas: ataque a ±[tol] s y altura a menos de [cents] semitonos. */
    private fun f(ref: List<Ref>, est: List<Note>, tol: Double = .05, cents: Double = .5): Double {
        val used = BooleanArray(est.size); var hit = 0
        for (r in ref) { val j = est.indices.firstOrNull { !used[it] && abs(est[it].startMs / 1000.0 - r.a) <= tol && abs(est[it].pitch - r.pitch) <= cents }; if (j != null) { used[j] = true; hit++ } }
        return 2.0 * hit / maxOf(1, ref.size + est.size)
    }

    private fun check(name: String, min: Double, ref: List<Ref>, est: List<Note>) {
        val v = f(ref, est)
        println("IA notas %-28s F=%.2f (%d detectadas, %d reales)".format(name, v, est.size, ref.size))
        assertTrue("$name: $v\n" + est.joinToString { "${it.startMs}-${it.endMs}:${it.pitch}" }, v >= min)
        assertTrue(est.all { it.endMs - it.startMs >= 79 }); assertTrue(est.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
    }

    @Test fun melodiaSintetica() {
        for (base in listOf(40, 50, 60, 72)) {
            check("base $base", .9, melody(base, .04), tr.transcribe(sing(melody(base, .04)), true, job()))
            check("base $base ligada", .85, melody(base, 0.0), tr.transcribe(sing(melody(base, 0.0), scoop = .8), true, job()))
            check("base $base vibrato ancho", .85, melody(base, .04), tr.transcribe(sing(melody(base, .04), vibrato = .9), true, job()))
        }
        check("desafinada +35 cents", .85, melody(60, .04), tr.transcribe(sing(melody(60, .04).map { Ref(it.a, it.b, it.pitch + .35) }), true, job()))
        check("con ruido", .85, melody(60, .04), tr.transcribe(sing(melody(60, .04), noise = .03), true, job()))
    }

    @Test fun polifonia() {
        val ref = melody(60, .04).take(12).flatMap { n -> listOf(0, -5, -8).map { Ref(n.a, n.b, n.pitch + it) } }
        for (vib in listOf(0.0, .2, .4)) {
            val audio = sing(ref, vibrato = vib)
            val map = Ort.session(asset("basic_pitch.onnx").readBytes()).use { BasicPitch(it).run(audio, job()) }
            val g = { l: List<RawNote> -> l.map { Note((it.start * 1000).toInt(), (it.end * 1000).toInt(), it.pitch) } }
            println("IA polifonía vibrato %.1f: F=%.2f uniendo, %.2f como Spotify".format(vib, f(ref, g(PolyNotes.decode(map))), f(ref, g(PolyNotes.decode(map, false)))))
        }
        assertTrue(f(ref, tr.transcribe(sing(ref, vibrato = .4), false, job())) > .8)
    }

    @Test fun silencioRuidoYCorto() {
        assertEquals(0, tr.transcribe(FloatArray(rate * 3), true, job()).size); assertEquals(0, tr.transcribe(FloatArray(rate * 3), false, job()).size)
        assertEquals(0, tr.transcribe(FloatArray(100), true, job()).size)
        val hiss = Random(1).let { r -> FloatArray(rate * 3) { r.nextFloat() * .1f - .05f } }
        assertTrue(tr.transcribe(hiss, true, job()).size <= 1)
    }

    @Test fun desdeArchivoA48kEstereo() {
        val ref = melody(60, .04); val x = resample(sing(ref), rate, 48000)
        val f = tmp.newFile().also { writePcm(it, x, x) }
        check("archivo 48 kHz estéreo", .9, ref, tr.transcribe(f, 2, 48000, true, job()))
    }

    @Test fun cantoRealAnotadoAMano() {
        val dir = File(lab, "dl/mird"); val wav = File(dir, "vocadito_1.wav"); assumeTrue(wav.exists())
        fun ann(n: String) = File(dir, "vocadito_1_notes$n.csv").readLines().filter { it.isNotBlank() }.map { l -> val (a, h, d) = l.split(',').map { it.toDouble() }; Ref(a, a + d, 69 + 12 * ln(h / 440) / ln(2.0)) }
        val a1 = ann("A1"); val a2 = ann("A2")
        val w = Wav(wav); val x = resample(w.ch[0], w.rate, rate)
        val map = Ort.session(asset("basic_pitch.onnx").readBytes()).use { BasicPitch(it).run(x, job()) }
        fun show(name: String, e: List<Note>) = println("IA canto real %-22s A1: F50=%.2f F100=%.2f | A2: F50=%.2f F100=%.2f (%d notas; %d y %d anotadas)".format(name, f(a1, e, .05, .75), f(a1, e, .1, .75), f(a2, e, .05, .75), f(a2, e, .1, .75), e.size, a1.size, a2.size))
        show("otra persona (A2)", a2.map { Note((it.a * 1000).toInt(), (it.b * 1000).toInt(), Math.round(it.pitch).toInt()) })
        show("Basic Pitch", PolyNotes.decode(map, false).map { Note((it.start * 1000).toInt(), (it.end * 1000).toInt(), it.pitch) })
        val mine = tr.transcribe(x, true, job())
        show("esta app", mine)
        assertTrue(f(a1, mine, .1, .75) > .8)

        // De punta a punta: se mezcla con música, se separa y se transcribe la voz separada.
        val model = File(lab, "dl/orig/UVR_MDXNET_9482.onnx"); val music = File(lab, "audio/inst.wav"); assumeTrue(model.exists() && music.exists())
        val b = Wav(music).ch; val v = w.ch[0]
        val g = (v.maxOf { abs(it) } * .35f) / b[0].maxOf { abs(it) }
        val pcm = tmp.newFile().also { writePcm(it, *b.map { c -> FloatArray(v.size) { i -> .6f * (v[i] + g * c[i % c.size]) } }.toTypedArray()) }
        val r = MdxSeparator(MdxParams.MDX_9482) { model.readBytes() }.separate(pcm, w.rate, tmp.newFolder(), listOf(128), job())
        val stem = tr.transcribe(r.vocals, 2, w.rate, true, job())
        show("voz separada de música", stem)
        assertTrue(f(a1, stem, .1, .75) > .7)
    }
}
