package com.juanmamix.tomasvocales.data

import kotlinx.serialization.Serializable

/*
 * Modelo v2: Canción > Voz (parte del coro) > Tomas > una toma final por voz.
 *
 * Regla de tiempos: todo vive en la línea de tiempo de la canción. Lo que es audio se mide en
 * frames a Song.sampleRate; lo que es partitura (notas, pulsos, letra) en milisegundos.
 * Todo es inmutable: los cambios pasan por SongRepository.update { it.copy(...) }.
 */

/** Nota de una parte. [lyric]: sílaba que se canta en esta nota; si termina en "-" la palabra sigue. */
@Serializable
data class Note(
    val startMs: Int,
    val endMs: Int,
    /** Altura MIDI escrita (60 = Do4), sin transponer. */
    val pitch: Int,
    val velocity: Int = 90,
    val lyric: String? = null,
    /** true si con esta nota empieza un renglón nuevo de letra. */
    val newLine: Boolean = false,
)

@Serializable
data class Part(val id: String, val name: String, val notes: List<Note>)

@Serializable
data class Beat(val ms: Int, val downbeat: Boolean)

/** Partitura: una parte por voz, más los pulsos (para la cuenta previa y el metrónomo). */
@Serializable
data class Score(val parts: List<Part>, val beats: List<Beat> = emptyList(), val endMs: Int) {
    fun part(id: String?) = parts.firstOrNull { it.id == id }
}

/** Renglón de letra que no está atado a notas (LRC o texto pegado). [startMs] null = sin sincronizar. */
@Serializable
data class LyricLine(val text: String, val startMs: Int? = null)

@Serializable
enum class SourceRole { BASE, VOICE }

/** Pista de audio de guía, ya decodificada a PCM 16 bit LE a Song.sampleRate, en la carpeta de la canción. */
@Serializable
data class AudioSource(
    val id: String,
    val name: String,
    val file: String,
    val channels: Int,
    val frames: Long,
    val role: SourceRole = SourceRole.BASE,
    /** Si role == VOICE: a qué voz guía. */
    val voiceId: String? = null,
    val offsetFrames: Long = 0,
    val gain: Float = 1f,
)

/** Encuadre dentro de la celda: zoom >= 1 y centro normalizado (0..1) del video visto derecho. */
@Serializable
data class Framing(val zoom: Float = 1f, val cx: Float = 0.5f, val cy: Float = 0.5f)

@Serializable
data class Take(
    val id: String,
    val number: Int,
    val createdAt: Long,
    /** Frame de la canción que sonaba al capturarse el primer frame de voz, sin compensar latencia. */
    val audioStartFrame: Long,
    /** Posición de la canción (ms) al primer cuadro de video, sin compensar latencia. */
    val videoStartMs: Double,
    val latencyMs: Double,
    /** Ajuste fino manual (ms, positivo = la toma se adelanta). */
    val nudgeMs: Double = 0.0,
    val vocalFrames: Long = 0,
    val hasVideo: Boolean = true,
    /** Recorte no destructivo, en frames de la canción. null = sin recorte. */
    val inFrame: Long? = null,
    val outFrame: Long? = null,
    val framing: Framing = Framing(),
    /** Pico y RMS de la voz (0..1), calculados una vez al guardar. */
    val peak: Float = 0f,
    val rms: Float = 0f,
    /** Transposición total (semitonos) con la que se cantó. */
    val transpose: Int = 0,
    /** Salida de audio usada ("Bluetooth · WH-1000XM4"), para avisar si no estaba calibrada. */
    val route: String = "",
    /** Porcentaje de notas afinadas (0..100) o null si no había melodía. */
    val tuning: Int? = null,
    /** Avisos técnicos: "ruta_cambio", "sin_marcas_de_tiempo", "sin_video"... */
    val warnings: List<String> = emptyList(),
    /** Fecha en la que fue a la papelera; null = activa. */
    val deletedAt: Long? = null,
) {
    /** Frame de la canción donde cae el primer frame de la voz (puede ser negativo). */
    fun audioOffsetFrames(sampleRate: Int): Long =
        audioStartFrame - Math.round((latencyMs + nudgeMs) * sampleRate / 1000.0)

    /** Momento de la canción (ms) en que se ve el primer cuadro del video. */
    fun videoOffsetMs(cameraDelayMs: Double): Double = videoStartMs - latencyMs - nudgeMs - cameraDelayMs

    fun effectiveIn(sampleRate: Int): Long = maxOf(0L, inFrame ?: 0L, audioOffsetFrames(sampleRate))
    fun effectiveOut(sampleRate: Int, songFrames: Long): Long =
        minOf(songFrames, outFrame ?: Long.MAX_VALUE, audioOffsetFrames(sampleRate) + vocalFrames)
}

@Serializable
enum class GuidePreset { MY_LINE, MY_LINE_AND_BASE, RECORDED_CHOIR, EVERYTHING }

