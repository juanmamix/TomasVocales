package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.LyricLine
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score
import kotlin.math.abs

// ---------- LRC ----------

private val STAMP = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
private val WORD_STAMP = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")
private val TAG = Regex("""^\[([a-zA-Z#]+):(.*)]$""")

internal fun readLrc(text: String): List<LyricLine> {
    var offset = 0
    val timed = ArrayList<LyricLine>()
    val plain = ArrayList<LyricLine>()
    for (raw in text.removePrefix("\uFEFF").lineSequence()) {
        var line = raw.trim()
        val tag = TAG.find(line)
        if (tag != null) {
            if (tag.groupValues[1].equals("offset", true)) offset = tag.groupValues[2].trim().toIntOrNull() ?: 0
            continue
        }
        val times = ArrayList<Int>()
        while (true) {
            val m = STAMP.find(line) ?: break
            if (m.range.first != 0) break
            val frac = m.groupValues[3]
            val ms = if (frac.isEmpty()) 0 else frac.padEnd(3, '0').toInt()
            times += (m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()) * 1000 + ms
            line = line.substring(m.range.last + 1).trimStart()
        }
        val body = line.replace(WORD_STAMP, "").replace(Regex("\\s+"), " ").trim()
        if (times.isEmpty()) { if (body.isNotEmpty()) plain += LyricLine(body) } else times.forEach { timed += LyricLine(body, it) }
    }
    if (timed.isEmpty()) return plain
    // En LRC un offset positivo adelanta la letra.
    return timed.map { it.copy(startMs = maxOf(0, it.startMs!! - offset)) }.sortedBy { it.startMs }
}

// ---------- Letra pegada → notas ----------

/** Notas que atacan juntas (acorde); la letra va en la más aguda. */
private class Slot(val note: Int, val start: Int, val end: Int, val pitch: Int)

private class Syl(val text: String, val wordEnd: Boolean, val stressed: Boolean, val join: Int, val hold: Int = 0)

private const val GAP_MS = 120

internal fun attachLyrics(part: Part, text: String): Part {
    val order = part.notes.indices.sortedWith(compareBy({ part.notes[it].startMs }, { -part.notes[it].pitch }))
    val slots = ArrayList<Slot>()
    for (i in order) {
        val n = part.notes[i]
        val last = slots.lastOrNull()
        if (last != null && n.startMs - last.start <= 20) {
            slots[slots.lastIndex] = Slot(last.note, last.start, maxOf(last.end, n.endMs), last.pitch)
        } else slots += Slot(i, n.startMs, n.endMs, n.pitch)
    }
    val lines = text.lines().map(::syllables).filter { it.isNotEmpty() }
    val clean = part.notes.map { if (it.lyric != null || it.newLine) it.copy(lyric = null, newLine = false) else it }.toMutableList()
    if (slots.isEmpty() || lines.isEmpty()) return part.copy(notes = clean)

    val medianDur = slots.map { it.end - it.start }.sorted()[slots.size / 2]
    fun gap(i: Int) = if (i <= 0 || i >= slots.size) Int.MAX_VALUE else slots[i].start - slots[i - 1].end
    /** Qué tan mal queda empezar un renglón en la nota i. */
    fun boundary(i: Int): Double = when {
        i <= 0 || i >= slots.size -> 0.0
        gap(i) >= GAP_MS * 2 -> 0.0
        gap(i) >= GAP_MS -> 0.4
        slots[i - 1].end - slots[i - 1].start >= medianDur * 3 / 2 -> 0.8
        else -> 2.0
    }

    // Programación dinámica: cuántas notas se lleva cada renglón.
    val n = slots.size
    val inf = 1e15
    val best = Array(lines.size + 1) { DoubleArray(n + 1) { inf } }
    val from = Array(lines.size + 1) { IntArray(n + 1) { -1 } }
    best[0][0] = 0.0
    for (j in 1..lines.size) {
        val syl = lines[j - 1]
        val max = syl.size + syl.sumOf { it.hold }
        val pref = max - syl.count { it.join >= 3 }
        val min = max - syl.count { it.join >= 1 }
        val limit = max * 3 + 8
        for (a in 0..n) {
            if (best[j - 1][a] >= inf) continue
            for (i in a + 1..minOf(n, a + limit)) {
                val m = i - a
                var c = best[j - 1][a] + when {
                    m > max -> (m - max) * 1.0
                    m < min -> (min - m) * 3.0
                    else -> abs(m - pref) * 0.05
                }
                c += boundary(i)
                // Un silencio largo en el medio de un renglón también es mala señal.
                for (k in a + 1 until i) if (gap(k) >= 400) c += 0.6
                if (c < best[j][i]) { best[j][i] = c; from[j][i] = a }
            }
        }
    }
    // Pueden sobrar notas al final (una sola estrofa pegada) o renglones (más letra que música).
    var endJ = lines.size
    var endI = n
    var bestTotal = inf
    for (j in 1..lines.size) {
        val dropped = (j until lines.size).sumOf { lines[it].size } * 1.2
        for (i in 1..n) {
            val c = best[j][i] + dropped + (n - i) * 0.45
            if (c < bestTotal) { bestTotal = c; endJ = j; endI = i }
        }
    }
    var i = endI
    for (j in endJ downTo 1) {
        val a = from[j][i]
        place(lines[j - 1], slots.subList(a, i), clean, medianDur)
        i = a
    }
    return part.copy(notes = clean)
}

