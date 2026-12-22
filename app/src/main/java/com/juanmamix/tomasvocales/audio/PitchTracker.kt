package com.juanmamix.tomasvocales.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Detector monofónico de afinación para canto (60–1100 Hz). Se alimenta con bloques del micrófono;
 * devuelve null si no hay voz clara.
 *
 * YIN sobre la señal bajada a ~16 kHz, cada 10 ms. Contra los saltos de octava: compara el candidato
 * con la nota que venía sonando y exige que un salto de octava/duodécima se sostenga 40 ms. La
 * precisión sale de medir el período sobre varios ciclos (k·T / k).
 */
class PitchTracker(val sampleRate: Int) {
    private val dec = max(1, round(sampleRate / 16000.0).toInt())
    private val fs = sampleRate.toDouble() / dec
    private val tauMin = (fs / 1250).toInt().coerceAtLeast(4)
    private val tauMax = (fs / 55).toInt()
    private val integ = (fs * 0.024).toInt()
    private val size = integ + tauMax + 2
    private val hop = (fs * 0.010).toInt()

    // Pasa bajos antes de decimar.
    private val fir: FloatArray
    private val firHist: FloatArray
    private var firPos = 0
    private var decCount = 0
    private val hp = Biquad.highPass(sampleRate, 45.0)

    private val ring = FloatArray(size)
    private var rp = 0
    private var total = 0L
    private var sinceHop = 0
    private val x = FloatArray(size)
    private val d = FloatArray(tauMax + 2)
    private val cmn = FloatArray(tauMax + 2)

    private var track = 0f          // nota vigente (0 = silencio)
    private var pendNote = 0f
    private var pendCount = 0
    private var gap = 0
    private val hist = FloatArray(3)
    private var histN = 0
    private var last: PitchReading? = null

    init {
        val taps = if (dec == 1) 1 else dec * 12 + 1
        val c = 0.40 / dec
        fir = FloatArray(taps) {
            val n = it - (taps - 1) / 2.0
            val s = if (n == 0.0) 2 * c else sin(2 * PI * c * n) / (PI * n)
            (s * (0.54 - 0.46 * cos(2 * PI * it / max(1, taps - 1)))).toFloat()
        }
        val sum = fir.sum()
        for (i in fir.indices) fir[i] /= sum
        firHist = FloatArray(taps)
    }

    /** Antigüedad (frames a [sampleRate]) del centro de lo que describe la última lectura. */
    internal val delayFrames: Int = ((integ + tauMax) / 2 + hop) * dec + (fir.size - 1) / 2

    fun feed(samples: ShortArray, count: Int): PitchReading? {
        for (i in 0 until count) {
            firHist[firPos] = hp.process(samples[i] / 32768f)
            if (++firPos == firHist.size) firPos = 0
            if (++decCount < dec) continue
            decCount = 0
            var s = 0f
            var j = firPos
            for (k in fir.indices) { s += fir[k] * firHist[j]; if (++j == firHist.size) j = 0 }
            ring[rp] = s
            if (++rp == size) rp = 0
            total++
            if (++sinceHop >= hop && total >= size) { sinceHop = 0; analyze() }
        }
        return last
    }

    fun reset() {
        ring.fill(0f); firHist.fill(0f); total = 0; sinceHop = 0
        track = 0f; pendCount = 0; histN = 0; gap = 0; last = null
    }

