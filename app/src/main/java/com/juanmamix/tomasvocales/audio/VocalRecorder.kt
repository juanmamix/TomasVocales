package com.juanmamix.tomasvocales.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Micrófono a PCM 16 bit mono, con [clock] = "frame capturado ↔ reloj monotónico".
 * Con [outFile] null solo alimenta a los [listeners] (test de rango, calibración).
 */
internal class VocalRecorder(context: Context, val sampleRate: Int, private val outFile: File?) {

    /** Bloque crudo, en el hilo de grabación. [firstFrame]: índice del primer sample. */
    fun interface PcmListener { fun onPcm(samples: ShortArray, count: Int, firstFrame: Long) }

    val listeners = CopyOnWriteArrayList<PcmListener>()
    val clock = StreamClock(sampleRate)
    private val app = context.applicationContext
    private val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    @Volatile private var running = false
    private var record: AudioRecord? = null
    private var worker: Thread? = null
    @Volatile var framesRead = 0L; private set
    /** Instante aproximado de arranque, por si el equipo no da marcas de tiempo. */
    @Volatile var startNanos = 0L; private set
    /** Falló la escritura o el micrófono en plena grabación; lo ya escrito queda en el archivo. */
    @Volatile var failure: Throwable? = null; private set
    var onFailure: ((Throwable) -> Unit)? = null

    @SuppressLint("MissingPermission")
    fun start() {
        check(hasPermission(app)) { MSG_NO_MIC }
        val raw = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        // Sin procesar: ni cancelación de eco ni control automático de ganancia, que arruinan el canto.
        val sources = if (raw) listOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.VOICE_RECOGNITION)
        else listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        val r = sources.firstNotNullOfOrNull { open(it) } ?: error("No se pudo abrir el micrófono. ¿Lo está usando otra app?")
        // Nunca el micrófono del auricular Bluetooth: baja todo a calidad de llamada.
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val external = inputs.any { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
        if (!external) inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }?.let { r.preferredDevice = it }
        val out = try { outFile?.let { FileOutputStream(it) } } catch (e: Exception) { r.release(); throw e }
        record = r
        running = true
        startNanos = System.nanoTime()
        try {
            r.startRecording()
            check(r.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "El micrófono está ocupado por otra app" }
        } catch (e: Exception) {
            running = false; record = null
            r.release(); out?.close()
            throw e
        }
        worker = thread(name = "vocal-recorder", priority = Thread.MAX_PRIORITY) { loop(r, out) }
    }

    @SuppressLint("MissingPermission")
    private fun open(source: Int): AudioRecord? = runCatching {
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(sampleRate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            )
            .setBufferSizeInBytes(maxOf(min * 4, sampleRate)) // ~0,5 s: aguanta tirones del disco
            .build()
            .also { if (it.state != AudioRecord.STATE_INITIALIZED) { it.release(); error("sin inicializar") } }
    }.getOrNull()

    private fun loop(r: AudioRecord, out: FileOutputStream?) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val chunk = sampleRate / 50 // 20 ms
        val buf = ShortArray(chunk)
        // Se vuelca cada ~0,25 s: si la app muere se pierde como mucho eso.
        val bytes = ByteArray(sampleRate / 2)
        var fill = 0
        val ts = AudioTimestamp()
        try {
            while (running) {
                val n = r.read(buf, 0, chunk)
                if (n < 0) { if (running) throw IllegalStateException("El micrófono dejó de responder ($n)"); break }
                if (n == 0) continue
                val first = framesRead
                if (out != null) {
                    if (fill + n * 2 > bytes.size) { out.write(bytes, 0, fill); fill = 0 }
                    for (i in 0 until n) { val s = buf[i].toInt(); bytes[fill++] = s.toByte(); bytes[fill++] = (s shr 8).toByte() }
                }
                framesRead += n
                if (r.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS && ts.framePosition > 0 && ts.nanoTime >= startNanos) {
                    clock.add(ts.framePosition, ts.nanoTime)
                } else if (!clock.hasTimestamps) clock.addCoarse(framesRead, System.nanoTime())
                for (l in listeners) l.onPcm(buf, n, first)
            }
            if (out != null && fill > 0) { out.write(bytes, 0, fill); fill = 0 }
        } catch (e: Throwable) {
            failure = e
            running = false
        } finally {
            runCatching { out?.close() }
            failure?.let { onFailure?.invoke(it) }
        }
    }

    /** Recta de captura para sincronizar; sin marcas, usa el instante de arranque. */
    fun line(): StreamClock.Line = clock.line() ?: StreamClock.Line(startNanos, 0.0, sampleRate / 1e9, 0)

    /** Detiene. Devuelve los frames grabados. */
    fun stop(): Long {
        running = false
        // Primero dejar salir al hilo (cada lectura tarda 20 ms); cortar antes perdería el último bloque.
        worker?.join(400)
        runCatching { record?.stop() }
        worker?.join(2000)
        worker = null
        record?.release()
        record = null
        return framesRead
    }

    companion object {
        const val MSG_NO_MIC = "Falta el permiso de micrófono. Activalo en los ajustes de la app para poder grabar."
        fun hasPermission(c: Context) = c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        fun peak(samples: ShortArray, count: Int): Float {
            var m = 0
            for (i in 0 until count) { val a = kotlin.math.abs(samples[i].toInt()); if (a > m) m = a }
            return m / 32768f
        }
    }
}
