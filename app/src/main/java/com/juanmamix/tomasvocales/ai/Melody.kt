package com.juanmamix.tomasvocales.ai

import com.juanmamix.tomasvocales.jobs.JobHandle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Melodía de una sola voz a 22 050 Hz. Tres pasos:
 * 1. candidatos de altura por cuadro con YIN;
 * 2. Viterbi sobre los candidatos, ayudado por Basic Pitch, para que no haya saltos de octava;
 * 3. Viterbi sobre semitonos, con costo por cambiar de nota: el vibrato y los portamentos no generan notas nuevas.
 */
internal class Melody(private val audio: FloatArray, private val map: PitchMap?, private val job: JobHandle) {
    /** Altura continua (MIDI) por cuadro de 256 muestras; NaN donde no hay voz. */
    val pitch: FloatArray
    private val frames = audio.size / HOP + 1
    private val db = FloatArray(frames)

    init {
        for (i in 0 until frames) {
            var s = 0f; var c = 0
            for (j in maxOf(0, i * HOP - 256) until minOf(audio.size, i * HOP + 256)) { s += audio[j] * audio[j]; c++ }
            db[i] = 10 * log10(s / maxOf(1, c) + 1e-10f)
        }
        pitch = trackPitch()
    }

    private fun activation(frame: Int, midi: Float): Float {
        val m = map ?: return 0f
        if (m.frames == 0) return 0f
        val p = midi.roundToInt() - PitchMap.LOWEST
        val t = m.frameAt(frame * HOP / RATE.toDouble()) * PitchMap.PITCHES
        var v = 0f
        for (q in maxOf(0, p - 1)..minOf(PitchMap.PITCHES - 1, p + 1)) v = maxOf(v, m.note[t + q])
        return v
    }

    private fun trackPitch(): FloatArray {
        val yin = Yin()
        val cand = Array(frames) { FloatArray(CANDS) { Float.NaN } }
        val cost = Array(frames) { FloatArray(CANDS + 1) { INF } } // el último estado es "sin voz"
        val loud = db.copyOf().also { it.sort() }[(frames * 95 / 100).coerceAtMost(frames - 1)]
        for (i in 0 until frames) {
            if (i % 256 == 0) job.checkActive()
            val silent = db[i] < loud - 40 || db[i] < -65
            if (!silent) {
                val n = yin.candidates(audio, i * HOP - YIN_CENTER, cand[i], cost[i])
                for (k in 0 until n) {
                    val m = cand[i][k]
                    cost[i][k] += OCTAVE_BIAS * (m - 60) / -12f - BP_WEIGHT * activation(i, m)
                }
            }
            cost[i][CANDS] = if (silent) 0f else UNVOICED
        }
        val back = Array(frames) { ByteArray(CANDS + 1) }
        var acc = cost[0].copyOf()
        for (i in 1 until frames) {
            val next = FloatArray(CANDS + 1) { INF }
            for (k in 0..CANDS) {
                if (cost[i][k] >= INF) continue
                for (j in 0..CANDS) {
                    if (acc[j] >= INF) continue
                    val step = when {
                        k == CANDS && j == CANDS -> 0f
                        k == CANDS || j == CANDS -> VOICING
                        else -> minOf(JUMP * abs(cand[i][k] - cand[i - 1][j]) / 12f, 1.2f)
                    }
                    val c = acc[j] + step
                    if (c < next[k]) { next[k] = c; back[i][k] = j.toByte() }
                }
                next[k] += cost[i][k]
            }
            val m = next.min()
            for (k in next.indices) if (next[k] < INF) next[k] -= m
            acc = next
        }
        val out = FloatArray(frames) { Float.NaN }
        var k = acc.indices.minBy { acc[it] }
        for (i in frames - 1 downTo 0) { if (k < CANDS) out[i] = cand[i][k]; k = back[i][k].toInt() }
        return out
    }

    /** Desvío de afinación general del cantante respecto de La 440, en semitonos (−0,5..0,5). */
    private fun tuning(): Float {
        var x = 0.0; var y = 0.0; var n = 0
        for (i in 1 until frames - 1) {
            if (pitch[i].isNaN() || !(abs(pitch[i + 1] - pitch[i - 1]) < .3f)) continue
            x += cos(2 * PI * pitch[i]); y += sin(2 * PI * pitch[i]); n++
        }
        // Si las alturas no se agrupan alrededor de una afinación, mejor no corregir nada.
        return if (n < 40 || sqrt(x * x + y * y) / n < .25) 0f else (atan2(y, x) / (2 * PI)).toFloat()
    }

