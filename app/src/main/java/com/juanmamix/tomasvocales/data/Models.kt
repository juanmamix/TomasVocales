package com.juanmamix.tomasvocales.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Una toma: video de la cámara frontal (sin audio) + voz en PCM mono 16 bit,
 * con la información para ubicarlas en la línea de tiempo de la pista guía.
 *
 * Los desfasajes se guardan "crudos" (sin compensar) y la compensación se aplica al usar la toma,
 * así un ajuste posterior (ajuste fino por toma, retardo de cámara) no obliga a regrabar.
 */
data class Take(
    val id: String,
    var number: Int,
    val createdAt: Long,
    /** Frame de la guía que estaba sonando cuando se capturó el primer frame de la voz (sin compensar latencia). */
    var audioStartFrame: Long,
    /** Posición de la guía (ms) cuando arrancó el video, estimada (sin compensar latencia). */
    var videoStartMs: Double,
    /** Latencia compensada en esta toma (ms): la calibración vigente al grabarla. */
    var latencyMs: Double,
    /** Ajuste fino manual (ms, positivo = la toma se adelanta). Para la futura pantalla de mezcla. */
    var nudgeMs: Double = 0.0,
    /** Largo de la voz grabada, en frames. */
    var vocalFrames: Long = 0,
) {
    /** Frame de la guía en el que debe sonar el primer frame de la voz. Puede ser negativo. */
    fun audioOffsetFrames(sampleRate: Int): Long =
        audioStartFrame - Math.round((latencyMs + nudgeMs) * sampleRate / 1000.0)

    /** Momento de la guía (ms) en el que debe verse el primer cuadro del video. */
    fun videoOffsetMs(cameraDelayMs: Double): Double = videoStartMs - latencyMs - nudgeMs - cameraDelayMs

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("number", number)
        .put("createdAt", createdAt)
        .put("audioStartFrame", audioStartFrame)
        .put("videoStartMs", videoStartMs)
        .put("latencyMs", latencyMs)
        .put("nudgeMs", nudgeMs)
        .put("vocalFrames", vocalFrames)

    companion object {
        fun fromJson(o: JSONObject) = Take(
            id = o.getString("id"),
            number = o.getInt("number"),
            createdAt = o.optLong("createdAt"),
            audioStartFrame = o.optLong("audioStartFrame"),
            videoStartMs = o.optDouble("videoStartMs", 0.0),
            latencyMs = o.optDouble("latencyMs", 0.0),
            nudgeMs = o.optDouble("nudgeMs", 0.0),
            vocalFrames = o.optLong("vocalFrames"),
        )
    }
}

/**
 * Ajustes de mezcla. Hoy se usan los volúmenes (con valores por defecto);
 * la futura pantalla de mezcla va a editar esto mismo (volumen/mute por toma, reverb).
 */
data class MixSettings(
    var guideGain: Float = 0.7f,
    /** Nivelar automáticamente cada voz antes de aplicar su volumen. */
    var autoLevel: Boolean = true,
    val takeGain: MutableMap<String, Float> = mutableMapOf(),
    val takeMuted: MutableSet<String> = mutableSetOf(),
    /** Reverb sobre el bus de voces: 0 = apagada. Reservado para la próxima versión. */
    var reverbMix: Float = 0f,
    var reverbRoomSize: Float = 0.5f,
) {
    fun gainOf(takeId: String) = takeGain[takeId] ?: 1f
    fun isMuted(takeId: String) = takeId in takeMuted

    fun toJson(): JSONObject {
        val gains = JSONObject()
        takeGain.forEach { (k, v) -> gains.put(k, v.toDouble()) }
        return JSONObject()
            .put("guideGain", guideGain.toDouble())
            .put("autoLevel", autoLevel)
            .put("takeGain", gains)
            .put("takeMuted", JSONArray(takeMuted.toList()))
            .put("reverbMix", reverbMix.toDouble())
            .put("reverbRoomSize", reverbRoomSize.toDouble())
    }

    companion object {
        fun fromJson(o: JSONObject?): MixSettings {
            if (o == null) return MixSettings()
            val m = MixSettings(
                guideGain = o.optDouble("guideGain", 0.7).toFloat(),
                autoLevel = o.optBoolean("autoLevel", true),
                reverbMix = o.optDouble("reverbMix", 0.0).toFloat(),
                reverbRoomSize = o.optDouble("reverbRoomSize", 0.5).toFloat(),
            )
            o.optJSONObject("takeGain")?.let { g ->
                g.keys().forEach { k -> m.takeGain[k] = g.getDouble(k).toFloat() }
            }
            o.optJSONArray("takeMuted")?.let { a ->
                for (i in 0 until a.length()) m.takeMuted.add(a.getString(i))
            }
            return m
        }
    }
}

/**
 * Una canción: la pista guía (decodificada a PCM estéreo 16 bit) y sus tomas.
 */
data class Song(
    val id: String,
    var name: String,
    /** Nombre del archivo original de la guía, para mostrar. */
    var guideName: String,
    var sampleRate: Int,
    var guideFrames: Long,
    val createdAt: Long,
    val takes: MutableList<Take> = mutableListOf(),
    var mix: MixSettings = MixSettings(),
    /** Archivo MIDI de guía (melodía) dentro de la carpeta de la canción. Reservado para el piano roll. */
    var midiFile: String? = null,
) {
    val durationMs: Long get() = if (sampleRate > 0) guideFrames * 1000 / sampleRate else 0

    fun nextTakeNumber() = (takes.maxOfOrNull { it.number } ?: 0) + 1

    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("id", id)
        .put("name", name)
        .put("guideName", guideName)
        .put("sampleRate", sampleRate)
        .put("guideFrames", guideFrames)
        .put("createdAt", createdAt)
        .put("takes", JSONArray().also { a -> takes.forEach { a.put(it.toJson()) } })
        .put("mix", mix.toJson())
        .put("midiFile", midiFile ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): Song {
            val s = Song(
                id = o.getString("id"),
                name = o.optString("name", "Canción"),
                guideName = o.optString("guideName", ""),
                sampleRate = o.optInt("sampleRate", 48000),
                guideFrames = o.optLong("guideFrames"),
                createdAt = o.optLong("createdAt"),
                mix = MixSettings.fromJson(o.optJSONObject("mix")),
                midiFile = if (o.isNull("midiFile")) null else o.optString("midiFile"),
            )
            o.optJSONArray("takes")?.let { a ->
                for (i in 0 until a.length()) s.takes.add(Take.fromJson(a.getJSONObject(i)))
            }
            s.takes.sortBy { it.number }
            return s
        }
    }
}
