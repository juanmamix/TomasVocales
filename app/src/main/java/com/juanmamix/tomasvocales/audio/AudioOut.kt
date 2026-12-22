package com.juanmamix.tomasvocales.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Salida estéreo en streaming. [render] llena un bloque y devuelve cuántos frames puso (0 = terminó).
 * Todas las llamadas ocurren en el hilo de audio. De un solo uso: para saltar se crea otra.
 */
internal class AudioOut(
    val sampleRate: Int,
    private val render: (FloatArray, Int) -> Int,
    /** Cada ~10 ms, en el hilo de audio. */
    private val onTick: () -> Unit = {},
    /** Una vez, en el hilo de audio. [completed]: sonó hasta el final; [error]: falló la salida. */
    private val onEnd: (completed: Boolean, error: Throwable?) -> Unit = { _, _ -> },
    private val onClose: () -> Unit = {},
) {
    val clock = StreamClock(sampleRate)
    @Volatile private var running = true
    @Volatile private var track: AudioTrack? = null
    @Volatile var framesWritten = 0L; private set
    /** Cortes de la salida por no llegar a tiempo (teléfono muy cargado): corren todo lo que sigue. */
    @Volatile var underruns = 0; private set

    /** Frame del stream que suena ahora. Nunca más allá de lo que se escribió. */
    fun livePosition(): Double = minOf(clock.live(System.nanoTime()), framesWritten.toDouble())
    private lateinit var worker: Thread

    fun start(): AudioOut {
        worker = thread(name = "audio-out", priority = Thread.MAX_PRIORITY) { loop() }
        return this
    }

    val routedDevice: AudioDeviceInfo? get() = runCatching { track?.routedDevice }.getOrNull()

    private fun loop() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        var completed = false
        var failure: Throwable? = null
        var t: AudioTrack? = null
        try {
            t = open(sampleRate, sampleRate * 120 / 1000)
            track = t
            val chunk = (sampleRate / 100).coerceAtLeast(64)
            val buf = FloatArray(chunk * 2)
            val pcm = ByteBuffer.allocateDirect(chunk * 4).order(ByteOrder.nativeOrder())
            val ts = AudioTimestamp()
            if (running) t.play()
            val started = System.nanoTime()
            var baseUnderruns = 0
            while (running) {
                val n = render(buf, chunk)
                if (n <= 0) { completed = true; break }
                pcm.clear()
                for (i in 0 until n * 2) pcm.putShort(toShort(buf[i]))
                pcm.flip()
                while (pcm.hasRemaining() && running) {
                    val w = t.write(pcm, pcm.remaining(), AudioTrack.WRITE_BLOCKING)
                    if (w < 0) throw IllegalStateException("La salida de audio dejó de responder ($w)")
                    if (w == 0) SystemClock.sleep(2)
                }
                framesWritten += n
                poll(t, ts, started)
                // Los del arranque (el buffer recién se está llenando) no cuentan.
                if (framesWritten < sampleRate / 2) baseUnderruns = t.underrunCount else underruns = t.underrunCount - baseUnderruns
                onTick()
            }
            // Dejar sonar lo que quedó en el buffer.
            if (running && completed) {
                val limit = SystemClock.elapsedRealtime() + 1500
                t.stop()
                while (running && SystemClock.elapsedRealtime() < limit && clock.live(System.nanoTime()) < framesWritten) {
                    SystemClock.sleep(10)
                    onTick()
                }
            }
        } catch (e: Throwable) {
            if (running) failure = e
        } finally {
            val natural = running
            running = false
            track = null
            runCatching { t?.pause(); t?.flush() }
            runCatching { t?.release() }
            runCatching { onClose() }
            if (natural) onEnd(completed && failure == null, failure)
        }
    }

    private fun poll(t: AudioTrack, ts: AudioTimestamp, started: Long) {
        if (t.getTimestamp(ts) && ts.framePosition in 1..framesWritten && ts.nanoTime >= started) {
            clock.add(ts.framePosition, ts.nanoTime)
        } else if (!clock.hasTimestamps && System.nanoTime() - started > 500_000_000L) {
            val head = t.playbackHeadPosition.toLong() and 0xffffffffL
            if (head > 0) clock.addCoarse(head, System.nanoTime())
        }
    }

    /** Corta ya mismo, sin esperar al hilo. No llama a onEnd. */
    fun stop() {
        running = false
        runCatching { track?.pause() }
    }

    fun join(ms: Long = 1500) { if (Thread.currentThread() !== worker) worker.join(ms) }

    companion object {
        val attributes: AudioAttributes by lazy {
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        }
        val mainHandler by lazy { Handler(Looper.getMainLooper()) }

        fun open(sampleRate: Int, bufferFrames: Int, mode: Int = AudioTrack.MODE_STREAM): AudioTrack {
            val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(sampleRate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
                )
                .setBufferSizeInBytes(if (mode == AudioTrack.MODE_STATIC) bufferFrames * 4 else maxOf(min * 2, bufferFrames * 4))
                .setTransferMode(mode)
                .build()
            return t
        }
    }
}
