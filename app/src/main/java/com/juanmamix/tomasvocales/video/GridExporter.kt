package com.juanmamix.tomasvocales.video

import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import com.juanmamix.tomasvocales.audio.SongMix
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Arma un MP4 con todas las tomas en grilla, sincronizadas con la guía, y el audio mezclado.
 * Bloqueante y pesado: llamar en un hilo de fondo.
 */
class GridExporter(private val repo: SongRepository) {

    fun interface Progress {
        fun update(fraction: Float, label: String)
    }

    fun export(song: Song, out: File, cameraDelayMs: Double, progress: Progress) {
        val takes = song.takes.sortedBy { it.number }.filter { repo.takeVideo(song, it.id).exists() }
        require(takes.isNotEmpty()) { "No hay tomas para exportar" }

        // 1) Audio: mezcla normalizada → AAC en memoria.
        progress.update(0f, "Analizando la mezcla…")
        val voices = SongMix.voices(repo, song, song.takes)
        val gain = SongMix.normalizingGain(repo, song, voices)
        progress.update(0f, "Codificando audio…")
        val audio = AacEncoder.encode(SongMix.source(repo, song, voices, gain), song.guideFrames) {
            progress.update(it * 0.15f, "Codificando audio…")
        }

        // 2) Lienzo y grilla.
        val n = takes.size
        val cols = ceil(sqrt(n.toDouble())).toInt()
        val rows = ceil(n / cols.toDouble()).toInt()
        val (w, h) = chooseCanvas(cols, rows)
        val cells = layoutCells(n, cols, rows, w, h)

        val durationUs = song.guideFrames * 1_000_000L / song.sampleRate
        val fps = 30
        val totalFrames = (durationUs * fps / 1_000_000L).toInt().coerceAtLeast(1)

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, (w.toLong() * h * fps * 0.15).toInt().coerceIn(2_000_000, 16_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        encoder.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = encoder.createInputSurface()
        encoder.start()

        val frameThread = HandlerThread("frames").apply { start() }
        val frameHandler = Handler(frameThread.looper)
        val egl = EglCore(inputSurface)
        val renderer = GridRenderer(w, h)
        val decoders = ArrayList<VideoTrackDecoder>()
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val state = MuxState(muxer, audio)
        try {
            for (t in takes) decoders.add(VideoTrackDecoder(repo.takeVideo(song, t.id), renderer.newExternalTexture(), frameHandler))
            val offsetsUs = takes.map { (it.videoOffsetMs(cameraDelayMs) * 1000).toLong() }

            for (i in 0 until totalFrames) {
                val tUs = i * 1_000_000L / fps
                drainEncoder(encoder, state, false)
                renderer.clear()
                for (k in takes.indices) {
                    val d = decoders[k]
                    d.advanceTo(tUs - offsetsUs[k])
                    if (d.currentPtsUs >= 0) {
                        renderer.draw(d.texture, d.stMatrix, cells[k], d.displayWidth, d.displayHeight, d.rotation)
                    }
                }
                egl.setPresentationTime(tUs * 1000)
                egl.swapBuffers()
                if (i % 5 == 0) progress.update(0.15f + 0.85f * i / totalFrames, "Armando el video… ${i * 100 / totalFrames}%")
            }
            drainEncoder(encoder, state, true)
            state.writeAudioUpTo(Long.MAX_VALUE)
        } finally {
            decoders.forEach { it.release() }
            renderer.release()
            egl.release()
            runCatching { encoder.stop() }
            encoder.release()
            inputSurface.release()
            frameThread.quitSafely()
            if (state.started) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
        check(state.started) { "No se generó ningún cuadro de video" }
        progress.update(1f, "Listo")
    }

    private class MuxState(val muxer: MediaMuxer, val audio: EncodedTrack) {
        var started = false
        var videoTrack = -1
        var audioTrack = -1
        var audioIndex = 0
        private val info = MediaCodec.BufferInfo()

        fun start(videoFormat: MediaFormat) {
            videoTrack = muxer.addTrack(videoFormat)
            audioTrack = muxer.addTrack(audio.format)
            muxer.start()
            started = true
        }

        fun writeAudioUpTo(ptsUs: Long) {
            if (!started) return
            while (audioIndex < audio.samples.size && audio.samples[audioIndex].ptsUs <= ptsUs) {
                val s = audio.samples[audioIndex++]
                info.set(0, s.data.size, s.ptsUs, s.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
                muxer.writeSampleData(audioTrack, ByteBuffer.wrap(s.data), info)
            }
        }
    }

    private fun drainEncoder(encoder: MediaCodec, st: MuxState, endOfStream: Boolean) {
        if (endOfStream) encoder.signalEndOfInputStream()
        val info = MediaCodec.BufferInfo()
        var waits = 0
        while (true) {
            val idx = encoder.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || ++waits > 500) return
                }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!st.started) st.start(encoder.outputFormat)
                }
                idx >= 0 -> {
                    val buf = encoder.getOutputBuffer(idx)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && st.started) {
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        st.writeAudioUpTo(info.presentationTimeUs)
                        st.muxer.writeSampleData(st.videoTrack, buf, info)
                    }
                    encoder.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    /** Elige un tamaño de lienzo con celdas 9:16 que el codificador del teléfono soporte. */
    private fun chooseCanvas(cols: Int, rows: Int): Pair<Int, Int> {
        val aspect = (cols * 9.0) / (rows * 16.0)
        val caps = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
            .map { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities }
        var pixels = 1920.0 * 1080.0
        repeat(12) {
            var h = sqrt(pixels / aspect)
            var w = h * aspect
            val maxSide = 1920.0
            if (w > maxSide) { w = maxSide; h = w / aspect }
            if (h > maxSide) { h = maxSide; w = h * aspect }
            val wi = (w / 16).toInt() * 16
            val hi = (h / 16).toInt() * 16
            if (caps.isEmpty() || caps.any { c -> c.isSizeSupported(wi, hi) }) return Pair(wi, hi)
            pixels *= 0.75
        }
        return Pair(720, 1280)
    }

    /** Celdas que llenan el lienzo; la última fila incompleta queda centrada. */
    private fun layoutCells(n: Int, cols: Int, rows: Int, w: Int, h: Int): List<RectF> {
        val cw = w.toFloat() / cols
        val ch = h.toFloat() / rows
        return (0 until n).map { i ->
            val r = i / cols
            val c = i % cols
            val inRow = if (r == rows - 1) n - r * cols else cols
            val xOff = (cols - inRow) * cw / 2
            val left = (xOff + c * cw).roundToInt().toFloat()
            val top = (r * ch).roundToInt().toFloat()
            RectF(left, top, (left + cw).roundToInt().toFloat(), (top + ch).roundToInt().toFloat())
        }
    }
}