/** Renglón de texto → sílabas; [Syl.join] es la calidad de la sinalefa con la sílaba siguiente (0 = no hay). */
private fun syllables(line: String): List<Syl> {
    val out = ArrayList<Syl>()
    val words = line.trim().split(Regex("\\s+")).filter { w -> w.any { it.isLetterOrDigit() } }
    val split = words.map { w -> w.count { it == '_' } to Silabas.split(w.replace("_", "").replace('~', '\u00A0')) }
    for ((k, item) in split.withIndex()) {
        val (holds, s) = item
        val word = words[k]
        val st = if (s.size == 1 && Silabas.isAtonicWord(word)) -1 else Silabas.stressed(s)
        s.forEachIndexed { i, t ->
            val end = i == s.lastIndex
            var join = 0
            if (end && k + 1 < split.size) {
                val next = split[k + 1].second
                val nextStart = !(next.size == 1 && Silabas.isAtonicWord(words[k + 1])) && Silabas.stressed(next) == 0
                join = Silabas.sinalefa(word, i == st, words[k + 1], nextStart)
            }
            out += Syl(t, end, i == st, join, if (end) holds else 0)
        }
    }
    return out
}

private fun place(line: List<Syl>, slots: List<Slot>, notes: MutableList<Note>, medianDur: Int) {
    // 1. Unir sílabas si sobran: primero las sinalefas más naturales, después a la fuerza.
    class Unit(var text: String, var wordEnd: Boolean, var stressed: Boolean, var join: Int, val hold: Int)
    val units = line.map { Unit(it.text, it.wordEnd, it.stressed, it.join, it.hold) }.toMutableList()
    fun merge(k: Int) {
        val a = units[k]; val b = units[k + 1]
        a.text = a.text + (if (a.wordEnd) " " else "") + b.text
        a.wordEnd = b.wordEnd; a.stressed = a.stressed || b.stressed; a.join = b.join
        units.removeAt(k + 1)
    }
    for (q in 3 downTo 1) while (units.size > slots.size) {
        val k = units.indices.firstOrNull { it < units.lastIndex && units[it].join == q } ?: break
        merge(k)
    }
    while (units.size > slots.size) {
        // Queda más texto que notas: se apretan las sílabas más cortas, sin cruzar palabras si se puede.
        val k = (0 until units.lastIndex).minByOrNull {
            units[it].text.length + units[it + 1].text.length + if (units[it].wordEnd) 6 else 0
        } ?: break
        merge(k)
    }
    // 2. Repartir las notas que sobran como melismas.
    val s = units.size
    val m = slots.size
    val inf = 1e15
    // cost[u][k]: la sílaba u se canta en la nota k (última asignada).
    val cost = Array(s) { DoubleArray(m) { inf } }
    val starts = Array(s) { BooleanArray(m) }
    fun gap(k: Int) = slots[k].start - slots[k - 1].end
    fun extend(u: Int, k: Int): Double {
        var c = 1.0
        if (gap(k) >= GAP_MS) c += 4.0
        if (slots[k].pitch == slots[k - 1].pitch) c += 2.0
        if (slots[k].end - slots[k].start >= medianDur) c += 0.6
        if (units[u].hold > 0) c -= 2.0
        if (!units[u].stressed) c += 0.35
        if (u == s - 1) c -= 0.1
        return c
    }
    cost[0][0] = 0.0; starts[0][0] = true
    for (k in 1 until m) for (u in 0..minOf(k, s - 1)) {
        val stay = if (cost[u][k - 1] < inf) cost[u][k - 1] + extend(u, k) else inf
        val go = if (u > 0) cost[u - 1][k - 1] + (if (units[u].wordEnd && units[u - 1].wordEnd.not() && gap(k) >= GAP_MS) 1.5 else 0.0) else inf
        if (go <= stay) { cost[u][k] = go; starts[u][k] = go < inf } else cost[u][k] = stay
    }
    var u = s - 1
    for (k in m - 1 downTo 0) {
        if (starts[u][k]) {
            val i = slots[k].note
            notes[i] = notes[i].copy(lyric = units[u].text + if (units[u].wordEnd) "" else "-", newLine = u == 0)
            if (u == 0) break
            u--
        }
    }
}

