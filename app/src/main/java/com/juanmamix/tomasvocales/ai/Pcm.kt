package com.juanmamix.tomasvocales.ai

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt

/** Lectura por posición de un PCM de 16 bit little endian intercalado. Fuera del archivo hay silencio. */
internal class PcmReader(file: File, private val channels: Int) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    val frames: Long = raf.length() / (2 * channels)
    private var bytes = ByteArray(0)

    /** Llena [out] (count·canales) con los cuadros desde [start]. */
    fun read(start: Long, count: Int, out: ShortArray) {
        val from = start.coerceIn(0, frames)
        val to = (start + count).coerceIn(from, frames)
        val n = ((to - from) * channels).toInt()
        if (n == 0) { out.fill(0, 0, count * channels); return }
        if (bytes.size < 2 * n) bytes = ByteArray(2 * n)
        raf.seek(from * 2 * channels)
        raf.readFully(bytes, 0, 2 * n)
        val off = ((from - start) * channels).toInt()
        out.fill(0, 0, off)
        for (i in 0 until n) out[off + i] = ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
        out.fill(0, off + n, count * channels)
    }

    fun peak(onBlock: () -> Unit): Int {
        val b = ShortArray(BLOCK * channels)
        var p = 0
        for (s in 0 until frames step BLOCK.toLong()) {
            onBlock()
            read(s, BLOCK, b)
            for (v in b) p = maxOf(p, abs(v.toInt()))
        }
        return p
    }

    override fun close() = raf.close()

    companion object { const val BLOCK = 1 shl 16 }
}

/**
 * Remuestreo racional [from]→[to] Hz: seno cardinal con ventana de Kaiser y una fase precalculada por posición
 * fraccionaria. No introduce retardo: la salida n es el instante n·from/to de la entrada.
 */
internal class Resampler(val from: Int, val to: Int) {
    private val up: Int
    private val down: Int
    /** Muestras de entrada que hacen falta a cada lado de una salida. */
    val half: Int
    private val taps: Int
    private val table: FloatArray

    init {
        val g = gcd(from, to)
        up = to / g; down = from / g
        val cut = 0.92 * minOf(1.0, to.toDouble() / from)
        half = ceil(32 / minOf(1.0, to.toDouble() / from)).toInt()
        taps = 2 * half
        table = FloatArray(up * taps)
        val row = DoubleArray(taps)
        val i0b = bessel(BETA)
        for (p in 0 until up) {
            var sum = 0.0
            for (k in 0 until taps) {
                val x = (k - half + 1) - p.toDouble() / up
                val u = x / half
                val w = if (abs(u) >= 1) 0.0 else bessel(BETA * sqrt(1 - u * u)) / i0b
                val y = PI * cut * x
                row[k] = w * (if (abs(y) < 1e-9) 1.0 else sin(y) / y)
                sum += row[k]
            }
            for (k in 0 until taps) table[p * taps + k] = (row[k] / sum).toFloat()
        }
    }

    /** Primera muestra de entrada que usa la salida [n]; usa 2·half consecutivas. */
    fun firstInput(n: Long): Long = n * down / up - half + 1

    /** Salidas [n], [n]+count en [dst] desde [dstAt]; [src][i] es la muestra de entrada [srcBase]+i. */
    fun process(n: Long, count: Int, src: FloatArray, srcBase: Long, dst: FloatArray, dstAt: Int = 0) {
        for (i in 0 until count) {
            val pos = (n + i) * down
            val at = (pos / up - half + 1 - srcBase).toInt()
            val row = (pos % up).toInt() * taps
            var s = 0f
            for (k in 0 until taps) s += table[row + k] * src[at + k]
            dst[dstAt + i] = s
        }
    }

    companion object {
        private const val BETA = 9.0
        private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
        private fun bessel(x: Double): Double {
            var s = 1.0; var t = 1.0; var k = 1
            while (t > 1e-12 * s) { val h = x / (2 * k++); t *= h * h; s += t }
            return s
        }
    }
}
