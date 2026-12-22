package com.juanmamix.tomasvocales.ai

import com.juanmamix.tomasvocales.jobs.JobHandle
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10

/**
 * Los modelos y audios grandes no están en el repo: los tests que los usan se saltean si falta la carpeta.
 * Se puede apuntar a otra con la variable TOMAS_IA_DIR.
 */
internal val lab = File(System.getenv("TOMAS_IA_DIR") ?: "/tmp/claude-0/s/689172932114/scratchpad/stems")
internal fun asset(name: String) = listOf(File("src/main/assets", name), File("app/src/main/assets", name)).first { it.exists() }
internal fun resource(name: String) = Thread.currentThread().contextClassLoader!!.getResource(name)!!.readBytes()

internal fun job(active: () -> Boolean = { true }, onProgress: (Float, String) -> Unit = { _, _ -> }) = JobHandle(onProgress, active)

/** WAV PCM 16 o float 32 → canales en −1..1. */
internal class Wav(f: File) {
    val rate: Int
    val ch: Array<FloatArray>
    init {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        var fmt = 1; var n = 1; var bits = 16; var sr = 0; var at = 12; var data = 0 to 0
        while (at + 8 <= b.limit()) {
            val id = String(b.array(), at, 4); val len = b.getInt(at + 4)
            if (id == "fmt ") { fmt = b.getShort(at + 8).toInt() and 0xffff; n = b.getShort(at + 10).toInt(); sr = b.getInt(at + 12); bits = b.getShort(at + 22).toInt() }
            if (id == "data") data = at + 8 to minOf(len, b.limit() - at - 8)
            at += 8 + len + (len and 1)
        }
        rate = sr
        val bytes = bits / 8
        ch = Array(n) { c -> FloatArray(data.second / bytes / n) { i -> val p = data.first + (i * n + c) * bytes; if (bits == 32) b.getFloat(p) else b.getShort(p) / 32768f } }
        check(fmt == 1 || fmt == 3 || fmt == 0xfffe)
    }
}

internal fun writePcm(f: File, vararg ch: FloatArray) = f.writeBytes(ByteBuffer.allocate(2 * ch.size * ch[0].size).order(ByteOrder.LITTLE_ENDIAN).also { b ->
    for (i in ch[0].indices) for (c in ch) b.putShort(Math.round(c[i] * 32768).coerceIn(-32768, 32767).toShort())
}.array())

internal fun readPcm(f: File): Array<FloatArray> {
    val s = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return Array(2) { c -> FloatArray(s.limit() / 2) { s.get(2 * it + c) / 32768f } }
}

internal fun resample(x: FloatArray, from: Int, to: Int): FloatArray {
    if (from == to) return x
    val r = Resampler(from, to); val pad = 2 * r.half
    val src = FloatArray(x.size + 2 * pad).also { x.copyInto(it, pad) }
    return FloatArray((x.size.toLong() * to / from).toInt()).also { r.process(0, it.size, src, -pad.toLong(), it) }
}

internal fun sdr(ref: Array<FloatArray>, est: Array<FloatArray>): Double {
    var s = 0.0; var e = 0.0
    for (c in ref.indices) for (i in 0 until minOf(ref[c].size, est[c].size)) { val r = ref[c][i].toDouble(); s += r * r; val d = r - est[c][i]; e += d * d }
    return 10 * log10(s / (e + 1e-20))
}
