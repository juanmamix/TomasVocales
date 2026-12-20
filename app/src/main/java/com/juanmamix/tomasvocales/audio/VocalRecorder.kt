package com.juanmamix.tomasvocales.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Graba el micrófono a un archivo PCM 16 bit mono con AudioRecord y registra
 * la relación "frame capturado ↔ reloj monotónico".
 *
 * Los [listeners] reciben cada bloque crudo en el hilo de grabación: hoy los usa el vúmetro;
 * después los va a usar el detector de afinación en vivo.
 */
class VocalRecorder(context: Context, val sampleRate: Int, private val outFile: File) {

    fun interface PcmListener {
        fun onPcm(samples: ShortArray, count: Int)
    }

    val listeners = CopyOnWriteArrayList<PcmListener>()

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    @Volatile private var running = false
    private var record: AudioRecord? = null
    private var worker: Thread? = null
    @Volatile var framesRead = 0L; private set
    @Volatile private var startNanos = 0L
    private val tsLock = Any()
    private var tsFrame = -1L
    private var tsNanos = 0L

    @SuppressLint("MissingPermission")
    fun start() {
        val unprocessed = audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val src = if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder()
            .setAudioSource(src)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf * 4, sampleRate)) // ~0.5 s
            .build()
        check(r.state == AudioRecord.STATE_INITIALIZED) { "No se pudo abrir el micrófono" }
        record = r
        running = true
        startNanos = System.nanoTime()
        r.startRecording()
        worker = thread(name = "vocal-recorder", priority = Thread.MAX_PRIORITY) {
            val chunk = sampleRate / 100 * 2 // 20 ms
            val buf = ShortArray(chunk)
            val bytes = ByteBuffer.allocate(chunk * 2).order(ByteOrder.LITTLE_ENDIAN)
            val ts = AudioTimestamp()
            BufferedOutputStream(FileOutputStream(outFile), 128 * 1024).use { out ->
                while (running) {
                    val n = r.read(buf, 0, chunk)
                    if (n < 0) break
                    if (n == 0) continue
                    bytes.clear()
                    bytes.asShortBuffer().put(buf, 0, n)
                    out.write(bytes.array(), 0, n * 2)
                    framesRead += n
                    if (r.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS && ts.framePosition > 0) {
                        synchronized(tsLock) { tsFrame = ts.framePosition; tsNanos = ts.nanoTime }
                    }
                    for (l in listeners) l.onPcm(buf, n)
                }
            }
        }
    }

    /** Instante (System.nanoTime) en que el micrófono capturó el frame [frame]. */
    fun captureNanos(frame: Long): Double = synchronized(tsLock) {
        if (tsFrame >= 0) tsNanos + (frame - tsFrame) * 1e9 / sampleRate
        else startNanos + frame * 1e9 / sampleRate
    }

    val hasTimestamp: Boolean get() = synchronized(tsLock) { tsFrame >= 0 }

    /** Detiene la grabación. Devuelve la cantidad de frames grabados. */
    fun stop(): Long {
        running = false
        runCatching { record?.stop() }
        worker?.join(2000)
        record?.release()
        record = null
        return framesRead
    }
}
