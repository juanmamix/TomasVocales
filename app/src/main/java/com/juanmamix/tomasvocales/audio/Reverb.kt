package com.juanmamix.tomasvocales.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reverb estéreo: difusores pasa-todo + red de 8 retardos con matriz de Hadamard (sin pérdidas), con
 * amortiguación de agudos y dos líneas moduladas para que no suene metálica. La matriz es unitaria y
 * cada ganancia es < 1, así que es estable para cualquier [size].
 */
internal class Reverb(private val sampleRate: Int, wet: Float, size: Float) {
    @Volatile var wet = wet
    @Volatile var size = size

    private val delays = MS.map { nextPrime((it * sampleRate / 1000).toInt()) }.toIntArray()
    private val lines = Array(8) { FloatArray(delays[it] + 32) }
    private val wp = IntArray(8)
    private val damp = FloatArray(8)
    private val gains = FloatArray(8)
    private var dampK = 0.3f
    private var norm = 0f
    private var curSize = -1f
    private var curWet = wetGain(wet)
    private val pre = Array(2) { FloatArray((0.05 * sampleRate).toInt()) }
    private var preW = 0
    private val apL = AP.map { Allpass(nextPrime((it * sampleRate / 1000).toInt())) }
    private val apR = AP.map { Allpass(nextPrime(((it + 0.31) * sampleRate / 1000).toInt())) }
    private val hpL = Biquad.highPass(sampleRate, 160.0)
    private val hpR = Biquad.highPass(sampleRate, 160.0)
    private var lfo = 0.0
    private val x = FloatArray(8)

    /** Tiempo de caída (s) hasta -60 dB. */
    val rt60: Float get() = rt60(size)

    private fun configure() {
        // El tamaño se mueve suave para poder girar la perilla mientras suena.
        val target = size.coerceIn(0f, 1f)
        val s = if (curSize < 0) target else curSize + (target - curSize) * 0.15f
        if (curSize >= 0 && abs(s - curSize) < 1e-5f) return
        curSize = s
        val rt = rt60(s)
        var g2 = 0.0
        for (i in 0 until 8) {
            gains[i] = 10.0.pow(-3.0 * delays[i] / (rt * sampleRate)).toFloat()
            g2 += gains[i] * gains[i]
        }
        dampK = 0.22f + 0.2f * s
        norm = sqrt(1.0 - g2 / 8).toFloat() * 2.7f
    }

    /** Suma la cola de [send] (estéreo) a [out], [n] frames. */
    fun process(send: FloatArray, out: FloatArray, n: Int) {
        val wetTarget = wetGain(wet)
        configure()
        if (wetTarget == 0f && curWet < 1e-6f) { curWet = 0f; tick(send, null, n, 0f); return }
        tick(send, out, n, wetTarget)
    }

    private fun tick(send: FloatArray, out: FloatArray?, n: Int, wetTarget: Float) {
        val preLen = pre[0].size
        val preD = ((0.008f + 0.022f * curSize) * sampleRate).toInt().coerceAtMost(preLen - 1)
        val k = dampK
        for (i in 0 until n) {
            pre[0][preW] = hpL.process(send[2 * i])
            pre[1][preW] = hpR.process(send[2 * i + 1])
            var pr = preW - preD; if (pr < 0) pr += preLen
            var il = pre[0][pr]; var ir = pre[1][pr]
            if (++preW == preLen) preW = 0
            for (a in apL) il = a.process(il)
            for (a in apR) ir = a.process(ir)
            lfo += 2 * PI * 0.63 / sampleRate
            if (lfo > 2 * PI) lfo -= 2 * PI
            for (j in 0 until 8) {
                val line = lines[j]; val size = line.size
                var v: Float
                if (j == 1 || j == 6) {
                    val m = 8f + 6f * sin(if (j == 1) lfo else lfo + 1.7).toFloat()
                    val d = delays[j] + m
                    val di = d.toInt(); val fr = d - di
                    var a = wp[j] - di; if (a < 0) a += size
                    var b = a - 1; if (b < 0) b += size
                    v = line[a] * (1 - fr) + line[b] * fr
                } else {
                    var a = wp[j] - delays[j]; if (a < 0) a += size
                    v = line[a]
                }
                damp[j] = v * (1 - k) + damp[j] * k + 1e-20f
                x[j] = damp[j] * gains[j]
            }
            if (out != null) {
                curWet += (wetTarget - curWet) * 0.0015f
                val w = curWet * norm
                out[2 * i] += w * (x[0] - x[1] + x[2] - x[3] + x[4] - x[5] + x[6] - x[7]) * 0.5f
                out[2 * i + 1] += w * (x[0] + x[1] - x[2] - x[3] + x[4] + x[5] - x[6] - x[7]) * 0.5f
            }
            hadamard(x)
            for (j in 0 until 8) {
                val line = lines[j]
                line[wp[j]] = x[j] + (if (j and 1 == 0) il else ir) * (if (j and 2 == 0) 0.5f else -0.5f)
                if (++wp[j] == line.size) wp[j] = 0
            }
        }
    }

    private class Allpass(len: Int) {
        private val buf = FloatArray(len)
        private var p = 0
        fun process(x: Float): Float {
            val d = buf[p]
            val v = x + d * 0.6f
            buf[p] = v + 1e-20f
            if (++p == buf.size) p = 0
            return d - 0.6f * v
        }
    }

    companion object {
        private val MS = doubleArrayOf(29.7, 37.1, 41.1, 47.3, 53.9, 61.3, 67.9, 77.7).toList()
        private val AP = listOf(4.77, 3.6, 12.73, 9.31)
        fun rt60(size: Float): Float = 0.7f * (7f).pow(size.coerceIn(0f, 1f)) // 0,7 s (sala) .. 4,9 s (catedral)
        fun wetGain(w: Float): Float = w.coerceIn(0f, 1f).let { if (it <= 0f) 0f else it.pow(1.3f) }

        private fun hadamard(v: FloatArray) {
            var h = 1
            while (h < 8) {
                var i = 0
                while (i < 8) {
                    for (j in i until i + h) { val a = v[j]; val b = v[j + h]; v[j] = a + b; v[j + h] = a - b }
                    i += h * 2
                }
                h *= 2
            }
            for (i in 0 until 8) v[i] *= 0.35355339f
        }

        private fun nextPrime(n: Int): Int { var p = n or 1; while (!(3..sqrt(p.toDouble()).toInt() step 2).all { p % it != 0 }) p += 2; return p }
    }
}
