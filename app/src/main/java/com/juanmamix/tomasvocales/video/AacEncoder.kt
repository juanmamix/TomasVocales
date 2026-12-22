package com.juanmamix.tomasvocales.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import com.juanmamix.tomasvocales.audio.PcmSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.sin

/** Audio ya codificado en memoria, listo para escribir en el MP4. */
internal class EncodedTrack(val format: MediaFormat, val samples: List<Sample>) {
    class Sample(val data: ByteArray, val ptsUs: Long)
}

/**
 * PCM estéreo → AAC-LC. Todo encoder AAC antepone un silencio (priming: ~43 ms en el de Android) que
 * los reproductores no descuentan, así que el audio quedaría atrasado respecto del video. Acá se mide
 * una vez por teléfono cuánto es, y se descartan los paquetes que sobran al principio.
 */
internal object AacEncoder {
    private const val PACKET = 1024
    private const val BITRATE = 192_000
    private val priming = ConcurrentHashMap<Int, Int>()

    /** Codifica [totalFrames] de la fuente; el frame 0 queda en el tiempo 0 de la pista. Cierra la fuente. */
    fun encode(source: PcmSource, totalFrames: Long, onProgress: (Float) -> Unit): EncodedTrack {
        try {
            val sr = source.sampleRate
            val delay = priming.getOrPut(sr) { measurePriming(sr) }
            // Se completa con silencio adelante hasta un número entero de paquetes, y esos se tiran.
            val drop = (delay + PACKET - 1) / PACKET
            val pad = drop * PACKET - delay
            val (fmt, packets) = run(sr, totalFrames + pad + drop * PACKET, onProgress) { dst, at, n ->
                var i = 0
                while (at + i < pad && i < n) { dst[2 * i] = 0; dst[2 * i + 1] = 0; i++ }
                if (i > 0) i else if (at < pad + totalFrames) source.read(dst, minOf(n.toLong(), pad + totalFrames - at).toInt()) else 0
            }
            val keep = ((totalFrames + PACKET - 1) / PACKET).toInt()
            return EncodedTrack(fmt, packets.drop(drop).take(keep).mapIndexed { i, d -> EncodedTrack.Sample(d, i * PACKET * 1_000_000L / sr) })
        } finally {
            source.close()
        }
    }

    /** Atraso (en frames) que suman el encoder y el decodificador del teléfono. */
    fun measurePriming(sr: Int): Int = try {
        val len = 2048
        val at = 6000
        // Barrido de 300 a 5000 Hz con ventana: se ubica por correlación sin ambigüedad.
        val chirp = FloatArray(len) { i ->
            val t = i / sr.toDouble(); val d = len / sr.toDouble()
            (sin(2 * PI * (300 * t + (5000 - 300) * t * t / (2 * d))) * sin(PI * i / len)).toFloat()
        }
        val total = 16 * PACKET
        val (fmt, packets) = run(sr, total.toLong(), {}) { dst, pos, n ->
            for (i in 0 until n) {
                val k = pos.toInt() + i - at
                val v = if (k in 0 until len) (chirp[k] * 16000).toInt().toShort() else 0
                dst[2 * i] = v; dst[2 * i + 1] = v
            }
            n
        }
        val pcm = decodeLeft(fmt, packets)
        var best = 0.0; var lag = -1
        for (l in 0..5000) {
            var s = 0.0
            for (i in 0 until len) { val j = at + l + i; if (j < pcm.size) s += pcm[j] * chirp[i] }
            if (s > best) { best = s; lag = l }
        }
        check(lag in 0..4999) { "retardo fuera de lo razonable" }
        Log.i("AacEncoder", "Priming medido a $sr Hz: $lag frames")
        lag
    } catch (e: Exception) {
        Log.w("AacEncoder", "No se pudo medir el priming; se usa el del encoder de Android", e)
        2048
    }

    /** [fill] (destino, frame, máximo) → frames puestos; 0 = no hay más (se completa con silencio hasta [frames]). */
    private fun run(sr: Int, frames: Long, onProgress: (Float) -> Unit, fill: (ShortArray, Long, Int) -> Int): Pair<MediaFormat, List<ByteArray>> {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, 2)
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val packets = ArrayList<ByteArray>()
        var outFormat: MediaFormat? = null
        try {
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var fed = 0L
            var sourceDone = false
            var inputDone = false
            var shorts = ShortArray(0)
            var lastOutput = SystemClock.uptimeMillis()
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        buf.clear()
                        val max = minOf(buf.capacity() / 4L, 4096L, frames - fed).toInt()
                        val pts = fed * 1_000_000L / sr
                        if (max <= 0) {
                            codec.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            if (shorts.size < max * 2) shorts = ShortArray(max * 2)
                            var n = if (sourceDone) 0 else fill(shorts, fed, max)
                            if (n <= 0) { sourceDone = true; n = max; shorts.fill(0, 0, n * 2) }
                            buf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(shorts, 0, n * 2)
                            codec.queueInputBuffer(i, 0, n * 4, pts, 0)
                            fed += n
                            onProgress((fed.toFloat() / frames).coerceIn(0f, 1f))
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, if (inputDone) 10_000 else 0)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) outFormat = codec.outputFormat
                else if (o >= 0) {
                    lastOutput = SystemClock.uptimeMillis()
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val b: ByteBuffer = codec.getOutputBuffer(o)!!
                        b.position(info.offset)
                        packets.add(ByteArray(info.size).also { b.get(it) })
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (inputDone) check(SystemClock.uptimeMillis() - lastOutput < 20_000) { "El codificador de audio se trabó" }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        return (outFormat ?: error("El codificador de audio no entregó formato")) to packets
    }

    private fun decodeLeft(fmt: MediaFormat, packets: List<ByteArray>): ShortArray {
        val sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val out = ShortArray(packets.size * PACKET + 8192)
        var n = 0
        try {
            codec.configure(fmt, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var k = 0
            var channels = 2
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (true) {
                check(SystemClock.uptimeMillis() < deadline) { "El decodificador de audio se trabó" }
                if (k <= packets.size) {
                    val i = codec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        if (k == packets.size) codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        else { codec.getInputBuffer(i)!!.apply { clear(); put(packets[k]) }; codec.queueInputBuffer(i, 0, packets[k].size, k * PACKET * 1_000_000L / sr, 0) }
                        k++
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                else if (o >= 0) {
                    val b = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                    b.position(info.offset); b.limit(info.offset + info.size)
                    val s = b.asShortBuffer()
                    var i = 0
                    while (i + channels <= s.remaining() && n < out.size) { out[n++] = s.get(i); i += channels }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
        return out.copyOf(n)
    }
}
