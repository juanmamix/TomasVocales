package com.juanmamix.tomasvocales.audio

import android.media.AudioTrack
import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import java.io.File
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object Synth {
    /** Rinde una parte a PCM mono 16 bit. Bloqueante. */
    fun renderPart(part: Part, transpose: Int, sampleRate: Int, lengthFrames: Long, timbre: Timbre, out: File) {
        PcmWriter(out).use { w ->
            val gens = lanes(part.notes).map { voice(it, transpose, sampleRate, timbre) }
            val n = 2048
            val buf = FloatArray(n)
            var pos = 0L
            while (pos < lengthFrames) {
                val m = min(n.toLong(), lengthFrames - pos).toInt()
                buf.fill(0f)
                var sound = false
                for (g in gens) sound = g.add(buf, pos, m) || sound
                if (sound) w.write(buf, m) else w.skip(m.toLong())
                pos += m
            }
        }
    }

    /** Metrónomo: agudo en el primer tiempo del compás. */
    fun renderClicks(beats: List<Beat>, sampleRate: Int, lengthFrames: Long, out: File) {
        PcmWriter(out).use { w ->
            val hi = click(sampleRate, 1760.0, 0.75f)
            val lo = click(sampleRate, 1175.0, 0.5f)
            for (b in beats.sortedBy { it.ms }) {
                val at = b.ms.toLong() * sampleRate / 1000
                if (at < w.samples) continue
                val c = if (b.downbeat) hi else lo
                if (at + c.size > lengthFrames) break
                w.skip(at - w.samples)
                w.write(c, c.size)
            }
            w.skip(lengthFrames - w.samples)
        }
    }

    private fun click(sr: Int, freq: Double, gain: Float) = FloatArray(sr * 45 / 1000) {
        val t = it.toDouble() / sr
        val att = min(1.0, t / 0.0008)
        (gain * att * exp(-t * 95) * (sin(2 * PI * freq * t) + 0.35 * sin(2 * PI * freq * 2.76 * t) * exp(-t * 160))).toFloat() * 0.8f
    }

    private val pool by lazy { Executors.newSingleThreadExecutor { Thread(it, "nota-suelta").apply { isDaemon = true } } }
    private var playing: AudioTrack? = null

    /** Toca una nota suelta ya mismo. No bloquea; una nota nueva corta a la anterior. */
    fun playNote(midi: Int, ms: Int = 700, timbre: Timbre = Timbre.CHOIR) {
        pool.execute {
            runCatching {
                val sr = 48000
                val len = sr * (ms + 350) / 1000
                val mono = FloatArray(len)
                voice(listOf(Note(0, ms, midi)), 0, sr, timbre).add(mono, 0, len)
                val pcm = ShortArray(len * 2) { toShort(mono[it / 2]) }
                val t = AudioOut.open(sr, len, AudioTrack.MODE_STATIC)
                t.write(pcm, 0, pcm.size)
                playing?.let { p -> runCatching { p.pause(); p.release() } }
                playing = t
                t.play()
                AudioOut.mainHandler.postDelayed({ pool.execute { if (playing === t) playing = null; runCatching { t.release() } } }, ms + 800L)
            }
        }
    }

    // ---- Caché ----

    /** Nombre que depende solo del contenido: si cambian las notas, la transposición o el timbre, es otro archivo. */
    internal fun cacheName(part: Part, transpose: Int, sampleRate: Int, lengthFrames: Long, timbre: Timbre): String {
        val md = MessageDigest.getInstance("SHA-1")
        val s = StringBuilder("$VERSION|$timbre|$transpose|$sampleRate|$lengthFrames")
        for (n in part.notes) s.append('|').append(n.startMs).append(',').append(n.endMs).append(',').append(n.pitch).append(',').append(n.velocity).append(',').append(n.lyric ?: "")
        return "synth_" + md.digest(s.toString().toByteArray()).take(10).joinToString("") { "%02x".format(it) } + ".pcm"
    }

    private const val VERSION = 3

    // ---- Generadores ----

    internal interface Generator {
        /** Suma [n] samples desde [pos] en [out]. Se llama siempre en orden. false si no sonó nada. */
        fun add(out: FloatArray, pos: Long, n: Int): Boolean
    }

    internal fun voice(notes: List<Note>, transpose: Int, sr: Int, timbre: Timbre): Generator =
        if (timbre == Timbre.PIANO) PianoGen(notes, transpose, sr) else ChoirGen(notes, transpose, sr)

    /** Separa acordes en líneas de a una nota (una línea sola si la parte ya es monofónica). */
    internal fun lanes(notes: List<Note>): List<List<Note>> {
        val out = mutableListOf<MutableList<Note>>()
        for (n in notes.filter { it.endMs > it.startMs }.sortedWith(compareBy({ it.startMs }, { -it.pitch }))) {
            // Un solape corto es legato mal cortado, no un acorde.
            val lane = out.firstOrNull { val p = it.last(); n.startMs > p.startMs && n.startMs >= p.endMs - min(60, (p.endMs - p.startMs) / 2) }
            if (lane != null) lane += n else out += mutableListOf(n)
        }
        return out
    }

    /**
     * Coro sintético: siete cantantes con desafinación, vibrato y fase propios, cada uno una tabla de
     * onda con los formantes de la vocal de la sílaba (sin letra, entre "ah" y "oh"). Notas ligadas con
     * portamento corto. El cantante del centro va derecho a la altura exacta: es de quien se afina.
     */
    private class ChoirGen(src: List<Note>, transpose: Int, private val sr: Int) : Generator {
        private class Ev(val start: Long, val end: Long, val midi: Int, val gain: Float, val vowel: Char, val legato: Boolean, val dip: Float, val hz: Float)

        private val evs: List<Ev>
        private val tables = HashMap<Int, Array<FloatArray>>()
        private val ctl = 32
        private var idx = -1
        private var cur: Array<FloatArray>? = null
        private var old: Array<FloatArray>? = null
        private var xf = 1f
        private var bend = 0f        // semitonos que faltan para llegar a la nota (portamento)
        private var env1 = 0f
        private var env = 0f
        private var gain = 0f
        private var onset = 0L
        private val phase = FloatArray(SINGERS)
        private val vib = FloatArray(SINGERS)
        private val drift = FloatArray(SINGERS)
        private val rnd = Random(7)
        private val breath1 = Biquad.bandPass(sr, 2600.0, 0.9)
        private val breath2 = Biquad.bandPass(sr, 900.0, 1.2)
        private val amp = FloatArray(ctl + 1)

        init {
            var vowel = '*'
            evs = src.mapIndexed { i, n ->
                val p = src.getOrNull(i - 1)
                val q = src.getOrNull(i + 1)
                if (n.lyric != null) vowel = vowelOf(n.lyric) ?: vowel
                val legato = p != null && n.startMs - p.endMs < 90
                val end = if (q != null && q.startMs - n.endMs < 90) q.startMs else n.endMs
                // Cuánto se "cierra" la voz al articular: nada en un melisma, un poco con sílaba nueva, más si repite nota.
                val dip = when { p == null || !legato -> 0f; p.pitch == n.pitch -> 0.3f; n.lyric != null -> 0.62f; else -> 0.88f }
                val m = n.pitch + transpose
                Ev(n.startMs * sr / 1000L, end * sr / 1000L, m, 0.62f + 0.38f * (n.velocity.coerceIn(1, 127) / 100f), vowel, legato, dip, PitchTracker.hz(m.toFloat()).toFloat())
            }
        }

        private fun tableFor(e: Ev) = tables.getOrPut(e.midi * 256 + e.vowel.code) { build(e.midi, e.vowel, sr) }

        override fun add(out: FloatArray, pos: Long, n: Int): Boolean {
            val next0 = evs.getOrNull(idx + 1)
            if (env < 1e-4f && env1 < 1e-4f && (next0 == null || next0.start >= pos + n) && (idx < 0 || pos >= evs[idx].end)) return false
            var i = 0
            while (i < n) {
                val m = min(ctl, n - i)
                val t = pos + i
                val nx = evs.getOrNull(idx + 1)
                if (nx != null && t + m > nx.start) begin(nx)
                val e = evs.getOrNull(idx)
                if (e != null) block(e, evs.getOrNull(idx + 1), out, i, m, t)
                i += m
            }
            return true
        }

        private fun begin(e: Ev) {
            val prev = evs.getOrNull(idx)
            idx++
            val t = tableFor(e)
            if (prev != null && e.legato && env > 0.05f) {
                old = cur; xf = 0f
                bend += (prev.midi - e.midi)
            } else {
                old = null; xf = 1f; bend = 0f
                onset = e.start
                for (s in 0 until SINGERS) phase[s] = rnd.nextFloat()
            }
            cur = t
            if (!e.legato) onset = e.start
            gain = if (gain == 0f || !e.legato) e.gain else gain
        }

        private fun block(e: Ev, next: Ev?, out: FloatArray, at: Int, m: Int, t: Long) {
            val dt = m.toFloat() / sr
            // Envolvente: objetivo suavizado dos veces (ataque y corte en forma de S).
            val closing = next != null && next.legato && t > next.start - sr * 45 / 1000 && t > e.start + (next.start - e.start) / 2
            val target = when {
                t >= e.end && next?.legato != true -> 0f
                closing -> next!!.dip
                else -> 1f
            }
            val k = 1f - exp(-dt / (if (target < env1) (if (closing) 0.016f else 0.05f) else 0.02f))
            env1 += (target - env1) * k
            val e0 = env
            env += (env1 - env) * (1f - exp(-dt / 0.014f))
            gain += (e.gain - gain) * (1f - exp(-dt / 0.04f))
            bend *= exp(-dt / 0.022f)
            val xf0 = xf
            if (old != null) { xf = min(1f, xf + dt / 0.06f) }
            val since = (t - onset).toFloat() / sr
            val vibAmt = ((since - 0.22f) / 0.45f).coerceIn(0f, 1f)
            val tab = cur ?: return
            val prevTab = old
            val a0 = e0 * gain * LEVEL
            val a1 = env * gain * LEVEL
            for (i in 0 until m) amp[i] = a0 + (a1 - a0) * i / m
            for (s in 0 until SINGERS) {
                vib[s] += RATE[s] * dt
                if (vib[s] > 1f) vib[s] -= 1f
                drift[s] += (rnd.nextFloat() - 0.5f) * 0.5f - drift[s] * 0.004f
                val cents = DETUNE[s] + (if (s == 0) 0f else drift[s].coerceIn(-4f, 4f)) + DEPTH[s] * vibAmt * sin(2 * PI.toFloat() * vib[s])
                val f = e.hz * 2f.pow((bend + cents / 100f) / 12f)
                val inc = f / sr
                var ph = phase[s]
                val tb = tab[s % VARIANTS]
                val g = GAIN[s]
                if (prevTab != null && xf0 < 1f) {
                    val tp = prevTab[s % VARIANTS]
                    val dx = (xf - xf0) / m
                    for (i in 0 until m) {
                        val p = ph * TABLE; val ip = p.toInt(); val fr = p - ip
                        val x = xf0 + dx * i
                        val va = tb[ip] + (tb[ip + 1] - tb[ip]) * fr
                        val vb = tp[ip] + (tp[ip + 1] - tp[ip]) * fr
                        out[at + i] += (vb + (va - vb) * x) * g * amp[i]
                        ph += inc; if (ph >= 1f) ph -= 1f
                    }
                } else {
                    for (i in 0 until m) {
                        val p = ph * TABLE; val ip = p.toInt(); val fr = p - ip
                        out[at + i] += (tb[ip] + (tb[ip + 1] - tb[ip]) * fr) * g * amp[i]
                        ph += inc; if (ph >= 1f) ph -= 1f
                    }
                }
                phase[s] = ph
            }
            if (xf >= 1f) old = null
            // Un hilo de aire, con un toque más en el ataque.
            val air = 0.05f + 0.10f * exp(-max(0f, since) / 0.06f)
            for (i in 0 until m) {
                val w = rnd.nextFloat() * 2f - 1f
                out[at + i] += (breath1.process(w) + 0.6f * breath2.process(w)) * air * amp[i]
            }
        }

        companion object {
            private const val SINGERS = 7
            private const val VARIANTS = 3
            private const val TABLE = 2048
            private const val LEVEL = 0.115f
            private val DETUNE = floatArrayOf(0f, -4f, 4f, -7f, 7f, -10f, 10f)
            private val GAIN = floatArrayOf(1.05f, 0.21f, 0.21f, 0.19f, 0.19f, 0.16f, 0.16f)
            private val RATE = floatArrayOf(5.1f, 4.7f, 5.5f, 5.3f, 4.9f, 5.7f, 4.5f)
            private val DEPTH = floatArrayOf(7f, 13f, 12f, 16f, 17f, 19f, 18f)

            // F1..F4 en Hz para voz grave y aguda.
            private val VOWELS = mapOf(
                'a' to (floatArrayOf(700f, 1200f, 2600f, 3300f) to floatArrayOf(860f, 1380f, 2900f, 3800f)),
                'e' to (floatArrayOf(480f, 1720f, 2480f, 3300f) to floatArrayOf(560f, 1980f, 2820f, 3800f)),
                'i' to (floatArrayOf(320f, 2050f, 2700f, 3400f) to floatArrayOf(390f, 2350f, 3150f, 3900f)),
                'o' to (floatArrayOf(460f, 860f, 2550f, 3250f) to floatArrayOf(540f, 980f, 2820f, 3800f)),
                'u' to (floatArrayOf(340f, 760f, 2350f, 3200f) to floatArrayOf(410f, 860f, 2750f, 3750f)),
                '*' to (floatArrayOf(590f, 1040f, 2570f, 3280f) to floatArrayOf(710f, 1190f, 2860f, 3800f)),
            )
            private val BW = floatArrayOf(95f, 120f, 190f, 260f)
            private val FFT by lazy { Fft(TABLE) }

            private fun build(midi: Int, vowel: Char, sr: Int): Array<FloatArray> {
                val f0 = PitchTracker.hz(midi.toFloat()).toFloat()
                val (lo, hi) = VOWELS.getValue(vowel)
                val h = ((midi - 50) / 22f).coerceIn(0f, 1f)
                val fm = FloatArray(4) { lo[it] + (hi[it] - lo[it]) * h }
                // En el agudo se abre la vocal para que la fundamental siga resonando (como hace una soprano).
                fm[0] = max(fm[0], f0 * 1.02f); fm[1] = max(fm[1], fm[0] * 1.25f)
                val count = min(TABLE / 2 - 1, (min(sr * 0.45f, 11000f) / f0).toInt().coerceAtLeast(1))
                val mags = FloatArray(count + 1)
                var loud = 0.0
                for (k in 1..count) {
                    val f = k * f0
                    var a = (1f / k).pow(0.82f)                                  // glotis -12 dB/oct, labios +6
                    for (j in 0 until 4) {
                        val fj = fm[j]; val b = BW[j] * (1f + 0.5f * h)
                        val den = (fj * fj - f * f)
                        a *= fj * fj / sqrt(den * den + f * f * b * b)
                    }
                    a *= 1f / (1f + (f / 5200f).pow(4))             // sin filo
                    mags[k] = a
                    // Sonoridad aproximada: los graves pesan menos, así bajo y soprano suenan parejos.
                    val w = f * f / (f * f + 220f * 220f)
                    loud += (a * w).toDouble().pow(2) / 2
                }
                val norm = (1.0 / sqrt(loud)).toFloat()
                val rnd = Random(midi * 31L + vowel.code)
                return Array(VARIANTS) {
                    val re = FloatArray(TABLE); val im = FloatArray(TABLE)
                    for (k in 1..count) {
                        // Fase con dispersión moderada: ni pulso puro (áspero) ni ruido.
                        val ph = (0.18 * k * k / (1 + 0.05 * k)) + rnd.nextGaussian() * 0.7
                        val a = mags[k] * norm * TABLE / 2
                        re[k] = (a * kotlin.math.cos(ph)).toFloat(); im[k] = (a * sin(ph)).toFloat()
                        re[TABLE - k] = re[k]; im[TABLE - k] = -im[k]
                    }
                    synchronized(FFT) { FFT.inverse(re, im) }
                    FloatArray(TABLE + 1) { i -> re[i and (TABLE - 1)] }
                }
            }

            /** Vocal que suena en una sílaba castellana: la abierta si hay, si no la última cerrada. */
            fun vowelOf(syllable: String): Char? {
                val s = java.text.Normalizer.normalize(syllable.lowercase(), java.text.Normalizer.Form.NFD).filter { it in 'a'..'z' }
                    .replace("qu", "q").replace("gue", "ge").replace("gui", "gi")
                return s.firstOrNull { it in "aeo" } ?: s.lastOrNull { it in "iu" } ?: if (s.endsWith("y")) 'i' else null
            }
        }
    }

    internal fun vowelOf(s: String) = ChoirGen.vowelOf(s)

    /** Piano aditivo: parciales levemente inarmónicos, los agudos se apagan antes, con apagador al soltar. */
    private class PianoGen(src: List<Note>, transpose: Int, private val sr: Int) : Generator {
        private class Ringing(val start: Long, val end: Long, val n: Int) {
            val re = FloatArray(n); val im = FloatArray(n)
            val cr = FloatArray(n); val ci = FloatArray(n)
            var damped = false
            var age = 0L
        }

        private val evs = src.map { n -> Triple(n.startMs * sr / 1000L, n.endMs * sr / 1000L, (n.pitch + transpose) to n.velocity) }
        private var next = 0
        private val live = ArrayList<Ringing>()
        private val rnd = Random(3)

        private fun strike(start: Long, end: Long, midi: Int, vel: Int): Ringing {
            val f0 = PitchTracker.hz(midi.toFloat())
            val b = 0.00025 * 2.0.pow((midi - 48) / 14.0).coerceAtLeast(0.5)
            val v = 0.55 + 0.45 * vel.coerceIn(1, 127) / 100.0
            val count = (1..22).takeWhile { it * f0 * sqrt(1 + b * it * it) < sr * 0.45 }.size.coerceAtLeast(1)
            val r = Ringing(start, end, count * 2)
            var e = 0.0
            val amps = DoubleArray(count) { i ->
                val k = i + 1
                val a = k.toDouble().pow(-1.15) * (0.25 + abs(sin(PI * k / 7.3))) * exp(-k * f0 / (3500.0 + 3000 * (v - 0.55)))
                e += a * a; a
            }
            val g = 0.34 * v / sqrt(e)
            for (i in 0 until count) {
                val k = i + 1
                val f = k * f0 * sqrt(1 + b * k * k)
                val t60 = 11.0 * 2.0.pow(-(midi - 40) / 15.0) / (1 + 0.32 * i) + 0.25
                val ph = rnd.nextDouble() * 2 * PI
                // Dos cuerdas por parcial: una cae rápido y otra queda cantando.
                for (s in 0..1) {
                    val j = 2 * i + s
                    val w = 2 * PI * f * 2.0.pow((if (s == 0) -0.35 else 0.35) / 1200.0) / sr
                    val dec = 10.0.pow(-3.0 / ((if (s == 0) t60 * 0.35 else t60) * sr))
                    val a = amps[i] * g * (if (s == 0) 0.65 else 0.35)
                    r.re[j] = (a * kotlin.math.cos(ph)).toFloat(); r.im[j] = (a * sin(ph)).toFloat()
                    r.cr[j] = (dec * kotlin.math.cos(w)).toFloat(); r.ci[j] = (dec * sin(w)).toFloat()
                }
            }
            return r
        }

        override fun add(out: FloatArray, pos: Long, n: Int): Boolean {
            while (next < evs.size && evs[next].first < pos + n) {
                val (s, e, mv) = evs[next++]
                live += strike(s, e, mv.first, mv.second)
            }
            if (live.isEmpty()) return false
            val it = live.iterator()
            while (it.hasNext()) {
                val r = it.next()
                val from = max(0L, r.start - pos).toInt()
                val relAt = if (r.damped) from else (r.end - pos).coerceIn(from.toLong(), n.toLong()).toInt()
                run(r, out, from, relAt)
                if (relAt < n) {
                    if (!r.damped) {
                        val k = 10f.pow(-3f / (0.22f * sr))
                        for (j in 0 until r.n) { r.cr[j] *= k; r.ci[j] *= k }
                        r.damped = true
                    }
                    run(r, out, relAt, n)
                }
                var e = 0f
                for (j in 0 until r.n) e += r.re[j] * r.re[j] + r.im[j] * r.im[j]
                if (e < 1e-9f) it.remove()
            }
            return true
        }

        private fun run(r: Ringing, out: FloatArray, a: Int, b: Int) {
            if (b <= a) return
            val att = sr * 2 / 1000
            for (j in 0 until r.n) {
                var x = r.re[j]; var y = r.im[j]
                val c = r.cr[j]; val s = r.ci[j]
                var age = r.age
                for (i in a until b) {
                    val nx = x * c - y * s
                    y = x * s + y * c
                    x = nx
                    if (age < att) out[i] += y * age / att else out[i] += y
                    age++
                }
                r.re[j] = x; r.im[j] = y
            }
            r.age += b - a
        }
    }
}
