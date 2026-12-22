package com.juanmamix.tomasvocales.audio

import android.content.Context
import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.GuidePreset
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.VocalRange
import kotlinx.coroutines.flow.StateFlow
import java.io.File

// CONTRATO (rama audio): reemplazar los TODO; se puede repartir en más archivos conservando nombres y firmas.

object Transports {
    fun create(context: Context, sampleRate: Int, lengthFrames: Long, tracks: List<MixTrack>, reverb: Float = 0f, reverbSize: Float = 0.6f): Transport = TODO("audio")
}

/** Arma las pistas de una canción. Bloqueante (puede sintetizar partes): llamar en Dispatchers.Default. */
object SongTracks {
    /** ids: "voice:<voiceId>" (toma final), "part:<voiceId>" (sintetizador), "src:<sourceId>" (audio de guía), "click". */
    fun full(repo: SongRepository, song: Song): List<MixTrack> = TODO("audio")
    /** Lo que se oye al grabar la voz según el preset (sin la propia toma). */
    fun guideFor(repo: SongRepository, song: Song, voiceId: String, preset: GuidePreset, metronome: Boolean): List<MixTrack> = TODO("audio")
    /** Pista de una toma puntual, id "take:<takeId>", con su recorte aplicado o no y nivelada por RMS si song.mix.autoLevel. */
    fun take(repo: SongRepository, song: Song, voiceId: String, takeId: String, applyTrim: Boolean): MixTrack = TODO("audio")
    /** Solo lo que va al video: finales no silenciadas + guía con song.mix.guideGain (si > 0). */
    fun forExport(repo: SongRepository, song: Song): List<MixTrack> = TODO("audio")
}

object Synth {
    /** Rinde una parte a PCM mono 16 bit. Cacheable. */
    fun renderPart(part: Part, transpose: Int, sampleRate: Int, lengthFrames: Long, timbre: Timbre, out: File): Unit = TODO("audio")
    fun renderClicks(beats: List<Beat>, sampleRate: Int, lengthFrames: Long, out: File): Unit = TODO("audio")
    /** Toca una nota suelta ya mismo (repertorio, test de rango, tocar el piano roll). */
    fun playNote(midi: Int, ms: Int = 700, timbre: Timbre = Timbre.CHOIR): Unit = TODO("audio")
}

/** Detector monofónico (YIN/MPM). Se alimenta con bloques del micrófono; devuelve null si no hay voz clara. */
class PitchTracker(val sampleRate: Int) {
    fun feed(samples: ShortArray, count: Int): PitchReading? = TODO("audio")
}

/** Barrido de rango vocal: micrófono + PitchTracker + detección de notas sostenidas. */
class RangeTest(context: Context) {
    data class State(
        val running: Boolean = false,
        val current: PitchReading? = null,
        /** Notas (MIDI) sostenidas al menos 250 ms y afinadas de manera estable → segundos acumulados. */
        val held: Map<Int, Float> = emptyMap(),
        val low: Int? = null,
        val high: Int? = null,
        val level: Float = 0f,
        val error: String? = null,
    )
    val state: StateFlow<State> get() = TODO("audio")
    fun start(): Unit = TODO("audio")
    fun stop(): Unit = TODO("audio")
    /** null si no alcanzó (menos de 5 semitonos). */
    fun result(): VocalRange? = TODO("audio")
}

object Waveform {
    /** Picos 0..1 en [buckets] tramos del rango [from, to) de frames DEL ARCHIVO; fuera del archivo da 0. */
    fun peaks(file: File, channels: Int, from: Long, to: Long, buckets: Int): FloatArray = TODO("audio")
}

/** Salida de audio actual. [key] identifica la ruta para guardar la latencia por auricular. */
data class AudioRoute(val key: String, val label: String, val isHeadphones: Boolean, val isBluetooth: Boolean) {
    companion object {
        fun current(context: Context): AudioRoute = TODO("audio")
        fun flow(context: Context): kotlinx.coroutines.flow.Flow<AudioRoute> = TODO("audio")
    }
}

/** Prueba de aplauso. */
class LatencyTest(context: Context) {
    data class State(
        val running: Boolean = false,
        val countIn: Int = 0,
        /** Pulso actual 1..total (0 = todavía no empezó). */
        val beat: Int = 0,
        val total: Int = 12,
        /** Índices de los pulsos con aplauso detectado. */
        val detected: Set<Int> = emptySet(),
        val level: Float = 0f,
        val latencyMs: Double? = null,
        val spreadMs: Double? = null,
        val error: String? = null,
    )
    val state: StateFlow<State> get() = TODO("audio")
    fun start(): Unit = TODO("audio")
    fun stop(): Unit = TODO("audio")
}

object AudioImport {
    /** Decodifica cualquier audio a PCM estéreo 16 bit a [sampleRate] (remuestreo de calidad). Devuelve frames. */
    fun toPcm(src: File, dst: File, sampleRate: Int, progress: (Float) -> Unit = {}): Long = TODO("audio")
    /** Frecuencia nativa del archivo (44100/48000; otras → 48000). */
    fun nativeRate(src: File): Int = TODO("audio")
    /** Cambia la altura sin cambiar la duración (±12 semitonos), para transponer bases de audio. */
    fun pitchShift(src: File, channels: Int, sampleRate: Int, semitones: Int, dst: File, progress: (Float) -> Unit = {}): Unit = TODO("audio")
}

object OfflineMix {
    /** Fuente estéreo para exportar el rango [from, to): normalizada a -1 dBFS con limitador, fades de 15 ms y reverb. */
    fun forExport(repo: SongRepository, song: Song, from: Long, to: Long, progress: (Float) -> Unit = {}): PcmSource = TODO("audio")
}
