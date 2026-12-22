package com.juanmamix.tomasvocales.audio

import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Cambia la altura sin cambiar la duración: estira con phase vocoder (fase trabada por picos, según
 * Laroche-Dolson, y reinicio de fase en los ataques) y después remuestrea con sinc.
 *
 * El avance de fase sale de comparar dos espectros separados exactamente un salto de síntesis: no hay
 * que desenrollar fases ni usar trigonometría. A los dos canales se les aplica la misma rotación por
 * pico, así la imagen estéreo no se mueve.
 */
internal object PitchShifter {
    private const val N = 4096
    private const val HOP = N / 4

    fun run(src: File, channels: Int, semitones: Int, dst: File, progress: (Float) -> Unit) {
        val ratio = 2.0.pow(semitones / 12.0)
        PcmReader(src, channels).use { reader ->
            val total = reader.frames
            PcmWriter(dst).use { w ->
                if (semitones == 0) {
                    val b = FloatArray(8192 * channels); var p = 0L
                    while (p < total) { val n = minOf(8192L, total - p).toInt(); reader.read(p, n, b); w.write(b, n * channels); p += n }
                    return
                }
                val rs = SincResampler(ratio, channels, zeros = 16)
                var written = 0L
                val emit: (FloatArray, Int) -> Unit = { b, n ->
                    val m = minOf(n.toLong(), total - written).toInt()
                    if (m > 0) { w.write(b, m * channels); written += m }
                }
                Stretcher(reader, channels, ratio).run(progress) { b, n -> rs.process(b, n, emit) }
                rs.flush(total) { b, n -> emit(b, n) }
            }
        }
        progress(1f)
    }

