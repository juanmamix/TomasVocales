package com.juanmamix.tomasvocales.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodifica cualquier audio que entienda Android (mp3, m4a, wav, ogg, flac...) a PCM 16 bit
 * estéreo. Si la frecuencia no es 44.1 o 48 kHz se remuestrea a 48 kHz, así el micrófono
 * graba siempre a la misma frecuencia que la guía y no hace falta remuestrear después.
 */
object GuideDecoder {

    class Result(val sampleRate: Int, val frames: Long)

    fun decode(src: File, dst: File, onProgress: (Float) -> Unit = {}): Result {
        val ex = MediaExtractor()
        ex.setDataSource(src.absolutePath)
        val track = (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: run { ex.release(); error("El archivo no tiene audio") }
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        val durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        var inRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var inCh = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var isFloat = false
        val outRate = if (inRate == 44100 || inRate == 48000) inRate else 48000

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(fmt, null, null, 0)
        codec.start()
        var resampler = LinearResampler(inRate, outRate)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var frames = 0L
        val outBytes = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
        var left = FloatArray(0)
        var right = FloatArray(0)

        BufferedOutputStream(FileOutputStream(dst), 256 * 1024).use { out ->
            val emit: (Float, Float) -> Unit = { l, r ->
                if (outBytes.remaining() < 4) {
                    out.write(outBytes.array(), 0, outBytes.position()); outBytes.clear()
                }
                outBytes.putShort(toShort(l)); outBytes.putShort(toShort(r))
                frames++
            }
            try {
                while (!outputDone) {
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val buf = codec.getInputBuffer(i)!!
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                                if (durationUs > 0) onProgress((ex.sampleTime.toFloat() / durationUs).coerceIn(0f, 1f))
                                ex.advance()
                            }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val of = codec.outputFormat
                        inRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        inCh = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        resampler = LinearResampler(inRate, outRate)
                    } else if (o >= 0) {
                        val buf = codec.getOutputBuffer(o)!!
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        val b = buf.slice().order(ByteOrder.nativeOrder())
                        val bytesPerSample = if (isFloat) 4 else 2
                        val n = info.size / (bytesPerSample * inCh)
                        if (left.size < n) { left = FloatArray(n); right = FloatArray(n) }
                        for (f in 0 until n) {
                            val base = f * inCh
                            val l = sample(b, base, isFloat)
                            val r = if (inCh > 1) sample(b, base + 1, isFloat) else l
                            left[f] = l; right[f] = r
                        }
                        resampler.process(left, right, n, emit)
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
                out.write(outBytes.array(), 0, outBytes.position())
            } finally {
                runCatching { codec.stop() }
                codec.release()
                ex.release()
            }
        }
        if (frames == 0L) error("No se pudo decodificar el audio")
        onProgress(1f)
        return Result(outRate, frames)
    }

    private fun sample(b: ByteBuffer, index: Int, isFloat: Boolean): Float =
        if (isFloat) b.getFloat(index * 4) else b.getShort(index * 2) / 32768f

    fun toShort(v: Float): Short = (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
}

/** Remuestreo lineal simple en streaming (suficiente para una guía de referencia). */
class LinearResampler(inRate: Int, outRate: Int) {
    private val passthrough = inRate == outRate
    private val step = inRate.toDouble() / outRate
    private var pos = 0.0
    private var prevL = 0f
    private var prevR = 0f

    fun process(l: FloatArray, r: FloatArray, n: Int, emit: (Float, Float) -> Unit) {
        if (n <= 0) return
        if (passthrough) {
            for (i in 0 until n) emit(l[i], r[i]); return
        }
        // Índice -1 = último frame del bloque anterior.
        while (pos < n - 1) {
            val i = Math.floor(pos).toInt()
            val frac = (pos - i).toFloat()
            val al = if (i < 0) prevL else l[i]
            val ar = if (i < 0) prevR else r[i]
            emit(al + (l[i + 1] - al) * frac, ar + (r[i + 1] - ar) * frac)
            pos += step
        }
        pos -= n
        prevL = l[n - 1]; prevR = r[n - 1]
    }
}
