package com.juanmamix.tomasvocales.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import com.juanmamix.tomasvocales.audio.PcmSource
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Audio ya codificado en memoria, listo para escribir en el MP4. */
class EncodedTrack(val format: MediaFormat, val samples: List<Sample>) {
    class Sample(val data: ByteArray, val ptsUs: Long, val flags: Int)
}

object AacEncoder {
    /** Codifica toda la fuente (estéreo 16 bit) a AAC. */
    fun encode(source: PcmSource, totalFrames: Long, onProgress: (Float) -> Unit): EncodedTrack {
        val sr = source.sampleRate
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, 2)
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val info = MediaCodec.BufferInfo()
        val samples = ArrayList<EncodedTrack.Sample>()
        var outFormat: MediaFormat? = null
        var framesIn = 0L
        var inputDone = false
        var shorts = ShortArray(0)
        try {
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        buf.clear()
                        val maxFrames = minOf(buf.capacity() / 4, 4096)
                        if (shorts.size < maxFrames * 2) shorts = ShortArray(maxFrames * 2)
                        val n = source.read(shorts, maxFrames)
                        val pts = framesIn * 1_000_000L / sr
                        if (n <= 0) {
                            codec.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            buf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(shorts, 0, n * 2)
                            codec.queueInputBuffer(i, 0, n * 4, pts, 0)
                            framesIn += n
                            if (totalFrames > 0) onProgress((framesIn.toFloat() / totalFrames).coerceIn(0f, 1f))
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outFormat = codec.outputFormat
                } else if (o >= 0) {
                    val buf: ByteBuffer = codec.getOutputBuffer(o)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val data = ByteArray(info.size)
                        buf.position(info.offset); buf.get(data)
                        samples.add(EncodedTrack.Sample(data, info.presentationTimeUs, info.flags))
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            source.close()
        }
        return EncodedTrack(outFormat ?: error("El codificador de audio no entregó formato"), samples)
    }
}
