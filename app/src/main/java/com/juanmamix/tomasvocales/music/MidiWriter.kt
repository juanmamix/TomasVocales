package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.Score
import java.io.ByteArrayOutputStream
import kotlin.math.abs

private const val PPQ = 480

/** Tramo a tempo constante: desde [ms] (tick [tick]), [micros] µs por pulso. */
private class Tramo(val ms: Double, val tick: Long, val micros: Int)

internal fun writeMidi(score: Score, transposeByPart: Map<String, Int>): ByteArray {
    val beats = score.beats.sortedBy { it.ms }.distinctBy { it.ms }
    val tempo = tempoMap(beats)
    fun tick(ms: Int): Long {
        val s = tempo.last { it === tempo[0] || it.ms <= ms + 1e-6 }
        return maxOf(0L, s.tick + Math.round((ms - s.ms) * 1000.0 * PPQ / s.micros))
    }

    val out = ByteArrayOutputStream()
    fun chunk(id: String, data: ByteArray) {
        out.write(id.toByteArray(Charsets.US_ASCII))
        for (s in listOf(24, 16, 8, 0)) out.write((data.size shr s) and 0xFF)
        out.write(data)
    }
    fun short(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    chunk("MThd", short(1) + short(score.parts.size + 1) + short(PPQ))

    class Ev(val tick: Long, val order: Int, val data: ByteArray)
    fun meta(type: Int, data: ByteArray) = byteArrayOf(0xFF.toByte(), type.toByte()) + varLen(data.size.toLong()) + data
    fun track(events: List<Ev>): ByteArray {
        val o = ByteArrayOutputStream()
        var t = 0L
        for (e in events.sortedWith(compareBy({ it.tick }, { it.order }))) { o.write(varLen(e.tick - t)); o.write(e.data); t = e.tick }
        o.write(byteArrayOf(0) + meta(0x2F, ByteArray(0)))
        return o.toByteArray()
    }

    // Pista 0: tempo y compás.
    val head = ArrayList<Ev>()
    for (t in tempo) head += Ev(t.tick, 1, meta(0x51, byteArrayOf((t.micros shr 16).toByte(), (t.micros shr 8).toByte(), t.micros.toByte())))
    if (beats.isNotEmpty()) {
        var last = 0
        val downs = beats.indices.filter { beats[it].downbeat }
        fun sig(i: Int, n: Int) { if (n != last && n in 1..127) { head += Ev(tick(beats[i].ms), 0, meta(0x58, byteArrayOf(n.toByte(), 2, 24, 8))); last = n } }
        if (downs.isEmpty()) sig(0, 4) else {
            // La anacrusa va como un compás corto desde el tick 0.
            val lead = downs[0] + Math.round(tick(beats[0].ms).toDouble() / PPQ).toInt()
            if (lead in 1..127) { head += Ev(0, 0, meta(0x58, byteArrayOf(lead.toByte(), 2, 24, 8))); last = lead }
            for ((k, d) in downs.withIndex()) {
                val next = downs.getOrNull(k + 1)
                if (next != null) sig(d, next - d) else if (last == 0 || downs.size == 1) sig(d, beats.size - d)
            }
        }
    }
    chunk("MTrk", track(head))

    score.parts.forEachIndexed { i, part ->
        val ch = (i % 15).let { if (it >= 9) it + 1 else it }
        val ev = ArrayList<Ev>()
        ev += Ev(0, 0, meta(0x03, part.name.toByteArray(Charsets.UTF_8)))
        ev += Ev(0, 1, byteArrayOf((0xC0 or ch).toByte(), 52))
        val shift = transposeByPart[part.id] ?: 0
        for (n in part.notes.sortedBy { it.startMs }) {
            val a = tick(n.startMs)
            val z = maxOf(a + 1, tick(n.endMs))
            val p = (n.pitch + shift).coerceIn(0, 127)
            // Letra según la práctica recomendada: el espacio cierra palabra y \r empieza renglón.
            n.lyric?.takeIf { it.isNotBlank() }?.let { l ->
                if (n.newLine) ev += Ev(a, 2, meta(0x05, byteArrayOf(13)))
                val t = l.trim()
                ev += Ev(a, 3, meta(0x05, (if (t.length > 1 && t.endsWith("-")) t.dropLast(1) else "$t ").toByteArray(Charsets.UTF_8)))
            }
            ev += Ev(a, 4, byteArrayOf((0x90 or ch).toByte(), p.toByte(), n.velocity.coerceIn(1, 127).toByte()))
            ev += Ev(z, -1, byteArrayOf((0x80 or ch).toByte(), p.toByte(), 64))
        }
        chunk("MTrk", track(ev))
    }
    return out.toByteArray()
}

/** Agrupa los pulsos en tramos de tempo parejo, tolerando el redondeo a milisegundos. */
private fun tempoMap(beats: List<Beat>): List<Tramo> {
    if (beats.size < 2) return listOf(Tramo(0.0, 0, 500_000))
    val out = ArrayList<Tramo>()
    // Si la partitura no arranca en un pulso, el primer tramo cubre lo de antes.
    var tick = 0L
    if (beats[0].ms > 0) {
        val d = beats[1].ms - beats[0].ms
        val n = maxOf(1, Math.round(beats[0].ms.toDouble() / d).toInt())
        out += Tramo(0.0, 0, (beats[0].ms * 1000.0 / n).toInt().coerceIn(1, 0xFFFFFF))
        tick = n.toLong() * PPQ
    }
    var i = 0
    while (i < beats.lastIndex) {
        var j = i + 1
        while (j < beats.lastIndex) {
            val avg = (beats[j + 1].ms - beats[i].ms).toDouble() / (j + 1 - i)
            if ((i + 1..j).any { abs(beats[it].ms - (beats[i].ms + (it - i) * avg)) > 1.2 }) break
            j++
        }
        val micros = Math.round((beats[j].ms - beats[i].ms) * 1000.0 / (j - i)).toInt().coerceIn(1, 0xFFFFFF)
        out += Tramo(beats[i].ms.toDouble(), tick, micros)
        tick += (j - i).toLong() * PPQ
        i = j
    }
    return out
}

private fun varLen(v: Long): ByteArray {
    var x = v.coerceIn(0, 0x0FFFFFFF)
    val b = ArrayList<Byte>()
    b += (x and 0x7F).toByte()
    x = x shr 7
    while (x > 0) { b.add(0, ((x and 0x7F) or 0x80).toByte()); x = x shr 7 }
    return b.toByteArray()
}
