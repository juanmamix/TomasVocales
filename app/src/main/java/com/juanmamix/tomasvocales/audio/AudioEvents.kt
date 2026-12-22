package com.juanmamix.tomasvocales.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import com.juanmamix.tomasvocales.App
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Foco de audio + "se desenchufaron los auriculares", juntos porque la reacción es la misma: parar.
 * [onLost] se llama en el hilo principal con el motivo.
 */
internal class PlaybackGuard(context: Context, private val exclusive: Boolean, private val onLost: (Reason) -> Unit) {
    enum class Reason { FOCUS, NOISY }

    private val app = context.applicationContext
    private val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var held = false
    private val request by lazy {
        AudioFocusRequest.Builder(if (exclusive) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE else AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioOut.attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({ c -> if (c < 0 && held) onLost(Reason.FOCUS) }, AudioOut.mainHandler)
            .build()
    }
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { if (held) onLost(Reason.NOISY) }
    }

    /** false si otra app no suelta el audio (p. ej. una llamada). */
    @Synchronized
    fun acquire(): Boolean {
        if (held) return true
        if (am.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_FAILED) return false
        held = true
        // Es una emisión protegida del sistema: no hace falta exportar el receptor.
        val f = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(noisy, f, Context.RECEIVER_NOT_EXPORTED) else app.registerReceiver(noisy, f)
        return true
    }

    @Synchronized
    fun release() {
        if (!held) return
        held = false
        runCatching { app.unregisterReceiver(noisy) }
        am.abandonAudioFocusRequest(request)
    }
}

internal object Routes {
    private val BT = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26 /* BLE_HEADSET */, 27 /* BLE_SPEAKER */, 30 /* BLE_BROADCAST */, AudioDeviceInfo.TYPE_HEARING_AID)
    private val USB = setOf(AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY)
    private val WIRED = setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG)
    private val OTHER = setOf(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_DOCK, AudioDeviceInfo.TYPE_AUX_LINE)

    fun describe(type: Int, name: String): AudioRoute {
        val n = name.trim()
        fun r(kind: String, label: String, phones: Boolean, bt: Boolean) =
            AudioRoute("$kind:${n.lowercase()}", if (n.isEmpty() || n == Build.MODEL) label else "$label · $n", phones, bt)
        return when (type) {
            in BT -> r("bluetooth", "Bluetooth", type != 27 && type != 30, true)
            in USB -> r("usb", "USB", true, false)
            in WIRED -> r("cable", "Auriculares con cable", true, false)
            in OTHER -> r("externo", "Salida externa", false, false)
            else -> AudioRoute("parlante", "Parlante del teléfono", isHeadphones = false, isBluetooth = false)
        }
    }

    fun of(d: AudioDeviceInfo) = describe(d.type, d.productName?.toString().orEmpty())

    /** Orden en que Android elige la salida multimedia cuando hay varias. */
    fun pick(devices: List<AudioRoute>, types: List<Int>): AudioRoute? {
        fun rank(t: Int) = when (t) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26 -> 0
            AudioDeviceInfo.TYPE_HEARING_AID -> 1
            in WIRED -> 2
            in USB -> 3
            27, 30 -> 4
            in OTHER -> 5
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> 6
            else -> 9
        }
        return devices.indices.minByOrNull { rank(types[it]) }?.let { devices[it] }
    }

    fun current(context: Context): AudioRoute {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (Build.VERSION.SDK_INT >= 33) {
            val real = runCatching { am.getAudioDevicesForAttributes(AudioOut.attributes) }.getOrNull()?.firstOrNull()
            if (real != null) return of(real)
        }
        val all = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        return pick(all.map { of(it) }, all.map { it.type }) ?: describe(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "")
    }

    fun flow(context: Context): Flow<AudioRoute> = callbackFlow {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = update()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = update()
            fun update() {
                trySend(current(context))
                // La política de audio a veces tarda un instante en mover la salida.
                AudioOut.mainHandler.postDelayed({ trySend(current(context)) }, 400)
            }
        }
        trySend(current(context))
        am.registerAudioDeviceCallback(cb, AudioOut.mainHandler)
        awaitClose { am.unregisterAudioDeviceCallback(cb) }
    }.conflate().distinctUntilChanged()

    /** Latencia calibrada de la ruta, o null. */
    fun calibrated(route: AudioRoute): Double? = runCatching { App.prefs.value.latencyByRoute[route.key] }.getOrNull()

    /**
     * Latencia para ubicar una toma cuando la ruta no está calibrada. Las marcas de tiempo ya descuentan
     * lo que el sistema conoce; por Bluetooth suele faltar lo del códec y el auricular.
     */
    fun latencyOrDefault(route: AudioRoute): Double = calibrated(route) ?: if (route.isBluetooth) 150.0 else 0.0

    /** Demora de salida que las marcas del sistema no ven: se resta de la posición que se muestra. */
    fun displayLatencyMs(route: AudioRoute): Double = if (route.isBluetooth) latencyOrDefault(route).coerceIn(0.0, 900.0) else 0.0
}
