package com.juanmamix.tomasvocales.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.SystemClock
import kotlin.concurrent.thread

/**
 * Reproduce una [PcmSource] estéreo con AudioTrack y registra la relación
 * "frame que está sonando ↔ reloj monotónico", que es lo que permite ubicar cada toma
 * respecto de la guía con precisión de milisegundos.
 */
class PcmPlayer(private val source: PcmSource) {

    val sampleRate = source.sampleRate
    @Volatile private var running = false
    @Volatile var framesWritten = 0L; private set
    private var track: AudioTrack? = null
    private var worker: Thread? = null

    @Volatile private var playStartNanos = 0L
    private val tsLock = Any()
    private var tsFrame = -1L
    private var tsNanos = 0L

    /** Se llama (en un hilo de fondo) cuando terminó de sonar toda la fuente. */
    var onEnd: (() -> Unit)? = null

    fun start() {
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf * 2, sampleRate * 4 / 5))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        running = true
        worker = thread(name = "pcm-player", priority = Thread.MAX_PRIORITY) {
            val chunk = 1024
            val buf = ShortArray(chunk * 2)
            val ts = AudioTimestamp()
            var completed = false
            try {
                t.play()
                playStartNanos = System.nanoTime()
                while (running) {
                    val n = source.read(buf, chunk)
                    if (n <= 0) { completed = true; break }
                    var off = 0
                    while (off < n * 2 && running) {
                        val w = t.write(buf, off, n * 2 - off)
                        if (w < 0) { running = false; break }
                        off += w
                    }
                    framesWritten += n
                    pollTimestamp(t, ts)
                }
                // Esperar a que termine de sonar lo que quedó en el buffer.
                while (running && completed && t.playbackHeadPosition.toLong() < framesWritten) {
                    SystemClock.sleep(20)
                    pollTimestamp(t, ts)
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { t.stop() }
                t.release()
                runCatching { source.close() }
                if (completed && running) onEnd?.invoke()
                running = false
            }
        }
    }

    private fun pollTimestamp(t: AudioTrack, ts: AudioTimestamp) {
        if (t.getTimestamp(ts) && ts.framePosition > 0) {
            synchronized(tsLock) { tsFrame = ts.framePosition; tsNanos = ts.nanoTime }
        }
    }

    /** Frame de la fuente que sale por el parlante/auricular en el instante [nanos] (System.nanoTime). */
    fun frameAt(nanos: Long): Double = synchronized(tsLock) {
        if (tsFrame >= 0) tsFrame + (nanos - tsNanos) * sampleRate / 1e9
        else (nanos - playStartNanos) * sampleRate / 1e9
    }

    val hasTimestamp: Boolean get() = synchronized(tsLock) { tsFrame >= 0 }

    /** Posición aproximada actual en ms (para mostrar). */
    fun positionMs(): Long {
        if (playStartNanos == 0L) return 0
        return (frameAt(System.nanoTime()) * 1000 / sampleRate).toLong().coerceAtLeast(0)
    }

    val isRunning get() = running

    fun stop() {
        running = false
        runCatching { track?.pause(); track?.flush() }
        worker?.join(1500)
    }
}
