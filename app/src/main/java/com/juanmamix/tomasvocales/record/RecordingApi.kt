package com.juanmamix.tomasvocales.record

import com.juanmamix.tomasvocales.audio.AudioRoute
import com.juanmamix.tomasvocales.audio.PitchReading
import com.juanmamix.tomasvocales.data.Take

/** REHEARSING: suena la voz y se mide la afinación, pero no se graba nada. */
enum class RecPhase { IDLE, PREPARING, COUNT_IN, RECORDING, SAVING, SAVED, ERROR, REHEARSING }

/** Resultado de una vuelta de ensayo. [tuning] null: no se cantó lo suficiente, o no hay cómo medirlo. */
data class Lap(val number: Int, val tuning: Int?)

data class RecState(
    val phase: RecPhase = RecPhase.IDLE,
    val cameraReady: Boolean = false,
    /** Pulsos que faltan durante la cuenta previa (4,3,2,1). */
    val countdown: Int = 0,
    val positionFrames: Long = 0,
    val level: Float = 0f,
    val pitch: PitchReading? = null,
    val route: AudioRoute? = null,
    /** true si hay latencia calibrada para la ruta actual. */
    val calibrated: Boolean = false,
    /** Última toma guardada (en SAVED). */
    val saved: Take? = null,
    /** Última vuelta de ensayo completa. */
    val lap: Lap? = null,
    val error: String? = null,
)

/** Valores que puede traer Take.warnings. La grabación nunca se pierde por ninguno de estos motivos. */
object TakeWarnings {
    /** Se grabó solo la voz (sin cámara, o el video quedó ilegible). */
    const val NO_VIDEO = "sin_video"
    /** El video se cortó antes que la voz. */
    const val SHORT_VIDEO = "video_cortado"
    /** El teléfono no informó cuándo suena o se captura el audio: la sincronía es aproximada. */
    const val NO_TIMESTAMPS = "sin_marcas_de_tiempo"
    const val ROUTE_CHANGED = "ruta_cambio"
    const val HEADPHONES_UNPLUGGED = "auriculares_desconectados"
    const val FOCUS_LOST = "foco_perdido"
    const val DISK_FULL = "disco_lleno"
    const val MIC_FAILED = "fallo_microfono"
    const val AUDIO_FAILED = "fallo_salida"
    const val CLIPPED = "voz_saturada"
    const val NOT_CALIBRATED = "latencia_sin_calibrar"
    const val NO_HEADPHONES = "sin_auriculares"
    /** Los relojes de micrófono y auricular se corrieron más de 20 ms a lo largo de la toma. */
    const val CLOCK_DRIFT = "deriva_de_relojes"
    /** La guía se entrecortó (teléfono muy cargado): desde ahí la toma puede quedar corrida. */
    const val UNDERRUN = "guia_entrecortada"
    /** Casi no entró sonido por el micrófono. */
    const val SILENT = "sin_voz"
    /** La agrega el repositorio al recuperar una toma después de un cierre inesperado. */
    const val RECOVERED = "recuperada"
}
