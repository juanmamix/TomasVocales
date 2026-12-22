package com.juanmamix.tomasvocales.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

// Piezas de señal puras (sin clases de Android): se prueban en la JVM.

/** FFT compleja radix-2 en el lugar. */
internal class Fft(val n: Int) {
    private val cosT = FloatArray(n / 2) { cos(2 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { sin(2 * PI * it / n).toFloat() }
    private val rev = IntArray(n)

    init {
        require(n >= 2 && n and (n - 1) == 0)
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) rev[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun forward(re: FloatArray, im: FloatArray) = run(re, im, -1f)

    fun inverse(re: FloatArray, im: FloatArray) {
        run(re, im, 1f)
        val k = 1f / n
        for (i in 0 until n) { re[i] *= k; im[i] *= k }
    }

    private fun run(re: FloatArray, im: FloatArray, sign: Float) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                val a = re[i]; re[i] = re[j]; re[j] = a
                val b = im[i]; im[i] = im[j]; im[j] = b
            }
        }
        var len = 2
        while (len <= n) {
            val half = len / 2
            val step = n / len
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val wr = cosT[k]; val wi = sign * sinT[k]
                    val xr = re[j + half]; val xi = im[j + half]
                    val tr = xr * wr - xi * wi
                    val ti = xr * wi + xi * wr
                    re[j + half] = re[j] - tr; im[j + half] = im[j] - ti
                    re[j] += tr; im[j] += ti
                    k += step
                }
                i += len
            }
            len *= 2
        }
    }
}

internal class Biquad(private val b0: Float, private val b1: Float, private val b2: Float, private val a1: Float, private val a2: Float) {
    private var z1 = 0f
    private var z2 = 0f
    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }

    companion object {
        fun highPass(sr: Int, freq: Double, q: Double = 0.7071): Biquad {
            val k = tan(PI * freq / sr); val n = 1 / (1 + k / q + k * k)
            return Biquad(n.toFloat(), (-2 * n).toFloat(), n.toFloat(), (2 * (k * k - 1) * n).toFloat(), ((1 - k / q + k * k) * n).toFloat())
        }
        fun bandPass(sr: Int, freq: Double, q: Double): Biquad {
            val k = tan(PI * freq / sr); val n = 1 / (1 + k / q + k * k)
            return Biquad((k / q * n).toFloat(), 0f, (-k / q * n).toFloat(), (2 * (k * k - 1) * n).toFloat(), ((1 - k / q + k * k) * n).toFloat())
        }
        /** Realce de agudos del filtro K (sonoridad BS.1770), recalculado para cualquier frecuencia. */
        fun kShelf(sr: Int): Biquad {
            val g = 3.999843853973347; val q = 0.7071752369554196; val k = tan(PI * 1681.974450955533 / sr)
            val vh = Math.pow(10.0, g / 20); val vb = Math.pow(vh, 0.4996667741545416)
            val a0 = 1 + k / q + k * k
            return Biquad(((vh + vb * k / q + k * k) / a0).toFloat(), (2 * (k * k - vh) / a0).toFloat(), ((vh - vb * k / q + k * k) / a0).toFloat(),
                (2 * (k * k - 1) / a0).toFloat(), ((1 - k / q + k * k) / a0).toFloat())
        }
    }
}

/**
 * Limitador con anticipación: la ganancia baja ANTES del pico, sin distorsionar, y la salida nunca
 * supera [ceiling]. Agrega [latency] frames de demora.
 */
internal class Limiter(sampleRate: Int, private val ceiling: Float = MINUS_1_DB, lookMs: Float = 5f, releaseMs: Float = 90f) {
    private val len = max(8, (sampleRate * lookMs / 1000).toInt())
    val latency = len - 1
    private val delay = FloatArray(len * 2)
    private val box = FloatArray(len) { 1f }
    private var boxSum = len.toDouble()
    private val dqVal = FloatArray(len + 1)
    private val dqIdx = LongArray(len + 1)
    private var head = 0
    private var size = 0
    private var t = 0L
    private var rel = 1f
    private val relK = 1f - exp(-1f / (sampleRate * releaseMs / 1000))
    /** Menor ganancia aplicada (para saber cuánto trabajó). */
    var minGain = 1f; private set

    fun process(buf: FloatArray, frames: Int) {
        val cap = len + 1
        for (i in 0 until frames) {
            val l = buf[2 * i]; val r = buf[2 * i + 1]
            val pk = max(abs(l), abs(r))
            val need = if (pk > ceiling) ceiling / pk else 1f
            // Mínimo deslizante de los últimos [len] valores.
            while (size > 0 && dqVal[(head + size - 1) % cap] >= need) size--
            val tail = (head + size) % cap
            dqVal[tail] = need; dqIdx[tail] = t; size++
            if (dqIdx[head] <= t - len) { head = (head + 1) % cap; size-- }
            val held = dqVal[head]
            rel = if (held < rel) held else rel + (held - rel) * relK
            val p = (t % len).toInt()
            boxSum += rel - box[p]
            box[p] = rel
            val g = min(1f, (boxSum / len).toFloat())
            if (g < minGain) minGain = g
            delay[2 * p] = l; delay[2 * p + 1] = r
            val o = ((t + 1) % len).toInt()
            buf[2 * i] = (delay[2 * o] * g).coerceIn(-ceiling, ceiling)
            buf[2 * i + 1] = (delay[2 * o + 1] * g).coerceIn(-ceiling, ceiling)
            t++
        }
    }

