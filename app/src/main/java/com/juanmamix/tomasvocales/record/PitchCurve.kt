package com.juanmamix.tomasvocales.record

import java.io.File

/**
 * Curva de afinación de una toma, en `takes/<id>.pitch`. Texto, una lectura por renglón (cada ~20 ms,
 * solo donde hubo voz clara):
 *
 *     # tomasvocales pitch 1
 *     <ms de la canción> <nota MIDI con dos decimales>
 *
 * Los ms ya están compensados por la latencia con la que se guardó la toma (sin el ajuste fino manual:
 * si se cambia Take.nudgeMs hay que restarlo al dibujar).
 */
object PitchCurve {
    private const val HEADER = "# tomasvocales pitch 1"

    fun file(takesDir: File, takeId: String) = File(takesDir, "$takeId.pitch")

    fun write(file: File, curve: List<Pair<Int, Float>>) = file.bufferedWriter().use { w ->
        w.write(HEADER); w.newLine()
        for ((ms, midi) in curve) { w.write("$ms ${"%.2f".format(java.util.Locale.US, midi)}"); w.newLine() }
    }

    /** Vacía si la toma no tiene curva. */
    fun read(file: File): List<Pair<Int, Float>> = if (!file.exists()) emptyList() else file.useLines { l ->
        l.filter { it.isNotEmpty() && it[0] != '#' }.mapNotNull {
            val s = it.indexOf(' ')
            if (s < 0) null else (it.substring(0, s).toIntOrNull() ?: return@mapNotNull null) to (it.substring(s + 1).toFloatOrNull() ?: return@mapNotNull null)
        }.toList()
    }
}
