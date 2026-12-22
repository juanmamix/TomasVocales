package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.Note
import kotlin.math.abs

private class MNote(val start: Long, var end: Long, val pitch: Int, val velocity: Int, val order: Int)
private class MText(val tick: Long, val text: String)
private class MSig(val tick: Long, val num: Int, val den: Int)
private class MTempo(val tick: Long, val micros: Int)

private class MTrack {
    var name = ""
    var instrument = ""
    val notes = sortedMapOf<Int, ArrayList<MNote>>()
    val program = HashMap<Int, Int>()
    val lyrics = ArrayList<MText>()
    val texts = ArrayList<MText>()
    var end = 0L
}

private class Truncated : Exception()

/** [start]: posición de "MThd" (los .rmi traen una envoltura RIFF adelante). */
internal fun readMidi(b: ByteArray, start: Int, karName: Boolean): RawScore {
    fun u8(i: Int) = if (i < b.size) b[i].toInt() and 0xFF else throw Truncated()
    fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
    fun u32(i: Int) = (u16(i).toLong() shl 16) or u16(i + 2).toLong()
    if (b.size < start + 14) throw ScoreImportException("El MIDI está incompleto: no llega ni al encabezado.")
    val headLen = u32(start + 4).toInt().coerceAtLeast(6)
    val format = u16(start + 8)
    val division = u16(start + 12)
    val smpte = division and 0x8000 != 0
    val ppq = if (smpte) 480 else division.takeIf { it > 0 } ?: 480
    val msPerTickSmpte = if (smpte) {
        val fps = when (val f = 256 - (division shr 8)) { 29 -> 30000.0 / 1001; 24, 25, 30 -> f.toDouble(); else -> 25.0 }
        1000.0 / (fps * (division and 0xFF).coerceAtLeast(1))
    } else 0.0

    val tracks = ArrayList<MTrack>()
    val tempos = ArrayList<MTempo>()
    val sigs = ArrayList<MSig>()
    var pos = start + 8 + headLen
    var shift = 0L
    while (pos + 8 <= b.size) {
        val len = u32(pos + 4)
        val isTrack = b[pos] == 'M'.code.toByte() && b[pos + 1] == 'T'.code.toByte() && b[pos + 2] == 'r'.code.toByte() && b[pos + 3] == 'k'.code.toByte()
        val from = pos + 8
        val to = minOf(b.size.toLong(), from + len).toInt()
        if (isTrack) {
            val t = readTrack(b, from, to, if (format == 2) shift else 0L, ppq, tempos, sigs)
            tracks += t
            if (format == 2) shift = t.end
        }
        pos = to
    }
    if (tracks.isEmpty()) throw ScoreImportException("El MIDI no tiene pistas.")

    // ---- Tiempo ----
    val tempoMap = tempos.sortedBy { it.tick }
    class Seg(val tick: Long, val ms: Double, val msPerTick: Double)
    val segs = ArrayList<Seg>()
    segs += Seg(0, 0.0, if (smpte) msPerTickSmpte else 500.0 / ppq)
    if (!smpte) for (t in tempoMap) {
        val last = segs.last()
        val per = t.micros / 1000.0 / ppq
        val at = last.ms + (t.tick - last.tick) * last.msPerTick
        if (t.tick == last.tick) segs[segs.lastIndex] = Seg(t.tick, last.ms, per) else segs += Seg(t.tick, at, per)
    }
    fun seg(tick: Long): Seg {
        var lo = 0
        var hi = segs.lastIndex
        while (lo < hi) { val m = (lo + hi + 1) / 2; if (segs[m].tick <= tick) lo = m else hi = m - 1 }
        return segs[lo]
    }
    fun msD(tick: Long) = seg(tick).let { it.ms + (tick - it.tick) * it.msPerTick }
    fun ms(tick: Long) = msD(tick).ms()

    // ---- Letra ----
    class Ch(val track: Int, val channel: Int, val notes: List<MNote>)
    val parts = ArrayList<Ch>()
    tracks.forEachIndexed { i, t -> t.notes.forEach { (c, n) -> if (n.isNotEmpty()) parts += Ch(i, c, n.sortedWith(compareBy({ it.start }, { -it.pitch }))) } }
    val karTitles = ArrayList<String>()
    var kar = karName
    for (t in tracks) for (x in t.texts) if (x.text.startsWith("@")) {
        if (x.text.startsWith("@K", true)) kar = true
        if (x.text.startsWith("@T", true) && x.text.length > 2) karTitles += x.text.drop(2).trim()
    }
    val assigned = HashMap<Ch, Map<MNote, Pair<String, Boolean>>>()
    // En los .kar algunos editores repiten la letra como 0x05 y como texto: gana la que tenga más eventos.
    val sources = tracks.indices.mapNotNull { i ->
        val t = tracks[i]
        val txt = t.texts.filter { !it.text.startsWith("@") && !(it.tick == 0L && it.text.length > 24) }
        val useText = txt.count { it.text.isNotBlank() } >= 4 && txt.size > t.lyrics.size && (kar || looksSung(txt))
        val ev = if (useText) txt else t.lyrics
        if (ev.any { e -> e.text.any(Char::isLetterOrDigit) }) i to ev.sortedBy { it.tick } else null
    }
    for ((ti, ev) in sources) {
        val syl = syllables(ev)
        if (syl.isEmpty()) continue
        val own = parts.filter { it.track == ti && it.channel != 9 }
        val pool = own.ifEmpty { parts.filter { it.channel != 9 && it !in assigned } }
        val best = pool.maxByOrNull { c -> fit(c.notes, syl, ppq, tracks[c.track].name, tracks[c.track].program[c.channel]) } ?: continue
        if (own.isEmpty() && fit(best.notes, syl, ppq, "", null) < 0.15) continue
        assigned[best] = assign(best.notes, syl)
    }

    // ---- Salida ----
    val perTrack = parts.groupingBy { it.track }.eachCount()
    val out = parts.map { c ->
        val t = tracks[c.track]
        val lyr = assigned[c].orEmpty()
        val prog = t.program[c.channel]
        val name = t.name.ifBlank { t.instrument }.let { n ->
            if (perTrack[c.track]!! > 1) {
                if (format == 0 || tracks.size == 1) gmName(prog, c.channel) else "$n · canal ${c.channel + 1}".trim(' ', '·')
            } else n.ifBlank { if (prog != null) gmName(prog, c.channel) else "" }
        }
        val notes = c.notes.map { n ->
            val s = ms(n.start)
            val l = lyr[n]
            Note(s, maxOf(s + 1, ms(n.end)), n.pitch, n.velocity, l?.first, l?.second ?: false)
        }
        RawTrack(name, if (lyr.isNotEmpty()) withLineBreaks(notes) else notes, c.channel == 9, prog)
    }
    val endTick = maxOf(parts.maxOfOrNull { c -> c.notes.maxOf { it.end } } ?: 0L, 0L)
    val endMs = maxOf(ms(endTick), out.maxOfOrNull { t -> t.notes.maxOf { it.endMs } } ?: 0)
    val beats = if (smpte) emptyList() else midiBeats(sigs, tempoMap, ppq, endTick, ::ms)
    val title = karTitles.firstOrNull() ?: tracks.first().takeIf { it.notes.isEmpty() || tracks.size == 1 }?.name?.takeIf { it.isNotBlank() && !Regex("(?i)(tempo|conductor|untitled|track|soft karaoke|midi).*").matches(it.trim()) }
    return RawScore(title, out, beats, endMs)
}

