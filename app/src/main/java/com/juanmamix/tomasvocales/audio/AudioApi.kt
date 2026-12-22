package com.juanmamix.tomasvocales.audio

import android.content.Context
import kotlinx.coroutines.flow.Flow
import java.io.File
import kotlin.math.abs

// El resto del contrato vive en: LiveTransport.kt (Transports), SongTracks.kt, Synth.kt, PitchTracker.kt,
// RangeDetector.kt (RangeTest), Calibration.kt (LatencyTest), AudioImport.kt y OfflineMix.kt.

object Waveform {
    /** Picos 0..1 en [buckets] tramos del rango [from, to) de frames DEL ARCHIVO; fuera del archivo da 0. */
    fun peaks(file: File, channels: Int, from: Long, to: Long, buckets: Int): FloatArray {
        val out = FloatArray(buckets.coerceAtLeast(0))
        if (to <= from || out.isEmpty()) return out
        PcmReader(file, channels).use { r ->
            val span = (to - from).toDouble() / buckets
            val block = 8192
            val b = FloatArray(block * channels)
            if (span < 1) { // más tramos que frames: cada tramo muestra el frame que le toca
                for (i in out.indices) { r.read(from + (i * span).toLong(), 1, b); for (c in 0 until channels) out[i] = maxOf(out[i], abs(b[c])) }
                return out
            }
            var p = from.coerceAtLeast(0)
            val end = minOf(to, r.frames)
            while (p < end) {
                val n = minOf(block.toLong(), end - p).toInt()
                r.read(p, n, b)
                for (i in 0 until n) {
                    var m = 0f
                    for (c in 0 until channels) { val a = abs(b[i * channels + c]); if (a > m) m = a }
                    val k = ((p + i - from) / span).toInt().coerceAtMost(buckets - 1)
                    if (m > out[k]) out[k] = m
                }
                p += n
            }
        }
        return out
    }
}

/** Salida de audio actual. [key] identifica la ruta para guardar la latencia por auricular. */
data class AudioRoute(val key: String, val label: String, val isHeadphones: Boolean, val isBluetooth: Boolean) {
    companion object {
        fun current(context: Context): AudioRoute = Routes.current(context)
        fun flow(context: Context): Flow<AudioRoute> = Routes.flow(context)
    }
}
