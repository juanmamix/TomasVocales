package com.juanmamix.tomasvocales.video

import android.content.Context
import android.media.MediaCodec
import android.media.MediaMuxer
import android.opengl.GLES20
import com.juanmamix.tomasvocales.audio.MixTrack
import com.juanmamix.tomasvocales.audio.PcmSource
import com.juanmamix.tomasvocales.audio.Transport
import com.juanmamix.tomasvocales.audio.TransportState
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Take
import com.juanmamix.tomasvocales.data.VideoLayout
import com.juanmamix.tomasvocales.data.Voice
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Tomas de mentira con contenido legible por la máquina: una "F" (asimétrica), un contador binario y un destello. */
object Synthetic {
    const val SR = 48000
    /** Momento de la canción (ms) en que todas las tomas destellan y suena el click. */
    const val FLASH_MS = 1200.0
    val COLORS = intArrayOf(0xA03028, 0x907010, 0x208050, 0x4030A0, 0x803090, 0x704050, 0x505090, 0x207070, 0xA06020, 0x205090)

    class Spec(val rotation: Int, val offsetMs: Double, val color: Int, val frames: Int, val w: Int = 1280, val h: Int = 720)

    /** Rectángulo en coordenadas del video visto derecho (0..1, y hacia abajo). */
    private fun rect(s: Spec, l: Float, t: Float, r: Float, b: Float, rgb: Int) {
        fun src(x: Float, y: Float) = when (s.rotation) { 90 -> y to 1 - x; 180 -> 1 - x to 1 - y; 270 -> 1 - y to x; else -> x to y }
        val (x0, y0) = src(l, t); val (x1, y1) = src(r, b)
        val x = minOf(x0, x1) * s.w; val w = abs(x1 - x0) * s.w
        val y = minOf(y0, y1) * s.h; val h = abs(y1 - y0) * s.h
        GLES20.glScissor(x.toInt(), (s.h - y - h).toInt(), w.toInt(), h.toInt())
        GLES20.glClearColor((rgb shr 16 and 255) / 255f, (rgb shr 8 and 255) / 255f, (rgb and 255) / 255f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }

    private fun paint(s: Spec, i: Int) {
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        val songMs = i * 1000.0 / 30 + s.offsetMs
        val flash = songMs > FLASH_MS - 16.7 && songMs < FLASH_MS + 3 * 33.4 - 16.7
        rect(s, 0f, 0f, 1f, 1f, if (flash) 0xFFFFFF else s.color)
        // F
        val ink = if (flash) 0x000000 else 0xF0F0F0
        rect(s, 0.25f, 0.36f, 0.35f, 0.56f, ink)
        rect(s, 0.25f, 0.36f, 0.75f, 0.40f, ink)
        rect(s, 0.25f, 0.45f, 0.60f, 0.48f, ink)
        // Contador de 8 bits, el más significativo a la izquierda, sobre fondo negro.
        rect(s, 0.08f, 0.58f, 0.92f, 0.65f, 0x000000)
        for (b in 0 until 8) if (i shr (7 - b) and 1 == 1) rect(s, 0.10f + b * 0.1f, 0.59f, 0.18f + b * 0.1f, 0.64f, 0xFFFFFF)
    }

    fun video(out: File, s: Spec) {
        val spec = EncoderSpec.choose(listOf(s.w to s.h)) { _, _ -> 3_000_000 }
        val enc = MediaCodec.createByCodecName(spec.codec)
        enc.configure(spec.format(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input = enc.createInputSurface()
        enc.start()
        val egl = EglCore(); egl.attach(input)
        val mux = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        mux.setOrientationHint(s.rotation)
        val info = MediaCodec.BufferInfo()
        var track = -1
        fun drain(end: Boolean) {
            while (true) {
                val o = enc.dequeueOutputBuffer(info, if (end) 20_000 else 0)
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) { if (end) continue else return }
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = mux.addTrack(enc.outputFormat); mux.start(); continue }
                if (o < 0) continue
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) mux.writeSampleData(track, enc.getOutputBuffer(o)!!, info)
                enc.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        }
        for (i in 0 until s.frames) {
            drain(false); paint(s, i)
            egl.setPresentationTime(i * 1_000_000_000L / 30); egl.swapBuffers()
        }
        enc.signalEndOfInputStream(); drain(true)
        egl.close(); enc.stop(); enc.release(); input.release(); mux.stop(); mux.release()
    }

    /**
     * Canción de [seconds] con [n] voces de distinta orientación, desfase y recorte.
     * Los videos se generan una sola vez y se reutilizan entre tests (el emulador es lento).
     */
    fun song(context: Context, n: Int, seconds: Double, layout: VideoLayout, w: Int = 1280, h: Int = 720,
             change: (Int, Take) -> Take = { _, t -> t }): Pair<SongRepository, Song> {
        // El decodificador "de hardware" del emulador se traba; que la caída al de Android funcione se ve en decodificadorTrabado().
        VideoTrackDecoder.distrustHardware = true
        val repo = SongRepository(File(context.filesDir, "sintetico"))
        val id = "s$n-${(seconds * 10).toInt()}-$w"
        val voices = List(n) { i ->
            val latency = 30.0 + 17 * i
            val start = -60.0 + 41.3 * i // desfases que no caen en múltiplos de un cuadro
            val t = change(i, Take(
                id = "t$i", number = 1, createdAt = 0, audioStartFrame = 0, videoStartMs = start + latency + CAMERA_MS,
                latencyMs = latency, vocalFrames = (seconds * SR).toLong() + SR,
            ))
            val f = repo.takeVideo(id, t.id)
            if (t.hasVideo && !f.exists()) {
                val rot = intArrayOf(270, 90, 0, 180)[i % 4]
                val frames = ((seconds + 0.5) * 30).toInt()
                val made = File(context.filesDir, "molde-$i-$w-$frames.mp4")
                if (!made.exists()) {
                    val tmp = File(made.path + ".tmp")
                    // El encoder del emulador no acepta más de 1088 de alto.
                    video(tmp, if (rot % 180 == 90) Spec(rot, start, COLORS[i % 10], frames, w, h)
                        else if (w > 1080) Spec(rot, start, COLORS[i % 10], frames, 608, 1080) else Spec(rot, start, COLORS[i % 10], frames, h, w))
                    tmp.renameTo(made)
                }
                made.copyTo(f)
            }
            Voice("v$i", "Voz ${i + 1}", listOf("S", "M", "A", "T", "Br", "B", "Bj", "C", "D")[i % 9], i, takes = listOf(t), finalTakeId = t.id)
        }
        val s = Song(id = id, title = "Noche de paz", subtitle = "Franz Xaver Gruber", sampleRate = SR,
            lengthFrames = (seconds * SR).toLong(), createdAt = 0, voices = voices, layout = layout)
        return repo to repo.create(s)
    }

    const val CAMERA_MS = 60.0

    /** Mezcla de mentira: un tono muy bajo y un golpe de 1 kHz de 20 ms que arranca en FLASH_MS. */
    fun click(from: Long, to: Long) = object : PcmSource {
        override val sampleRate = SR
        var at = from
        override fun read(dst: ShortArray, frames: Int): Int {
            val n = minOf(frames.toLong(), to - at).toInt()
            for (i in 0 until n) {
                val k = at + i - (FLASH_MS * SR / 1000).toLong()
                val v = if (k in 0 until SR / 50) (sin(2 * PI * 1000 * k / SR) * 24000).toInt() else 0
                dst[2 * i] = v.toShort(); dst[2 * i + 1] = v.toShort()
            }
            at += n
            return n
        }
    }

    class FakeTransport(length: Long) : Transport {
        override val sampleRate = SR
        override val tracks = emptyList<MixTrack>()
        override val state = MutableStateFlow(TransportState(lengthFrames = length))
        @Volatile private var base = 0L
        @Volatile private var since = 0L
        /** Velocidad de reproducción: el emulador no llega a tiempo real. */
        var speed = 1.0
        override fun positionFrames() = if (!state.value.playing) base else base + ((System.nanoTime() - since) * speed * SR / 1e9).toLong()
        override fun play() { since = System.nanoTime(); state.value = state.value.copy(playing = true) }
        override fun pause() { base = positionFrames(); state.value = state.value.copy(playing = false) }
        override fun seek(frame: Long) { base = frame; since = System.nanoTime() }
        override fun setLoop(from: Long?, to: Long?) = Unit
        override fun setReverb(wet: Float, size: Float) = Unit
        override fun release() = Unit
    }
}