/** ¿Estos textos 0x01 son letra? Muchos fragmentos cortos repartidos en el tiempo. */
private fun looksSung(t: List<MText>) =
    t.size >= 8 && t.map { it.tick }.distinct().size >= t.size * 3 / 4 && t.count { it.text.length <= 12 } >= t.size * 3 / 4

private fun readTrack(b: ByteArray, from: Int, to: Int, base: Long, ppq: Int, tempos: MutableList<MTempo>, sigs: MutableList<MSig>): MTrack {
    val t = MTrack()
    var p = from
    var tick = base
    var status = 0
    var order = 0
    fun u8(): Int { if (p >= to) throw Truncated(); return b[p++].toInt() and 0xFF }
    fun varLen(): Long {
        var v = 0L
        for (i in 0 until 4) { val c = u8(); v = (v shl 7) or (c and 0x7F).toLong(); if (c and 0x80 == 0) break }
        return v
    }
    val open = HashMap<Int, MNote>()
    /** Apagados que sobran porque la nota se volvió a atacar antes de apagarse. */
    val stale = HashMap<Int, Int>()
    fun close(key: Int, at: Long) { open.remove(key)?.let { it.end = maxOf(it.start + 1, at) } }
    fun off(ch: Int, pitch: Int) {
        val key = ch * 128 + pitch
        val n = open[key] ?: run { stale.remove(key); return }
        if ((stale[key] ?: 0) > 0 && tick - n.start < ppq / 8) { stale[key] = stale[key]!! - 1; return }
        stale.remove(key)
        close(key, tick)
    }
    try {
        while (p < to) {
            tick += varLen()
            var c = u8()
            if (c < 0x80) {
                if (status == 0) continue // Basura entre eventos: se saltea.
                p--
                c = status
            }
            when {
                c == 0xFF -> {
                    val type = u8()
                    val len = varLen().toInt()
                    val end = p + len
                    val cut = minOf(end, to)
                    val data = if (cut > p) b.copyOfRange(p, cut) else ByteArray(0)
                    p = minOf(end, to)
                    when (type) {
                        0x01 -> t.texts += MText(tick, decodeText(data))
                        0x03 -> if (t.name.isEmpty()) t.name = decodeText(data).trim()
                        0x04 -> if (t.instrument.isEmpty()) t.instrument = decodeText(data).trim()
                        0x05 -> t.lyrics += MText(tick, decodeText(data))
                        0x2F -> { p = to }
                        0x51 -> if (data.size >= 3) {
                            val m = ((data[0].toInt() and 0xFF) shl 16) or ((data[1].toInt() and 0xFF) shl 8) or (data[2].toInt() and 0xFF)
                            if (m > 0) tempos += MTempo(tick, m)
                        }
                        0x58 -> if (data.size >= 2 && data[0] > 0 && data[1] in 0..6) sigs += MSig(tick, data[0].toInt(), 1 shl data[1].toInt())
                    }
                }
                c == 0xF0 || c == 0xF7 -> { p = minOf(to.toLong(), p + varLen()).toInt() }
                c >= 0xF0 -> Unit
                else -> {
                    status = c
                    val ch = c and 0x0F
                    when (c and 0xF0) {
                        0x80 -> { val n = u8() and 0x7F; u8(); off(ch, n) }
                        0x90 -> {
                            val n = u8() and 0x7F
                            val v = u8() and 0x7F
                            if (v == 0) off(ch, n) else {
                                val key = ch * 128 + n
                                val prev = open[key]
                                if (prev == null || prev.start != tick) {
                                    if (prev != null) { close(key, tick); stale[key] = (stale[key] ?: 0) + 1 }
                                    val m = MNote(tick, -1, n, v, order++)
                                    open[key] = m
                                    t.notes.getOrPut(ch) { ArrayList() } += m
                                }
                            }
                        }
                        0xA0, 0xE0 -> { u8(); u8() }
                        0xB0 -> { val cc = u8(); u8(); if (cc == 120 || cc == 123) open.keys.filter { it / 128 == ch }.forEach { close(it, tick) } }
                        0xC0 -> { val prog = u8(); if (ch !in t.program || t.notes[ch].isNullOrEmpty()) t.program[ch] = prog and 0x7F }
                        0xD0 -> u8()
                    }
                }
            }
        }
    } catch (_: Truncated) {
        // Archivo cortado: se usa lo que llegó.
    }
    // Notas colgadas: hasta el próximo ataque de ese canal, el final de la pista o cuatro negras, lo que pase antes.
    for ((key, n) in open) {
        val next = t.notes[key / 128]!!.firstOrNull { it.start > n.start && it !== n }?.start ?: Long.MAX_VALUE
        n.end = maxOf(n.start + 1, minOf(next, n.start + 4L * ppq, if (tick > n.start) tick else Long.MAX_VALUE))
    }
    t.end = tick
    return t
}

