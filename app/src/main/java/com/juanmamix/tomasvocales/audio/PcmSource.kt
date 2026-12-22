package com.juanmamix.tomasvocales.audio

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/** Fuente de audio PCM 16 bit estéreo intercalado. */
interface PcmSource : Closeable {
    val sampleRate: Int
    /** Lee hasta [frames] frames estéreo en [dst]. Devuelve los frames leídos; 0 = terminó. */
    fun read(dst: ShortArray, frames: Int): Int
    override fun close() {}
}

internal fun toShort(v: Float): Short = Math.round(v.coerceIn(-1f, 1f) * 32767f).toShort()

/**
 * Lector de PCM 16 bit LE con acceso directo por frame: el salto en la canción y el bucle son exactos
 * porque nunca hay estado de "por dónde iba". Fuera del archivo (o si no existe) devuelve silencio.
 */
internal class PcmReader(file: File, val channels: Int) : Closeable {
    private val raf = runCatching { RandomAccessFile(file, "r") }.getOrNull()
    val frames: Long = (raf?.length() ?: 0L) / (2L * channels)
    private var bytes = ByteArray(0)

    /** Llena [dst] con [n] frames intercalados (-1..1) desde el frame [from] (puede ser negativo). */
    fun read(from: Long, n: Int, dst: FloatArray) {
        val a = from.coerceIn(0, frames)
        val b = (from + n).coerceIn(0, frames)
        val lead = ((a - from).coerceIn(0, n.toLong())).toInt() * channels
        var got = 0
        val f = raf
        if (f != null && b > a) {
            val need = ((b - a) * channels * 2).toInt()
            if (bytes.size < need) bytes = ByteArray(need)
            try {
                f.seek(a * channels * 2)
                while (got < need) {
                    val r = f.read(bytes, got, need - got)
                    if (r <= 0) break
                    got += r
                }
            } catch (_: java.io.IOException) { got = 0 }
        }
        val samples = got / 2
        java.util.Arrays.fill(dst, 0, lead, 0f)
        val by = bytes
        for (i in 0 until samples) {
            dst[lead + i] = ((by[2 * i + 1].toInt() shl 8) or (by[2 * i].toInt() and 0xff)) * (1f / 32768f)
        }
        java.util.Arrays.fill(dst, lead + samples, n * channels, 0f)
    }

    override fun close() { runCatching { raf?.close() } }
}

/** Escribe PCM 16 bit LE. Los tramos de silencio se saltean (archivo disperso). */
internal class PcmWriter(file: File) : Closeable {
    private val fos = FileOutputStream(file)
    private val out = BufferedOutputStream(fos, 256 * 1024)
    private var bytes = ByteArray(0)
    var samples = 0L; private set

    fun write(src: FloatArray, count: Int) {
        if (bytes.size < count * 2) bytes = ByteArray(count * 2)
        for (i in 0 until count) {
            val s = toShort(src[i]).toInt()
            bytes[2 * i] = s.toByte(); bytes[2 * i + 1] = (s shr 8).toByte()
        }
        out.write(bytes, 0, count * 2)
        samples += count
    }

    fun skip(count: Long) {
        if (count <= 0) return
        out.flush()
        val ch = fos.channel
        ch.position(ch.position() + count * 2)
        samples += count
    }

    /** Fija el largo final (para cuando el archivo termina en silencio salteado). */
    fun finish() {
        out.flush()
        val size = samples * 2
        val ch = fos.channel
        if (ch.size() < size) { ch.position(size - 1); ch.write(java.nio.ByteBuffer.wrap(ByteArray(1))) }
    }

    override fun close() { finish(); out.close() }
}

/** Lee un PCM mono completo a memoria (para análisis cortos). */
fun readMonoPcm(file: File): ShortArray {
    val b = file.readBytes()
    return ShortArray(b.size / 2) { ((b[2 * it + 1].toInt() shl 8) or (b[2 * it].toInt() and 0xff)).toShort() }
}
