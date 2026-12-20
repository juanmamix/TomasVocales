package com.juanmamix.tomasvocales.data

import android.content.Context

/** Ajustes globales del teléfono (no de cada canción). */
class Prefs(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("ajustes", Context.MODE_PRIVATE)

    /** Latencia medida con la prueba de aplauso (ms). Depende del teléfono y de los auriculares. */
    var latencyMs: Double
        get() = p.getFloat("latencyMs", 0f).toDouble()
        set(v) = p.edit().putFloat("latencyMs", v.toFloat()).apply()

    var latencyCalibrated: Boolean
        get() = p.getBoolean("latencyCalibrated", false)
        set(v) = p.edit().putBoolean("latencyCalibrated", v).apply()

    /** Demora de la cámara respecto del audio (ms): adelanta el video en el export. */
    var cameraDelayMs: Double
        get() = p.getFloat("cameraDelayMs", 0f).toDouble()
        set(v) = p.edit().putFloat("cameraDelayMs", v.toFloat()).apply()
}