    private fun analyze() {
        val k = size - rp
        System.arraycopy(ring, rp, x, 0, k)
        System.arraycopy(ring, 0, x, k, rp)
        var e = 0f
        for (v in x) e += v * v
        val rms = sqrt(e / size)
        if (rms < 0.0012f) return silence()

        var sum = 0f
        d[0] = 0f; cmn[0] = 1f
        for (tau in 1..tauMax + 1) {
            var acc = 0f
            for (j in 0 until integ) { val v = x[j] - x[j + tau]; acc += v * v }
            d[tau] = acc
            sum += acc
            cmn[tau] = if (sum > 0f) acc * tau / sum else 1f
        }
        // Mínimos locales; se elige el primero casi tan bueno como el mejor (el más agudo creíble).
        var best = 1f
        for (tau in tauMin..tauMax) if (isDip(tau) && cmn[tau] < best) best = cmn[tau]
        if (best > 0.34f) return silence()
        val thr = min(0.36f, max(0.11f, best + 0.07f))
        var chosen = 0
        for (tau in tauMin..tauMax) if (isDip(tau) && cmn[tau] <= thr) { chosen = tau; break }
        if (chosen == 0) return silence()

        if (track > 0f) {
            // ¿Sigue ahí la nota que venía? Un armónico o subarmónico no la desplaza por poquito.
            val prevTau = fs / hz(track)
            var near = 0
            for (tau in max(tauMin, (prevTau * 0.92).toInt())..min(tauMax, (prevTau * 1.09).toInt() + 1)) {
                if (isDip(tau) && (near == 0 || cmn[tau] < cmn[near])) near = tau
            }
            if (near != 0 && near != chosen) {
                val keep = if (near < chosen) cmn[near] <= cmn[chosen] + 0.15f else cmn[near] <= cmn[chosen] - 0.03f
                if (keep) chosen = near
            }
        }
        val note = midi(fs / refine(chosen))
        val conf = (1f - cmn[chosen]).coerceIn(0f, 1f)
        accept(note, conf, rms)
    }

    private fun isDip(t: Int) = cmn[t] <= cmn[t - 1] && cmn[t] < cmn[t + 1]

    /** Período con precisión de centésimas: interpola y lo mide sobre varios ciclos. */
    private fun refine(tau0: Int): Double {
        var t = parabola(d, tau0)
        var k = 2
        while (k * t < tauMax - 2) {
            val c = round(k * t).toInt()
            var m = c
            for (q in max(2, c - 2)..min(tauMax, c + 2)) if (d[q] < d[m]) m = q
            if (d[m] > d[m - 1] || d[m] > d[m + 1]) break
            // Si a k ciclos ya no se parece (vibrato rápido, cambio de nota) no aporta.
            if (cmn[m] > cmn[tau0] + 0.12f) break
            t = parabola(d, m) / k
            k *= 2
        }
        return t
    }

    private fun parabola(a: FloatArray, i: Int): Double {
        if (i < 1 || i >= a.size - 1) return i.toDouble()
        val l = a[i - 1].toDouble(); val c = a[i].toDouble(); val r = a[i + 1].toDouble()
        val den = l - 2 * c + r
        return if (abs(den) < 1e-12) i.toDouble() else i + (0.5 * (l - r) / den).coerceIn(-0.6, 0.6)
    }

    private fun accept(note: Float, conf: Float, rms: Float) {
        gap = 0
        if (track > 0f && abs(note - track) < 2.5f) { pendCount = 0; push(note, conf, rms); return }
        // Nota nueva: se confirma con 2 lecturas; si es justo un armónico de la anterior, con 4.
        if (pendCount > 0 && abs(note - pendNote) < 1.2f) pendCount++ else pendCount = 1
        pendNote = note
        val jump = abs(note - track)
        val harmonic = track > 0f && HARMONICS.any { abs(jump - it) < 0.8f }
        if (pendCount >= (if (harmonic) 4 else 2)) {
            histN = 0; pendCount = 0
            push(note, conf, rms)
        } else if (track <= 0f) last = null
    }

    private fun push(note: Float, conf: Float, rms: Float) {
        hist[histN % 3] = note; histN++
        val v = if (histN < 3) note else max(min(hist[0], hist[1]), min(max(hist[0], hist[1]), hist[2]))
        track = v
        last = PitchReading(v, conf, rms)
    }

    private fun silence() {
        // Aguanta huecos de 20 ms (consonantes) sin olvidar la nota para el control de octava.
        gap++
        if (gap >= 2) last = null
        if (gap >= 8) { track = 0f; histN = 0; pendCount = 0 }
    }

    companion object {
        private val HARMONICS = floatArrayOf(12f, 19.02f, 24f)
        internal fun hz(midi: Float): Double = 440.0 * Math.pow(2.0, (midi - 69) / 12.0)
        internal fun midi(hz: Double): Float = (69 + 12 * ln(hz / 440.0) / ln(2.0)).toFloat()
    }
}
