package com.juanmamix.tomasvocales.audio

import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal const val SR = 48000

internal fun tmp(name: String) = File.createTempFile("tv-$name", ".pcm").apply { deleteOnExit() }

internal fun pcmFile(name: String, data: FloatArray): File = tmp(name).also { f -> PcmWriter(f).use { it.write(data, data.size) } }

internal fun readAll(f: File): FloatArray { val s = readMonoPcm(f); return FloatArray(s.size) { s[it] / 32768f } }

internal fun sine(freq: Double, frames: Int, amp: Double = 0.5, sr: Int = SR) = FloatArray(frames) { (amp * sin(2 * PI * freq * it / sr)).toFloat() }

internal fun rms(a: FloatArray, from: Int = 0, to: Int = a.size): Double { var s = 0.0; for (i in from until to) s += a[i] * a[i]; return sqrt(s / (to - from)) }

internal fun db(x: Double) = 20 * log10(maxOf(x, 1e-9))

internal fun shorts(a: FloatArray) = ShortArray(a.size) { toShort(a[it]) }

/** Frecuencia por cruces interpolados sobre un tramo (señal casi senoidal). */
internal fun freqOf(a: FloatArray, from: Int, to: Int, sr: Int = SR): Double {
    var first = -1.0; var last = 0.0; var n = 0
    for (i in from + 1 until to) if (a[i - 1] < 0 && a[i] >= 0) {
        val t = i - 1 + (-a[i - 1] / (a[i] - a[i - 1])).toDouble()
        if (first < 0) first = t else n++
        last = t
    }
    return n * sr / (last - first)
}

/** Voz sintética: armónicos con pesos dados, vibrato (semitonos/Hz) y ruido. [midiAt] da la nota en cada instante. */
internal fun voice(
    seconds: Double, midiAt: (Double) -> Double, harmonics: DoubleArray, vibSemis: Double = 0.0, vibHz: Double = 5.5,
    noise: Double = 0.0, amp: Double = 0.25, sr: Int = SR, seed: Long = 1,
): FloatArray {
    val r = Random(seed)
    var ph = 0.0
    val norm = sqrt(harmonics.sumOf { it * it } / 2)
    return FloatArray((seconds * sr).toInt()) { i ->
        val t = i.toDouble() / sr
        val f = 440 * 2.0.pow((midiAt(t) + vibSemis * sin(2 * PI * vibHz * t) - 69) / 12)
        ph += f / sr
        var s = 0.0
        for (k in harmonics.indices) if ((k + 1) * f < sr * 0.45) s += harmonics[k] * sin(2 * PI * (k + 1) * ph + k * k * 0.7)
        (amp * s / norm + noise * r.nextGaussian()).toFloat()
    }
}
