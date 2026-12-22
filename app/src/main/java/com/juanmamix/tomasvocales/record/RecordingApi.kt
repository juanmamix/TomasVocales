package com.juanmamix.tomasvocales.record

import android.content.Context
import androidx.camera.core.Preview
import androidx.lifecycle.LifecycleOwner
import com.juanmamix.tomasvocales.audio.AudioRoute
import com.juanmamix.tomasvocales.audio.PitchReading
import com.juanmamix.tomasvocales.data.GuidePreset
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Take
import kotlinx.coroutines.flow.StateFlow

// CONTRATO (rama audio).

enum class RecPhase { IDLE, PREPARING, COUNT_IN, RECORDING, SAVING, SAVED, ERROR }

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
    val error: String? = null,
)

/**
 * Graba una toma: guía + cuenta previa por auriculares, cámara (CameraX, video sin audio) y micrófono.
 * El guardado corre en App.scope: nunca depende de la pantalla.
 */
class RecordingController(private val context: Context, private val repo: SongRepository, val songId: String, val voiceId: String) {
    val state: StateFlow<RecState> get() = TODO("audio")
    fun bindCamera(owner: LifecycleOwner, surface: Preview.SurfaceProvider): Unit = TODO("audio")
    /** Arranca desde [startFrame] (con cuenta previa antes) hasta que se llame a stop() o termine la canción. */
    fun start(startFrame: Long, preset: GuidePreset, countInBeats: Int, metronome: Boolean, endFrame: Long? = null): Unit = TODO("audio")
    /** Posición de la canción que se está oyendo ahora (puede ser negativa/anterior a startFrame en la cuenta). */
    fun positionFrames(): Long = TODO("audio")
    fun stop(): Unit = TODO("audio")
    fun discard(): Unit = TODO("audio")
    fun release(): Unit = TODO("audio")
}