    /** Estira [ratio] veces. El frame de salida n corresponde a la entrada n/ratio. */
    private class Stretcher(private val reader: PcmReader, private val ch: Int, private val ratio: Double) {
        private val win = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / N)).toFloat() }
        private val fft = Fft(N)
        private val bins = N / 2 + 1
        private val raw = FloatArray(N * ch)
        private val re = FloatArray(N); private val im = FloatArray(N)
        // Espectros por canal (0 = izquierdo o mono, 1 = derecho).
        private val xr = Array(2) { FloatArray(bins) }; private val xi = Array(2) { FloatArray(bins) }
        private val pr = Array(2) { FloatArray(bins) }; private val pi = Array(2) { FloatArray(bins) }
        private val yr = Array(2) { FloatArray(bins) }; private val yi = Array(2) { FloatArray(bins) }
        private val mag = FloatArray(bins); private val prevMag = FloatArray(bins)
        private val peaks = IntArray(bins)
        private val ola = FloatArray((N + HOP) * ch)

        private fun spectrum(center: Long, ar: Array<FloatArray>, ai: Array<FloatArray>) {
            reader.read(center - N / 2, N, raw)
            if (ch == 1) for (i in 0 until N) { re[i] = raw[i] * win[i]; im[i] = 0f }
            else for (i in 0 until N) { re[i] = raw[2 * i] * win[i]; im[i] = raw[2 * i + 1] * win[i] }
            fft.forward(re, im)
            if (ch == 1) { System.arraycopy(re, 0, ar[0], 0, bins); System.arraycopy(im, 0, ai[0], 0, bins); return }
            // Dos señales reales en una FFT compleja.
            for (k in 0 until bins) {
                val m = (N - k) and (N - 1)
                ar[0][k] = 0.5f * (re[k] + re[m]); ai[0][k] = 0.5f * (im[k] - im[m])
                ar[1][k] = 0.5f * (im[k] + im[m]); ai[1][k] = -0.5f * (re[k] - re[m])
            }
        }

        fun run(progress: (Float) -> Unit, emit: (FloatArray, Int) -> Unit) {
            val outTotal = (reader.frames * ratio).toLong() + N
            val norm = 1f / 1.5f // suma de ventanas Hann² con 75 % de solape
            val out = FloatArray(HOP * ch)
            // El cuadro k se centra en la salida k*HOP; la primera media ventana se descarta.
            val frames = (outTotal + N / 2) / HOP + 1
            var toSkip = N / 2
            var cooldown = 0
            for (k in 0 until frames) {
                val at = Math.round(k * HOP / ratio)
                spectrum(at, xr, xi)
                var flux = 0f; var energy = 0f
                for (b in 0 until bins) {
                    var m = xr[0][b] * xr[0][b] + xi[0][b] * xi[0][b]
                    if (ch == 2) m += xr[1][b] * xr[1][b] + xi[1][b] * xi[1][b]
                    mag[b] = m
                    val a = sqrt(m)
                    if (b > 8) { val d = a - prevMag[b]; if (d > 0) flux += d; energy += a }
                    prevMag[b] = a
                }
                // Ataque: más de la mitad de la energía es nueva. Reiniciar la fase lo deja nítido.
                val attack = k == 0L || (flux > 0.55f * energy && energy > 1f && cooldown <= 0)
                cooldown = if (attack) 4 else cooldown - 1
                if (attack) for (c in 0 until ch) {
                    System.arraycopy(xr[c], 0, yr[c], 0, bins); System.arraycopy(xi[c], 0, yi[c], 0, bins)
                } else {
                    spectrum(at - HOP, pr, pi)
                    lock()
                }
                synth(norm)
                // Los primeros HOP frames ya están completos.
                System.arraycopy(ola, 0, out, 0, HOP * ch)
                System.arraycopy(ola, HOP * ch, ola, 0, N * ch)
                java.util.Arrays.fill(ola, N * ch, (N + HOP) * ch, 0f)
                if (toSkip >= HOP) toSkip -= HOP else emit(out, HOP)
                if (k % 32 == 0L) progress((k.toFloat() / frames).coerceIn(0f, 1f))
            }
        }

        /** Cada pico avanza su fase; los bins de su zona giran con él (así no se "embarra"). */
        private fun lock() {
            var np = 0
            for (b in 2 until bins - 2) {
                val m = mag[b]
                if (m > mag[b - 1] && m >= mag[b + 1] && m > mag[b - 2] && m >= mag[b + 2]) peaks[np++] = b
            }
            if (np == 0) { peaks[np++] = 1 }
            var from = 0
            for (i in 0 until np) {
                val p = peaks[i]
                val to = if (i == np - 1) bins else {
                    // Frontera: el valle entre los dos picos.
                    var v = p; for (b in p..peaks[i + 1]) if (mag[b] < mag[v]) v = b
                    v
                }
                val c = if (ch == 2 && xr[1][p] * xr[1][p] + xi[1][p] * xi[1][p] > xr[0][p] * xr[0][p] + xi[0][p] * xi[0][p]) 1 else 0
                // rotación = salida anterior · conj(entrada un salto antes), normalizada
                var zr = yr[c][p] * pr[c][p] + yi[c][p] * pi[c][p]
                var zi = yi[c][p] * pr[c][p] - yr[c][p] * pi[c][p]
                val a = sqrt(zr * zr + zi * zi)
                if (a > 1e-12f) { zr /= a; zi /= a } else { zr = 1f; zi = 0f }
                for (q in 0 until ch) {
                    val sr = xr[q]; val si = xi[q]; val dr = yr[q]; val di = yi[q]
                    for (b in from until to) { val r = sr[b]; val j = si[b]; dr[b] = r * zr - j * zi; di[b] = r * zi + j * zr }
                }
                from = to
            }
        }

        private fun synth(norm: Float) {
            // L + iR en una sola inversa.
            val r = yr[1]; val j = yi[1]
            for (b in 0 until bins) {
                val lr = yr[0][b]; val li = yi[0][b]
                val rr = if (ch == 2) r[b] else 0f; val ri = if (ch == 2) j[b] else 0f
                re[b] = lr - ri; im[b] = li + rr
                if (b in 1 until N / 2) { re[N - b] = lr + ri; im[N - b] = -li + rr }
            }
            fft.inverse(re, im)
            if (ch == 1) for (i in 0 until N) ola[i] += re[i] * win[i] * norm
            else for (i in 0 until N) { ola[2 * i] += re[i] * win[i] * norm; ola[2 * i + 1] += im[i] * win[i] * norm }
        }
    }
}
