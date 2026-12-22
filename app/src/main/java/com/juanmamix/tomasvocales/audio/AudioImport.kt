package com.juanmamix.tomasvocales.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

object AudioImport {
    /** Decodifica cualquier audio a PCM estéreo 16 bit a [sampleRate] (remuestreo de calidad). Devuelve frames. */
    fun toPcm(src: File, dst: File, sampleRate: Int, progress: (Float) -> Unit = {}): Long {
        val tmp = File(dst.path + ".tmp")
        try {
            val frames = decode(src, tmp, sampleRate, progress)
            if (frames == 0L) error("El archivo no tiene audio que se pueda leer")
            check(tmp.renameTo(dst)) { "No se pudo guardar el audio importado" }
            progress(1f)
            return frames
        } finally { tmp.delete() }
    }

    private fun open(src: File): Pair<MediaExtractor, Int> {
        val ex = MediaExtractor()
        try { ex.setDataSource(src.absolutePath) } catch (e: Exception) {
            ex.release()
            throw IllegalArgumentException("El teléfono no reconoce este formato de audio", e)
        }
        val t = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        if (t == null) { ex.release(); throw IllegalArgumentException("El archivo no tiene audio") }
        return ex to t
    }

    private fun decode(src: File, dst: File, outRate: Int, progress: (Float) -> Unit): Long {
        val (ex, track) = open(src)
        var codec: MediaCodec? = null
        try {
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var enc = AudioFormat.ENCODING_PCM_16BIT
            var rs: SincResampler? = null
            var inFrames = 0L
            var buf = FloatArray(0)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            PcmWriter(dst).use { w ->
                val emit: (FloatArray, Int) -> Unit = { b, n -> w.write(b, n * 2) }
                while (true) {
                    if (!inputDone) {
                        val i = c.dequeueInputBuffer(5_000)
                        if (i >= 0) {
                            val n = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                            if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                            else {
                                c.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                                if (durationUs > 0) progress((ex.sampleTime.toFloat() / durationUs).coerceIn(0f, 0.99f))
                                ex.advance()
                            }
                        }
                    }
                    val o = c.dequeueOutputBuffer(info, 5_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = c.outputFormat
                        val r2 = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (r2 != rate && rs != null) error("El archivo cambia de frecuencia a mitad de camino")
                        rate = r2
                        ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        enc = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                        continue
                    }
                    if (o < 0) { if (inputDone && ++idle > 400) break; continue }
                    idle = 0
                    if (info.size > 0) {
                        val b = c.getOutputBuffer(o)!!
                        b.position(info.offset); b.limit(info.offset + info.size)
                        val n = info.size / (bytesPer(enc) * ch)
                        if (buf.size < n * 2) buf = FloatArray(n * 2)
                        downmix(b.slice().order(ByteOrder.nativeOrder()), enc, ch, n, buf)
                        val r = rs ?: SincResampler(rate.toDouble() / outRate, 2).also { rs = it }
                        r.process(buf, n, emit)
                        inFrames += n
                    }
                    val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    c.releaseOutputBuffer(o, false)
                    if (end) break
                }
                rs?.flush(inFrames * outRate / rate, emit)
                return w.samples / 2
            }
        } catch (e: MediaCodec.CodecException) {
            throw IllegalArgumentException("No se pudo decodificar el audio", e)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }

    private const val PCM_24 = 21
    private const val PCM_32 = 22
    private fun bytesPer(enc: Int) = when (enc) { AudioFormat.ENCODING_PCM_FLOAT, PCM_32 -> 4; PCM_24 -> 3; AudioFormat.ENCODING_PCM_8BIT -> 1; else -> 2 }

    /** A estéreo float. 5.1: el centro y los traseros entran a -3 dB. */
    internal fun downmix(b: ByteBuffer, enc: Int, ch: Int, n: Int, out: FloatArray) {
        fun s(i: Int): Float = when (enc) {
            AudioFormat.ENCODING_PCM_FLOAT -> b.getFloat(i * 4)
            PCM_32 -> b.getInt(i * 4) / 2147483648f
            PCM_24 -> ((b.get(i * 3 + 2).toInt() shl 16) or ((b.get(i * 3 + 1).toInt() and 0xff) shl 8) or (b.get(i * 3).toInt() and 0xff)) / 8388608f
            AudioFormat.ENCODING_PCM_8BIT -> ((b.get(i).toInt() and 0xff) - 128) / 128f
            else -> b.getShort(i * 2) / 32768f
        }
        for (f in 0 until n) {
            val k = f * ch
            val l = s(k)
            val r = if (ch > 1) s(k + 1) else l
            if (ch < 6) { out[2 * f] = l; out[2 * f + 1] = r } else {
                val c = s(k + 2) * 0.7071f
                out[2 * f] = (l + c + s(k + 4) * 0.7071f) * 0.5f; out[2 * f + 1] = (r + c + s(k + 5) * 0.7071f) * 0.5f
            }
        }
    }

    /** Frecuencia nativa del archivo (44100/48000; otras → 48000). */
    fun nativeRate(src: File): Int {
        val (ex, t) = open(src)
        try {
            return if (ex.getTrackFormat(t).getInteger(MediaFormat.KEY_SAMPLE_RATE) == 44100) 44100 else 48000
        } finally { ex.release() }
    }

    /** Cambia la altura sin cambiar la duración (±12 semitonos), para transponer bases de audio. */
    fun pitchShift(src: File, channels: Int, sampleRate: Int, semitones: Int, dst: File, progress: (Float) -> Unit = {}) =
        PitchShifter.run(src, channels, semitones.coerceIn(-12, 12), dst, progress)
}