    fun notes(): List<RawNote> {
        val voiced = pitch.filter { !it.isNaN() }
        if (voiced.isEmpty()) return emptyList()
        val tune = tuning()
        val lo = (voiced.min() - tune).roundToInt(); val hi = (voiced.max() - tune).roundToInt()
        val s = hi - lo + 1 // estados 0 until s: semitonos; s: silencio
        val back = Array(frames) { ShortArray(s + 1) }
        var acc = FloatArray(s + 1) { if (it == s) 0f else ENTER }
        for (i in 0 until frames) {
            val f = pitch[i] - tune
            val quiet = f.isNaN()
            var best = 0
            for (k in 0 until s) if (acc[k] < acc[best]) best = k
            val next = FloatArray(s + 1)
            for (k in 0 until s) {
                var c = acc[k]; var from = k
                if (acc[best] + CHANGE < c) { c = acc[best] + CHANGE; from = best }
                if (acc[s] + ENTER < c) { c = acc[s] + ENTER; from = s }
                val d = f - (lo + k)
                next[k] = c + if (quiet) HOLD else minOf(d * d / (2 * SIGMA * SIGMA), 8f)
                back[i][k] = from.toShort()
            }
            val toRest = acc[best] + LEAVE
            next[s] = minOf(acc[s], toRest) + if (quiet) 0f else REST_VOICED
            back[i][s] = if (acc[s] <= toRest) s.toShort() else best.toShort()
            val m = next.min()
            for (k in next.indices) next[k] -= m
            acc = next
        }
        val state = IntArray(frames)
        var k = acc.indices.minBy { acc[it] }
        for (i in frames - 1 downTo 0) { state[i] = k; k = back[i][k].toInt() }

        val out = ArrayList<RawNote>()
        var a = 0
        while (a < frames) {
            var b = a + 1
            while (b < frames && state[b] == state[a]) b++
            if (state[a] != s) for ((x, y) in splitAttacks(a, b)) {
                if ((y - x) * HOP >= MIN_SECONDS * RATE) out += RawNote(x * HOP / RATE.toDouble(), y * HOP / RATE.toDouble(), lo + state[a], loudness(x, y))
            }
            a = b
        }
        return out
    }

    /** Separa sílabas repetidas en la misma altura: hay ataque si la energía cae y vuelve a subir. */
    private fun splitAttacks(a: Int, b: Int): List<Pair<Int, Int>> {
        val cuts = ArrayList<Int>()
        var last = a
        for (i in a + GUARD until b - GUARD) {
            if (i - last < GUARD) continue
            if ((i - 3..i + 3).any { db[it] < db[i] }) continue // solo mínimos locales
            val before = (maxOf(last, i - 12) until i).maxOf { db[it] }
            val after = (i + 1..minOf(b - 1, i + 12)).maxOf { db[it] }
            if (minOf(before, after) - db[i] >= DIP_DB) { cuts += i; last = i }
        }
        return (listOf(a) + cuts).zip(cuts + b)
    }

    private fun loudness(a: Int, b: Int): Float {
        val top = db.max()
        val v = (a until b).map { db[it] }.average().toFloat()
        return (1 + (v - top) / 40).coerceIn(.2f, 1f)
    }

    /** Diferencia normalizada de YIN con FFT. */
    private class Yin {
        private val fft = ComplexFft(2048)
        private val re = FloatArray(2048); private val im = FloatArray(2048)
        private val d = FloatArray(TAU_MAX + 2)

        /** Deja en [cand]/[cost] los mejores mínimos (altura MIDI, aperiodicidad 0..1). Devuelve cuántos. */
        fun candidates(x: FloatArray, start: Int, cand: FloatArray, cost: FloatArray): Int {
            val span = W + TAU_MAX + 1
            fun s(i: Int) = if (start + i in x.indices) x[start + i] else 0f
            // a = primeros W, b = todo el tramo; correlación cruzada con una sola FFT de ida.
            re.fill(0f); im.fill(0f)
            var ea = 0f
            for (i in 0 until span) { val v = s(i); im[i] = v; if (i < W) { re[i] = v; ea += v * v } }
            fft.forward(re, im)
            val n = 2048
            for (k in 0..n / 2) {
                val j = (n - k) % n
                val ar = .5f * (re[k] + re[j]); val ai = .5f * (im[k] - im[j])
                val br = .5f * (im[k] + im[j]); val bi = .5f * (re[j] - re[k])
                val cr = br * ar + bi * ai; val ci = bi * ar - br * ai
                re[k] = cr; im[k] = ci; re[j] = cr; im[j] = -ci
            }
            fft.inverseUnscaled(re, im)
            var eb = ea; var sum = 0.0
            d[0] = 1f
            for (t in 1..TAU_MAX + 1) {
                val out = s(t - 1); val inn = s(t + W - 1)
                eb += inn * inn - out * out
                val v = maxOf(0f, ea + eb - 2 * re[t] / n)
                sum += v
                d[t] = if (sum > 1e-12) (v * t / sum).toFloat() else 1f
            }
            var count = 0
            for (t in TAU_MIN..TAU_MAX) {
                if (d[t] > .7f || d[t] > d[t - 1] || d[t] >= d[t + 1]) continue
                var slot = count
                if (count == CANDS) { slot = (0 until CANDS).maxBy { cost[it] }; if (cost[slot] <= d[t]) continue } else count++
                val q = d[t - 1] - 2 * d[t] + d[t + 1]
                val tau = t + if (q > 0) .5f * (d[t - 1] - d[t + 1]) / q else 0f
                cand[slot] = 69 + 12 * ln(RATE / tau / 440f) / LN2
                cost[slot] = d[t]
            }
            return count
        }
    }

    private companion object {
        const val RATE = BasicPitch.RATE
        const val HOP = 256
        const val W = 1024
        const val TAU_MIN = 18 // 1225 Hz
        const val TAU_MAX = 360 // 61 Hz
        const val YIN_CENTER = 600
        const val CANDS = 6
        const val INF = 1e9f
        val LN2 = ln(2f)
        // Costos del seguimiento de altura.
        const val OCTAVE_BIAS = .04f
        const val BP_WEIGHT = .3f
        const val UNVOICED = .35f
        const val VOICING = .2f
        const val JUMP = .8f
        // Costos de la segmentación en notas.
        const val SIGMA = .5f
        const val CHANGE = 7f
        const val ENTER = 3f
        const val LEAVE = 1f
        const val HOLD = 1f
        const val REST_VOICED = 1.5f
        const val MIN_SECONDS = .08
        const val GUARD = 7
        const val DIP_DB = 6f
    }
}