private fun midiBeats(sigsIn: List<MSig>, tempos: List<MTempo>, ppq: Int, endTick: Long, ms: (Long) -> Int): List<Beat> {
    val sigs = ArrayList<MSig>()
    for (s in sigsIn.sortedBy { it.tick }) {
        if (sigs.isNotEmpty() && sigs.last().tick == s.tick) sigs[sigs.lastIndex] = s
        else if (sigs.isEmpty() || sigs.last().num != s.num || sigs.last().den != s.den) sigs += s
    }
    if (sigs.isEmpty() || sigs[0].tick > 0) sigs.add(0, MSig(0, 4, 4))
    fun bpm(tick: Long) = 60_000_000.0 / (tempos.lastOrNull { it.tick <= tick }?.micros ?: 500_000)
    val out = ArrayList<Beat>()
    for ((i, s) in sigs.withIndex()) {
        val end = sigs.getOrNull(i + 1)?.tick ?: maxOf(endTick, 1)
        val bar = s.num * 4L * ppq / s.den
        var pulse = Math.round(pulseQuarters(s.num, s.den, bpm(s.tick)) * ppq)
        if (pulse <= 0) pulse = ppq.toLong()
        // Un primer compás suelto y más corto que el siguiente es una anacrusa.
        val next = sigs.getOrNull(i + 1)
        val pickup = i == 0 && next != null && end - s.tick <= bar && bar < next.num * 4L * ppq / next.den
        if (pickup) pulse = minOf(pulse, Math.round(pulseQuarters(next!!.num, next.den, bpm(next.tick)) * ppq))
        var t = s.tick
        while (t < end) { out += Beat(ms(t), !pickup && (t - s.tick) % bar == 0L); t += pulse }
    }
    return out
}

// ---------- Letra ----------

