package com.juanmamix.tomasvocales.audio

import android.content.Context
import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.GuidePreset
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import kotlinx.coroutines.flow.StateFlow
import java.io.File

// CONTRATO (rama audio). Las firmas públicas no cambian; la implementación sí.

enum class Bus { GUIDE, VOICE, CLICK }

/**
 * Pista de la mezcla: un PCM ubicado en la línea de tiempo de la canción. gain/pan/muted se pueden
 * cambiar mientras suena; la mezcla los suaviza (~20 ms) para que no haga clicks. También la ubicación
 * y el recorte (offsetFrames/inFrame/outFrame): el salto se cruza con un fundido de ~10 ms.
 */
class MixTrack(
    val id: String,
    val file: File,
    val channels: Int,
    offsetFrames: Long,
    val bus: Bus,
    gain: Float = 1f,
    pan: Float = 0f,
    muted: Boolean = false,
    /** Fuera de [inFrame, outFrame) la pista calla, con fundido de 30 ms. */
    inFrame: Long = Long.MIN_VALUE,
    outFrame: Long = Long.MAX_VALUE,
) {
    @Volatile var offsetFrames = offsetFrames
    @Volatile var inFrame = inFrame
    @Volatile var outFrame = outFrame
    @Volatile var gain = gain
    @Volatile var pan = pan
    @Volatile var muted = muted
    /**
     * Nivelado automático (y otros factores fijos): multiplica a [gain]. La pantalla mueve [gain] con el
     * fader de la voz sin tener que saber cuánto levantó o bajó el nivelado.
     */
    @Volatile var baseGain = 1f
    /** Último pico de salida (0..1), para los medidores. */
    @Volatile var level = 0f
}

data class TransportState(
    val playing: Boolean = false,
    val positionFrames: Long = 0,
    val lengthFrames: Long = 0,
    val loopIn: Long? = null,
    val loopOut: Long? = null,
)

/** Reproductor con posición: lo usan canción, revisión, A/B, mezcla y vista previa del video. */
interface Transport {
    val sampleRate: Int
    val tracks: List<MixTrack>
    /** Se publica ~30 veces por segundo mientras suena. */
    val state: StateFlow<TransportState>
    /** Posición de lo que se está OYENDO ahora (con la latencia de salida descontada). Se puede llamar por cuadro. */
    fun positionFrames(): Long
    fun play()
    fun pause()
    fun seek(frame: Long)
    /** Bucle [from, to); null lo quita. */
    fun setLoop(from: Long?, to: Long?)
    fun setReverb(wet: Float, size: Float)
    fun release()
}

enum class Timbre { CHOIR, PIANO }

/** Nota que está cantando la persona. [midi] con decimales (60.25 = Do4 + 25 cents). */
data class PitchReading(val midi: Float, val confidence: Float, val rms: Float)