    companion object { const val MINUS_1_DB = 0.8912509f }
}

/**
 * Remuestreo por sinc con ventana de Kaiser, por bloques y a cualquier razón. [ratio] = frames de
 * entrada por frame de salida. El frame de salida n corresponde exactamente al instante n*[ratio].
 */
internal class SincResampler(private val ratio: Double, private val channels: Int, zeros: Int = 24) {
    private val cutoff = min(1.0, 1.0 / ratio) * 0.955
    private val half = ceil(zeros / cutoff).toInt()
    private val taps = half * 2
    private val table = Array(PHASES + 1) { p ->
        val frac = p.toDouble() / PHASES
        val h = DoubleArray(taps) { i ->
            val x = i - half + 1 - frac
            val s = if (abs(x) < 1e-9) 1.0 else sin(PI * x * cutoff) / (PI * x * cutoff)
            s * kaiser(x / half)
        }
        val sum = h.sum()
        FloatArray(taps) { (h[it] / sum).toFloat() }
    }
    private val passthrough = abs(ratio - 1.0) < 1e-12
    private var hist = FloatArray((taps + 4096) * channels)
    /** Frames válidos en [hist]; el frame 0 de [hist] es el de entrada [base]. */
    private var filled = half
    private var base = -half.toLong()
    private var outN = 0L
    private val acc = FloatArray(channels)

    /** Procesa [n] frames y entrega la salida en bloques a [emit] (arreglo intercalado, frames). */
    fun process(src: FloatArray, n: Int, emit: (FloatArray, Int) -> Unit) {
        if (passthrough) { if (n > 0) emit(src, n); return }
        if (hist.size < (filled + n) * channels) hist = hist.copyOf((filled + n + 4096) * channels)
        System.arraycopy(src, 0, hist, filled * channels, n * channels)
        filled += n
        drain(Long.MAX_VALUE, emit)
    }

    /** Vacía la cola y completa hasta [totalOut] frames de salida. */
    fun flush(totalOut: Long, emit: (FloatArray, Int) -> Unit) {
        if (passthrough) return
        val zeros = FloatArray(1024 * channels)
        while (outN < totalOut) {
            if (hist.size < (filled + 1024) * channels) hist = hist.copyOf((filled + 1024 + 4096) * channels)
            System.arraycopy(zeros, 0, hist, filled * channels, zeros.size)
            filled += 1024
            drain(totalOut, emit)
        }
    }

    private val out = FloatArray(2048 * channels)

    private fun drain(limit: Long, emit: (FloatArray, Int) -> Unit) {
        var k = 0
        while (outN < limit) {
            val pos = outN * ratio
            val ip = floor(pos)
            val start = (ip.toLong() - half + 1 - base).toInt()
            if (start + taps > filled) break
            val fp = (pos - ip) * PHASES
            val pi = fp.toInt()
            val pf = (fp - pi).toFloat()
            val h0 = table[pi]; val h1 = table[pi + 1]
            if (channels == 2) {
                var l = 0f; var r = 0f
                var j = start * 2
                for (i in 0 until taps) {
                    val c = h0[i] + (h1[i] - h0[i]) * pf
                    l += hist[j] * c; r += hist[j + 1] * c
                    j += 2
                }
                out[k * 2] = l; out[k * 2 + 1] = r
            } else {
                acc.fill(0f)
                for (i in 0 until taps) {
                    val c = h0[i] + (h1[i] - h0[i]) * pf
                    for (ch in 0 until channels) acc[ch] += hist[(start + i) * channels + ch] * c
                }
                for (ch in 0 until channels) out[k * channels + ch] = acc[ch]
            }
            outN++; k++
            if (k == 2048) { emit(out, k); k = 0 }
        }
        if (k > 0) emit(out, k)
        // Descartar lo que ya no hace falta.
        val keepFrom = (floor(outN * ratio).toLong() - half + 1 - base).coerceIn(0, filled.toLong()).toInt()
        if (keepFrom > 0) {
            System.arraycopy(hist, keepFrom * channels, hist, 0, (filled - keepFrom) * channels)
            filled -= keepFrom
            base += keepFrom
        }
    }

    companion object {
        private const val PHASES = 256
        private const val BETA = 8.6
        private fun i0(x: Double): Double {
            var s = 1.0; var t = 1.0
            for (k in 1..30) { t *= (x / (2 * k)) * (x / (2 * k)); s += t }
            return s
        }
        private val i0b = i0(BETA)
        private fun kaiser(x: Double) = if (abs(x) >= 1) 0.0 else i0(BETA * sqrt(1 - x * x)) / i0b
    }
}

/** Ley de paneo de potencia constante. pan -1..1 → (izquierda, derecha). */
internal fun panLeft(pan: Float) = cos((pan.coerceIn(-1f, 1f) + 1f) * (PI / 4)).toFloat()
internal fun panRight(pan: Float) = sin((pan.coerceIn(-1f, 1f) + 1f) * (PI / 4)).toFloat()