private class MSyl(val tick: Long, var text: String, var continues: Boolean, val newLine: Boolean)

private fun syllables(events: List<MText>): List<MSyl> {
    class E(val tick: Long, val body: String, val nl: Boolean)
    val list = ArrayList<E>()
    var pending = false
    for (e in events) {
        var s = e.text
        if (s.startsWith("@") || s.startsWith("{") && s.endsWith("}")) continue
        var nl = pending
        pending = false
        while (s.isNotEmpty() && s[0] in "\\/\r\n") { nl = true; s = s.drop(1) }
        while (s.isNotEmpty() && s.last() in "\\/\r\n") { pending = true; s = s.dropLast(1) }
        if (s.isBlank()) {
            // Un espacio suelto cierra la palabra anterior.
            if (s.isNotEmpty() && list.isNotEmpty()) list[list.lastIndex] = list.last().let { E(it.tick, it.body.trimEnd() + " ", it.nl) }
            pending = pending || nl
            continue
        }
        list += E(e.tick, s.replace(Regex("[\\r\\n\\\\]+"), " "), nl)
    }
    val spaced = list.any { it.body.first() == ' ' || it.body.last() == ' ' }
    val out = ArrayList<MSyl>()
    for ((i, e) in list.withIndex()) {
        val next = list.getOrNull(i + 1)
        val text = e.body.trim()
        val hyphen = text.length > 1 && text.endsWith("-") && !text.endsWith("--")
        val goes = hyphen || spaced && next != null && !next.nl && e.body.last() != ' ' && next.body.first() != ' '
        val clean = text.trimEnd('-').ifEmpty { text }
        if (clean == "-" || clean == "_") continue
        out += MSyl(e.tick, clean, goes && next != null, e.nl)
    }
    return out
}

/** 0..1+: qué tan bien calzan las sílabas con los ataques de una pista. */
private fun fit(notes: List<MNote>, syl: List<MSyl>, ppq: Int, name: String, program: Int?): Double {
    val starts = notes.map { it.start }.distinct()
    val tol = ppq / 8L
    var hit = 0
    for (s in syl) if (abs(nearest(starts, s.tick) - s.tick) <= tol) hit++
    val coverage = hit.toDouble() / syl.size
    val economy = minOf(1.0, syl.size.toDouble() / starts.size)
    val chords = 1.0 - starts.size.toDouble() / notes.size
    var x = coverage * 1.0 + economy * coverage * 0.7 - chords * 0.6
    if (Regex("melod|voz|voc|voice|vox|lead|cant|sopran").containsMatchIn(fold(name))) x += 0.25
    if (program != null && program in 32..39) x -= 0.5
    if (notes.map { it.pitch }.average() < 48) x -= 0.4
    return x
}

private fun nearest(sorted: List<Long>, t: Long): Long {
    val i = sorted.binarySearch(t)
    if (i >= 0) return t
    val j = -i - 1
    val a = sorted.getOrNull(j - 1)
    val b = sorted.getOrNull(j)
    return if (a == null) b!! else if (b == null) a else if (t - a <= b - t) a else b
}

private fun assign(notes: List<MNote>, syl: List<MSyl>): Map<MNote, Pair<String, Boolean>> {
    val top = LinkedHashMap<Long, MNote>()
    for (n in notes) top.getOrPut(n.start) { n }
    val starts = top.keys.toList()
    val out = LinkedHashMap<MNote, Pair<String, Boolean>>()
    for (s in syl) {
        var note = top[nearest(starts, s.tick)]!!
        // Dos sílabas cercanas a la misma nota: la segunda va a la siguiente si está libre y cerca.
        if (note in out) {
            val i = starts.binarySearch(note.start)
            val next = starts.getOrNull(i + 1)?.let { top[it] }
            if (next != null && next !in out && s.tick > note.start && next.start - s.tick < s.tick - note.start) note = next
        }
        val text = s.text + if (s.continues) "-" else ""
        val prev = out[note]
        out[note] = if (prev == null) text to s.newLine
        else (if (prev.first.endsWith("-")) prev.first.dropLast(1) + text else prev.first + " " + text) to (prev.second || s.newLine)
    }
    return out
}

private val GM = listOf(
    "Piano", "Percusión melódica", "Órgano", "Guitarra", "Bajo eléctrico", "Cuerdas", "Conjunto", "Metales",
    "Saxo y cañas", "Flautas", "Sintetizador", "Pad", "Efectos", "Étnico", "Percusión", "Efectos",
)

private fun gmName(program: Int?, channel: Int): String = when {
    channel == 9 -> "Percusión"
    program == null -> "Canal ${channel + 1}"
    program in 52..54 -> "Coro · canal ${channel + 1}"
    else -> "${GM[program / 8]} · canal ${channel + 1}"
}
