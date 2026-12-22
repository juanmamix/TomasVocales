package com.juanmamix.tomasvocales.ai

import kotlin.math.PI
import kotlin.math.cos

/**
 * STFT/ISTFT como la que usó UVR para entrenar los MDX-Net: ventana de Hann periódica, centrada, relleno por
 * reflejo y sin normalizar. Los dos canales viajan en una sola FFT compleja (izquierdo + i·derecho).
 *
 * Tensor: [canal·2 + (0 real, 1 imaginaria)][frecuencia 0..dimF)[cuadro 0..frames).
 */
internal class MdxStft(val nFft: Int, val hop: Int, val dimF: Int, val frames: Int) {
    /** Muestras por canal de cada bloque. */
    val chunk = hop * (frames - 1)
    val tensorSize = 4 * dimF * frames

    private val half = nFft / 2
    private val padded = chunk + nFft
    private val fft = ComplexFft(nFft)
    private val window = FloatArray(nFft) { (0.5 - 0.5 * cos(2 * PI * it / nFft)).toFloat() }
    private val re = FloatArray(nFft)
    private val im = FloatArray(nFft)
    private val padL = FloatArray(padded)
    private val padR = FloatArray(padded)
    /** 1 / (nFft · suma de ventanas²): deshace el solape y la escala de la FFT inversa. */
    private val norm = FloatArray(padded).also { w ->
        for (t in 0 until frames) for (i in 0 until nFft) w[t * hop + i] += window[i] * window[i]
        for (i in w.indices) w[i] = 1f / (maxOf(w[i], 1e-8f) * nFft)
    }

    init { require(dimF < half && chunk > half) }

    fun forward(left: FloatArray, right: FloatArray, tensor: FloatArray) {
        pad(left, padL); pad(right, padR)
        val plane = dimF * frames
        for (t in 0 until frames) {
            val at = t * hop
            for (i in 0 until nFft) { val w = window[i]; re[i] = padL[at + i] * w; im[i] = padR[at + i] * w }
            fft.forward(re, im)
            for (k in 0 until dimF) {
                val j = if (k == 0) 0 else nFft - k
                val o = k * frames + t
                tensor[o] = .5f * (re[k] + re[j])
                tensor[o + plane] = .5f * (im[k] - im[j])
                tensor[o + 2 * plane] = .5f * (im[k] + im[j])
                tensor[o + 3 * plane] = .5f * (re[j] - re[k])
            }
        }
    }

    fun inverse(tensor: FloatArray, left: FloatArray, right: FloatArray) {
        padL.fill(0f); padR.fill(0f)
        val plane = dimF * frames
        for (t in 0 until frames) {
            re.fill(0f); im.fill(0f)
            re[0] = tensor[t]; im[0] = tensor[t + 2 * plane]
            for (k in 1 until dimF) {
                val o = k * frames + t
                val a = tensor[o]; val b = tensor[o + plane]; val c = tensor[o + 2 * plane]; val d = tensor[o + 3 * plane]
                re[k] = a - d; im[k] = b + c
                re[nFft - k] = a + d; im[nFft - k] = c - b
            }
            fft.inverseUnscaled(re, im)
            val at = t * hop
            for (i in 0 until nFft) { val w = window[i]; padL[at + i] += re[i] * w; padR[at + i] += im[i] * w }
        }
        for (i in 0 until chunk) { val n = norm[half + i]; left[i] = padL[half + i] * n; right[i] = padR[half + i] * n }
    }

    private fun pad(x: FloatArray, out: FloatArray) {
        System.arraycopy(x, 0, out, half, chunk)
        for (i in 1..half) { out[half - i] = x[i]; out[half + chunk - 1 + i] = x[chunk - 1 - i] }
    }
}
