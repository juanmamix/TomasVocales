package com.juanmamix.tomasvocales.audio

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Relación "frame de un stream de audio ↔ reloj monotónico" a partir de muchas marcas de tiempo.
 *
 * Una marca suelta puede venir corrida varios ms (sobre todo al arrancar y por Bluetooth). Para
 * ubicar las tomas se usa [line]: regresión robusta sobre todas las muestras. Para animar pantalla y
 * video se usa [live]: suave y monótona.
 */
internal class StreamClock(val sampleRate: Int) {

    /** frame = frame0 + (nanos - nanos0) * rate */
    class Line(val nanos0: Long, val frame0: Double, val rate: Double, val samples: Int) {
        fun frameAt(nanos: Double): Double = frame0 + (nanos - nanos0) * rate
        fun nanosAt(frame: Double): Double = nanos0 + (frame - frame0) / rate
    }

    private val nominal = sampleRate / 1e9
    private var frames = LongArray(256)
    private var nanos = LongArray(256)
    private var count = 0
    private var minGapNanos = 40_000_000L

    // Ventana corta para la posición en vivo.
    private val win = 24
    private val wF = LongArray(win)
    private val wN = LongArray(win)
    private var wCount = 0
    private var lastFrame = -1L

    private var liveInit = false
    private var liveFrame = 0.0
    private var liveNanos = 0L

    /** Marcas reales del sistema recibidas (0 = el equipo no las da). */
    val hasTimestamps: Boolean @Synchronized get() = count >= 2

    @Synchronized
    fun add(frame: Long, atNanos: Long) {
        if (frame == lastFrame) return
        lastFrame = frame
        window(frame, atNanos)
        if (count > 0 && atNanos - nanos[count - 1] < minGapNanos) return
        if (count == frames.size) {
            if (count >= 4096) {
                // Tomas largas: quedarse con una de cada dos y espaciar las próximas.
                for (i in 0 until count / 2) { frames[i] = frames[2 * i]; nanos[i] = nanos[2 * i] }
                count /= 2
                minGapNanos *= 2
            } else { frames = frames.copyOf(count * 2); nanos = nanos.copyOf(count * 2) }
        }
        frames[count] = frame; nanos[count] = atNanos; count++
    }

    /** Muestra aproximada (sin marca del sistema): solo sirve para mostrar la posición. */
    @Synchronized
    fun addCoarse(frame: Long, atNanos: Long) { if (count == 0 && frame != lastFrame) { lastFrame = frame; window(frame, atNanos) } }

    private fun window(frame: Long, atNanos: Long) {
        wF[wCount % win] = frame; wN[wCount % win] = atNanos; wCount++
    }

    /** Regresión robusta (descarta atípicos). null si no hay marcas. */
    @Synchronized
    fun line(): Line? {
        val n = count
        if (n == 0) return null
        val t0 = nanos[n / 2]
        // Offsets respecto de la frecuencia nominal: números chicos, sin problemas de precisión.
        val x = DoubleArray(n) { (nanos[it] - t0) / 1e9 }
        val y = DoubleArray(n) { (frames[it] - frames[n / 2]) - (nanos[it] - t0) * nominal }
        val keep = BooleanArray(n) { true }
        var a = median(y.copyOf())
        var b = 0.0
        val span = x[n - 1] - x[0]
        repeat(5) { pass ->
            val res = DoubleArray(n) { abs(y[it] - a - b * x[it]) }
            val lim = max(4.0 * 1.4826 * median(res.copyOf()), sampleRate * 0.0003)
            for (i in 0 until n) keep[i] = res[i] <= lim
            var sw = 0.0; var sx = 0.0; var sy = 0.0
            for (i in 0 until n) if (keep[i]) { sw++; sx += x[i]; sy += y[i] }
            if (sw < 1) return@repeat
            val mx = sx / sw; val my = sy / sw
            var sxx = 0.0; var sxy = 0.0
            for (i in 0 until n) if (keep[i]) { sxx += (x[i] - mx) * (x[i] - mx); sxy += (x[i] - mx) * (y[i] - my) }
            // Con pocos segundos la pendiente sale del ruido: se usa la nominal.
            b = if (span > 5 && sw >= 20 && sxx > 0) (sxy / sxx).coerceIn(-MAX_DRIFT * sampleRate, MAX_DRIFT * sampleRate) else 0.0
            a = my - b * mx
        }
        return Line(t0, frames[n / 2] + a, nominal + b / 1e9, n)
    }

    /**
     * Frame que suena en [now], para animar: nunca retrocede y corrige de a poco. Mientras no hay
     * marcas (recién arranca) se queda en 0.
     */
    @Synchronized
    fun live(now: Long): Double {
        if (wCount == 0) return liveFrame
        val m = min(wCount, win)
        val ref = wN[(wCount - 1) % win]
        val off = DoubleArray(m) { wF[it] + (ref - wN[it]) * nominal }
        val est = max(0.0, median(off) + (now - ref) * nominal)
        if (!liveInit) { liveInit = true; liveFrame = max(liveFrame, est); liveNanos = now; return liveFrame }
        val dt = max(0L, now - liveNanos)
        liveNanos = max(liveNanos, now)
        val pred = liveFrame + dt * nominal
        val err = est - pred
        val next = when {
            err > sampleRate * 0.12 -> est
            else -> pred + err * min(1.0, dt / 2.5e8)
        }
        liveFrame = max(liveFrame, next)
        return liveFrame
    }

    companion object {
        private const val MAX_DRIFT = 5e-4
        fun median(v: DoubleArray): Double {
            v.sort()
            val n = v.size
            return if (n % 2 == 1) v[n / 2] else (v[n / 2 - 1] + v[n / 2]) / 2
        }
    }
}

/** Cuentas de sincronía de una toma, puras. */
internal object TakeSync {
    /**
     * Frame de la canción que sonaba al capturarse el frame 0 de la voz.
     *
     * [songAtStreamZero]: frame de la canción que corresponde al frame 0 del stream de salida
     * (= startFrame menos la cuenta previa). Se evalúa en la mitad de la toma: si los relojes de
     * entrada y salida derivan un poco (auricular USB o Bluetooth), el error se reparte entre las
     * dos puntas en vez de acumularse al final.
     */
    fun audioStartFrame(play: StreamClock.Line, rec: StreamClock.Line, songAtStreamZero: Long, vocalFrames: Long): Long {
        val mid = vocalFrames / 2
        return Math.round(songAtStreamZero + play.frameAt(rec.nanosAt(mid.toDouble())) - mid)
    }

    /** Deriva (ms) entre los relojes de entrada y salida a lo largo de la toma. */
    fun driftMs(play: StreamClock.Line, rec: StreamClock.Line, vocalFrames: Long, sampleRate: Int): Double {
        val a = play.frameAt(rec.nanosAt(0.0))
        val b = play.frameAt(rec.nanosAt(vocalFrames.toDouble()))
        return ((b - a) - vocalFrames) * 1000.0 / sampleRate
    }

    /** Posición de la canción (ms) al primer cuadro de video. */
    fun videoStartMs(play: StreamClock.Line, songAtStreamZero: Long, videoStartNanos: Long, sampleRate: Int): Double =
        (songAtStreamZero + play.frameAt(videoStartNanos.toDouble())) * 1000.0 / sampleRate
}