@Serializable
data class Voice(
    val id: String,
    val name: String,
    /** 1 o 2 signos para la capitular: "S", "M", "Bj". */
    val initial: String,
    val colorIndex: Int,
    val partId: String? = null,
    /** Corrimiento de octava propio de la voz, sumado a Song.transpose. */
    val octaveShift: Int = 0,
    val takes: List<Take> = emptyList(),
    val finalTakeId: String? = null,
    val gain: Float = 1f,
    /** -1 izquierda .. 1 derecha */
    val pan: Float = 0f,
    val muted: Boolean = false,
    val guidePreset: GuidePreset = GuidePreset.MY_LINE_AND_BASE,
) {
    val activeTakes get() = takes.filter { it.deletedAt == null }.sortedBy { it.number }
    val finalTake get() = activeTakes.firstOrNull { it.id == finalTakeId }
    fun take(id: String?) = takes.firstOrNull { it.id == id }
}

@Serializable
data class MixSettings(
    /** Volumen de la guía (bases y sintetizador) en el video final. 0 = a capella. */
    val guideGain: Float = 0f,
    val autoLevel: Boolean = true,
    /** 0 = seca .. 1 = catedral */
    val reverb: Float = 0.25f,
    val reverbSize: Float = 0.6f,
)

@Serializable
enum class Aspect(val w: Int, val h: Int) { VERTICAL(9, 16), SQUARE(1, 1), WIDE(16, 9), PORTRAIT_4_5(4, 5) }

@Serializable
enum class Template { GRID, LEAD, STRIPS, ENTRANCES }

/** Qué se ve en la celda fuera del recorte de la toma. */
@Serializable
enum class SilentMode { PLATE, DIM, ALWAYS }

@Serializable
data class VideoLayout(
    val aspect: Aspect = Aspect.VERTICAL,
    val template: Template = Template.GRID,
    /** Orden de las voces en el video; las que falten van al final. */
    val order: List<String> = emptyList(),
    val leadVoiceId: String? = null,
    val silentMode: SilentMode = SilentMode.PLATE,
    val showInitials: Boolean = true,
    val showTitle: Boolean = false,
    val showLyrics: Boolean = false,
    /** Separación entre celdas, en milésimas del lado corto. */
    val gap: Int = 0,
    val rangeInFrame: Long? = null,
    val rangeOutFrame: Long? = null,
    /** Lado corto del video: 720 o 1080. */
    val quality: Int = 1080,
)

/** Video oficial de YouTube como referencia: solo se reproduce con el reproductor oficial. */
@Serializable
data class YouTubeRef(val videoId: String, val title: String = "")

/** Un tramo de la canción con nombre propio, para hacer tomas y videos cortos. */
@Serializable
data class Fragment(val id: String, val name: String, val inMs: Long, val outMs: Long)

@Serializable
data class Song(
    val id: String,
    val version: Int = 2,
    val title: String,
    val subtitle: String = "",
    val sampleRate: Int = 48000,
    val lengthFrames: Long,
    val createdAt: Long,
    val sources: List<AudioSource> = emptyList(),
    val score: Score? = null,
    val voices: List<Voice> = emptyList(),
    /** Semitonos que se corre toda la canción respecto de lo escrito. */
    val transpose: Int = 0,
    val lyrics: List<LyricLine> = emptyList(),
    val mix: MixSettings = MixSettings(),
    val layout: VideoLayout = VideoLayout(),
    val youtube: YouTubeRef? = null,
    /** id del repertorio incluido, si salió de ahí. */
    val catalogId: String? = null,
    /** BPM manual si no hay partitura (para la cuenta previa). */
    val bpm: Int? = null,
    val fragments: List<Fragment> = emptyList(),
    /** Fragmento en el que se está trabajando; null = la canción entera. */
    val focusId: String? = null,
    /**
     * Tomas finales de los tramos que NO están activos (id del fragmento, o "" para la canción entera →
     * voz → toma). Las del tramo activo están en Voice.finalTakeId, así el resto de la app no se entera.
     * Se cambia de tramo solo con Songs.focus.
     */
    val stash: Map<String, Map<String, String>> = emptyMap(),
) {
    val focus: Fragment? get() = fragments.firstOrNull { it.id == focusId }
    val durationMs: Long get() = lengthFrames * 1000 / sampleRate
    fun voice(id: String?) = voices.firstOrNull { it.id == id }
    fun partOf(v: Voice) = score?.part(v.partId)
    fun transposeOf(v: Voice) = transpose + 12 * v.octaveShift
    fun msToFrame(ms: Long): Long = ms * sampleRate / 1000
    fun frameToMs(f: Long): Long = f * 1000 / sampleRate
    val readyCount get() = voices.count { it.finalTake != null }

    /** Voces en el orden del video. */
    fun videoOrder(): List<Voice> {
        val byId = voices.associateBy { it.id }
        val first = layout.order.mapNotNull { byId[it] }
        return first + voices.filter { v -> first.none { it.id == v.id } }
    }
}

/** Rango vocal medido (alturas MIDI). comfort* = zona cómoda. */
@Serializable
data class VocalRange(val low: Int, val high: Int, val comfortLow: Int, val comfortHigh: Int, val measuredAt: Long = 0)
