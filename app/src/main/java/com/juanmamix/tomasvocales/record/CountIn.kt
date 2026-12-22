package com.juanmamix.tomasvocales.record

import com.juanmamix.tomasvocales.data.Beat
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Cuenta previa sobre la línea de tiempo de la canción (puede caer en tiempos negativos). Pura. */
internal class CountIn(
    /** Momento (ms de la canción) de cada pulso; el último queda un pulso entero antes de entrar. */
    val beatsMs: List<Double>,
    val startMs: Double,
) {
    /** Dónde empieza a correr todo: un respiro antes del primer pulso, para que no se coma el ataque. */
    val leadMs: Double = min((beatsMs.firstOrNull() ?: startMs) - 250, startMs - 250)

    /** Lo que falta en [ms]: 4, 3, 2, 1; 0 si ya empezó (o todavía no sonó el primero, da el total). */
    fun remaining(ms: Double): Int = if (beatsMs.isEmpty() || ms >= startMs) 0 else (beatsMs.size - max(0, beatsMs.indexOfLast { it <= ms })).coerceAtLeast(1)

    companion object {
        /** La cuenta va a tempo y en fase con los pulsos de la canción en ese lugar. */
        fun of(startFrame: Long, sampleRate: Int, beats: List<Beat>, count: Int): CountIn {
            val start = startFrame * 1000.0 / sampleRate
            if (count <= 0) return CountIn(emptyList(), start)
            val i = beats.indexOfLast { it.ms <= start + 25 }
            val anchor = beats.getOrNull(i) ?: beats.firstOrNull()
            val near = max(i, 0)
            // Tempo local: el promedio de hasta 4 pulsos alrededor de la entrada.
            val a = max(0, min(near, beats.size - 5)); val b = min(beats.size - 1, a + 4)
            val period = (if (b > a) (beats[b].ms - beats[a].ms).toDouble() / (b - a) else 667.0).coerceIn(250.0, 2000.0)
            var ref = anchor?.ms?.toDouble() ?: start
            while (ref > start + 25) ref -= period
            // Después del último pulso escrito la grilla sigue igual.
            if (i == beats.size - 1) while (ref + period <= start + 25) ref += period
            // Si se entra justo antes de un pulso, contar hasta ese pulso dejaría uno trunco: se usa el anterior.
            return CountIn((count downTo 1).map { ref - it * period }, start)
        }
    }

    fun leadFrame(sampleRate: Int): Long = (leadMs * sampleRate / 1000).roundToLong()
}
