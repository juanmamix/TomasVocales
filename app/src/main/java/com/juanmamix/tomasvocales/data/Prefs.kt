package com.juanmamix.tomasvocales.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** Ajustes del teléfono y de la persona. La latencia se guarda POR SALIDA de audio. */
@Serializable
data class Settings(
    /** clave de ruta (ver AudioRoute.key) → latencia en ms */
    val latencyByRoute: Map<String, Double> = emptyMap(),
    val cameraDelayMs: Double = 60.0,
    val range: VocalRange? = null,
    val onboarded: Boolean = false,
    val guideVolume: Float = 0.8f,
    val clickVolume: Float = 0.5f,
    val metronome: Boolean = false,
    val countInBeats: Int = 4,
)

class Prefs(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("ajustes2", Context.MODE_PRIVATE)
    private val _s = MutableStateFlow(
        p.getString("json", null)?.let { runCatching { SongRepository.json.decodeFromString<Settings>(it) }.getOrNull() } ?: Settings()
    )
    val settings: StateFlow<Settings> = _s
    val value get() = _s.value

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        _s.value = change(_s.value)
        p.edit().putString("json", SongRepository.json.encodeToString(_s.value)).apply()
    }
}