// ---------- Notas → renglones con tiempo ----------

/** Marca comienzos de renglón cuando el archivo no los trae: por silencios, puntuación y largo. */
internal fun withLineBreaks(notes: List<Note>): List<Note> {
    val order = notes.indices.filter { notes[it].lyric != null }.sortedBy { notes[it].startMs }
    if (order.isEmpty() || order.any { notes[it].newLine }) return notes
    val out = notes.toMutableList()
    var count = 0
    var prev: Note? = null
    var prevEnd = 0
    val sortedEnds = notes.sortedBy { it.startMs }
    var cursor = 0
    for (i in order) {
        val n = notes[i]
        while (cursor < sortedEnds.size && sortedEnds[cursor].startMs < n.startMs) { prevEnd = maxOf(prevEnd, sortedEnds[cursor].endMs); cursor++ }
        val p = prev
        val brk = if (p == null) true else {
            val text = p.lyric!!.trimEnd()
            val wordEnds = !text.endsWith("-")
            val gap = n.startMs - prevEnd
            val strong = text.lastOrNull()?.let { it in ".;:!?" } == true
            val comma = text.endsWith(",")
            val upper = n.lyric!!.trimStart().dropWhile { !it.isLetter() }.firstOrNull()?.isUpperCase() == true
            wordEnds && (
                gap >= 700 || strong && count >= 3 || comma && count >= 5 && (upper || gap >= 150) ||
                    upper && count >= 6 && gap >= 100 || gap >= 250 && count >= 6 || comma && count >= 9 || count >= 16
                )
        }
        if (brk) { out[i] = n.copy(newLine = true); count = 0 }
        count++
        prev = n
    }
    return out
}

internal fun timedLines(score: Score, part: Part?): List<TimedLine> {
    fun Part.sung() = notes.count { !it.lyric.isNullOrBlank() }
    val source = part?.takeIf { it.sung() > 0 } ?: run {
        val starts = part?.notes?.map { it.startMs }?.toSet().orEmpty()
        // Sin letra propia: la parte con letra que más ataques comparte con esta; a igualdad, la que más sílabas tiene.
        score.parts.filter { it.sung() > 0 }.maxWithOrNull(
            compareBy<Part> { p -> if (starts.isEmpty()) 0 else p.notes.count { it.lyric != null && it.startMs in starts } }.thenBy { it.sung() },
        )
    } ?: return emptyList()
    val notes = withLineBreaks(source.notes).sortedWith(compareBy({ it.startMs }, { -it.pitch }))
    val lines = ArrayList<MutableList<TimedSyllable>>()
    for ((i, n) in notes.withIndex()) {
        val raw = n.lyric?.takeIf { it.isNotBlank() }
        if (raw == null) {
            // Melisma: alarga la sílaba anterior si viene pegada.
            val line = lines.lastOrNull() ?: continue
            val last = line.last()
            if (n.startMs - last.endMs <= 60 && n.endMs > last.endMs) line[line.lastIndex] = last.copy(endMs = n.endMs)
            continue
        }
        if (lines.isEmpty() || n.newLine) lines.add(ArrayList())
        val t = raw.trim()
        val goesOn = t.length > 1 && t.endsWith("-")
        val nextStart = (i + 1 until notes.size).firstOrNull { notes[it].startMs > n.startMs }?.let { notes[it].startMs } ?: Int.MAX_VALUE
        lines.last() += TimedSyllable(if (goesOn) t.dropLast(1) else "$t ", n.startMs, maxOf(n.startMs + 1, minOf(n.endMs, nextStart)))
    }
    return lines.map { l ->
        val last = l.last()
        l[l.lastIndex] = last.copy(text = last.text.trimEnd())
        TimedLine(l.first().startMs, l.maxOf { it.endMs }, l)
    }
}
