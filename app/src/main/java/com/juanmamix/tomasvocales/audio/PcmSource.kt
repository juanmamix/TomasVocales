package com.juanmamix.tomasvocales.audio

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Fuente de audio PCM 16 bit estéreo intercalado. */
interface PcmSource : Closeable {
    val sampleRate: Int
    /** Lee hasta [frames] frames estéreo en [dst]. Devuelve los frames leídos; 0 = terminó. */
    fun read(dst: ShortArray, frames: Int): Int
    override fun close() {}
}

/** Lee un archivo PCM 16 bit little endian con [channels] canales, de a bloques. */
class PcmFileReader(file: File, private val channels: Int) : Closeable {
    private val input = BufferedInputStream(FileInputStream(file), 128 * 1024)
    private var bytes = ByteArray(0)

    /** Lee hasta [frames] frames en [dst] (intercalado). Devuelve frames leídos (0 = fin). */
    fun read(dst: ShortArray, frames: Int): Int {
        val need = frames * channels * 2
        if (bytes.size < need) bytes = ByteArray(need)
        var got = 0
        while (got < need) {
            val n = input.read(bytes, got, need - got)
            if (n <= 0) break
            got += n
        }
        val f = got / (channels * 2)
        ByteBuffer.wrap(bytes, 0, f * channels * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            .get(dst, 0, f * channels)
        return f
    }

    fun skipFrames(frames: Long) {
        var left = frames * channels * 2
        while (left > 0) {
            val n = input.skip(left)
            if (n <= 0) {
                if (input.read() < 0) return
                left--
            } else left -= n
        }
    }

    override fun close() = input.close()
}

class PcmFileSource(file: File, override val sampleRate: Int) : PcmSource {
    private val reader = PcmFileReader(file, 2)
    override fun read(dst: ShortArray, frames: Int) = reader.read(dst, frames)
    override fun close() = reader.close()
}

/** Lee un PCM mono completo a memoria (para análisis cortos, como la calibración). */
fun readMonoPcm(file: File): ShortArray {
    val b = file.readBytes()
    val out = ShortArray(b.size / 2)
    ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(out)
    return out
}
