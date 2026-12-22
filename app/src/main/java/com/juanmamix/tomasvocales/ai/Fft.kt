package com.juanmamix.tomasvocales.ai

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * FFT compleja de largo 2^a·3^b (Stockham, radix 4/2/3), en Float y sin asignar memoria por llamada.
 * Hace falta base mixta porque los modelos MDX usan ventanas de 6144 = 2^11·3. No es segura entre hilos.
 */
internal class ComplexFft(val n: Int) {
    private class Stage(val radix: Int, val m: Int, val stride: Int, val wr: Array<FloatArray>, val wi: Array<FloatArray>)

    private val stages = ArrayList<Stage>()
    private val tr = FloatArray(n)
    private val ti = FloatArray(n)

    init {
        require(n >= 2)
        var len = n
        var stride = 1
        while (len > 1) {
            val r = if (len % 4 == 0) 4 else if (len % 2 == 0) 2 else 3
            require(len % r == 0) { "Largo de FFT no soportado: $n" }
            val m = len / r
            fun tw(f: (Double) -> Double) = Array(r - 1) { j -> FloatArray(m) { q -> f(-2.0 * PI * (j + 1) * q / len).toFloat() } }
            stages += Stage(r, m, stride, tw(::cos), tw(::sin))
            len = m
            stride *= r
        }
    }

    /** Directa, en el lugar, sin normalizar. */
    fun forward(re: FloatArray, im: FloatArray) {
        var xr = re; var xi = im; var yr = tr; var yi = ti
        for (st in stages) {
            when (st.radix) {
                4 -> radix4(st, xr, xi, yr, yi)
                3 -> radix3(st, xr, xi, yr, yi)
                else -> radix2(st, xr, xi, yr, yi)
            }
            val a = xr; xr = yr; yr = a
            val b = xi; xi = yi; yi = b
        }
        if (xr !== re) { System.arraycopy(xr, 0, re, 0, n); System.arraycopy(xi, 0, im, 0, n) }
    }

    /** Inversa sin dividir por n: es la directa con las partes real e imaginaria intercambiadas. */
    fun inverseUnscaled(re: FloatArray, im: FloatArray) = forward(im, re)

    private fun radix4(st: Stage, xr: FloatArray, xi: FloatArray, yr: FloatArray, yi: FloatArray) {
        val s = st.stride; val m = st.m; val sm = s * m
        val w1r = st.wr[0]; val w2r = st.wr[1]; val w3r = st.wr[2]
        val w1i = st.wi[0]; val w2i = st.wi[1]; val w3i = st.wi[2]
        for (q in 0 until m) {
            val c1 = w1r[q]; val d1 = w1i[q]; val c2 = w2r[q]; val d2 = w2i[q]; val c3 = w3r[q]; val d3 = w3i[q]
            val i0 = s * q
            val o0 = 4 * i0
            for (k in 0 until s) {
                val a = i0 + k; val b = a + sm; val c = b + sm; val d = c + sm
                val ar = xr[a]; val ai = xi[a]; val br = xr[b]; val bi = xi[b]
                val cr = xr[c]; val ci = xi[c]; val dr = xr[d]; val di = xi[d]
                val pr = ar + cr; val pi = ai + ci; val mr = ar - cr; val mi = ai - ci
                val sr = br + dr; val si = bi + di; val jr = -(bi - di); val ji = br - dr
                val o = o0 + k
                yr[o] = pr + sr; yi[o] = pi + si
                val r1 = mr - jr; val z1 = mi - ji
                yr[o + s] = r1 * c1 - z1 * d1; yi[o + s] = r1 * d1 + z1 * c1
                val r2 = pr - sr; val z2 = pi - si
                yr[o + 2 * s] = r2 * c2 - z2 * d2; yi[o + 2 * s] = r2 * d2 + z2 * c2
                val r3 = mr + jr; val z3 = mi + ji
                yr[o + 3 * s] = r3 * c3 - z3 * d3; yi[o + 3 * s] = r3 * d3 + z3 * c3
            }
        }
    }

    private fun radix3(st: Stage, xr: FloatArray, xi: FloatArray, yr: FloatArray, yi: FloatArray) {
        val s = st.stride; val m = st.m; val sm = s * m
        for (q in 0 until m) {
            val c1 = st.wr[0][q]; val d1 = st.wi[0][q]; val c2 = st.wr[1][q]; val d2 = st.wi[1][q]
            for (k in 0 until s) {
                val a = s * q + k; val b = a + sm; val c = b + sm
                val ar = xr[a]; val ai = xi[a]
                val pr = xr[b] + xr[c]; val pi = xi[b] + xi[c]
                val jr = -H3 * (xi[b] - xi[c]); val ji = H3 * (xr[b] - xr[c])
                val hr = ar - .5f * pr; val hi = ai - .5f * pi
                val o = 3 * s * q + k
                yr[o] = ar + pr; yi[o] = ai + pi
                val r1 = hr - jr; val z1 = hi - ji
                yr[o + s] = r1 * c1 - z1 * d1; yi[o + s] = r1 * d1 + z1 * c1
                val r2 = hr + jr; val z2 = hi + ji
                yr[o + 2 * s] = r2 * c2 - z2 * d2; yi[o + 2 * s] = r2 * d2 + z2 * c2
            }
        }
    }

    private fun radix2(st: Stage, xr: FloatArray, xi: FloatArray, yr: FloatArray, yi: FloatArray) {
        val s = st.stride; val m = st.m; val sm = s * m
        for (q in 0 until m) {
            val c1 = st.wr[0][q]; val d1 = st.wi[0][q]
            for (k in 0 until s) {
                val a = s * q + k; val b = a + sm
                val o = 2 * s * q + k
                yr[o] = xr[a] + xr[b]; yi[o] = xi[a] + xi[b]
                val r = xr[a] - xr[b]; val z = xi[a] - xi[b]
                yr[o + s] = r * c1 - z * d1; yi[o + s] = r * d1 + z * c1
            }
        }
    }

    private companion object { val H3 = (sqrt(3.0) / 2).toFloat() }
}
