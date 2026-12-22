package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import kotlin.math.abs

private const val ONSET_MS = 30

internal fun splitVoices(part: Part, voices: Int): List<Part> {
    val sorted = part.notes.sortedWith(compareBy({ it.startMs }, { -it.pitch }))
    if (sorted.isEmpty() || voices <= 1) {
        return listOf(if (sorted.isEmpty()) part else line(part, 0, topLine(sorted)))
    }
    // Ataques: notas que empiezan casi juntas.
    val groups = ArrayList<List<Note>>()
    var i = 0
    while (i < sorted.size) {
        var j = i + 1
        while (j < sorted.size && sorted[j].startMs - sorted[i].startMs <= ONSET_MS) j++
        groups += sorted.subList(i, j).sortedByDescending { it.pitch }.distinctBy { it.pitch }
        i = j
    }
    // Cuántas voces hay de verdad (contando notas que siguen sonando).
    var maxTogether = 1
    val held = ArrayList<Note>()
    for (g in groups) {
        held.removeAll { it.endMs <= g[0].startMs + tolerance(it) }
        held += g
        maxTogether = maxOf(maxTogether, held.map { it.pitch }.distinct().size)
    }
    val k = minOf(voices, maxTogether)
    if (k == 1) return listOf(line(part, 0, sorted))

    // Registro típico de cada voz, sacado de los ataques completos.
    val full = groups.filter { it.size >= k }
    val mean = DoubleArray(k) { v ->
        if (full.isEmpty()) sorted.map { it.pitch }.average() + (k / 2.0 - v) * 5
        else full.map { g -> g[if (v == k - 1) g.lastIndex else v].pitch }.average()
    }
    val out = Array(k) { ArrayList<Note>() }
    for (g in groups) {
        val t = g[0].startMs
        var free = (0 until k).filter { v -> out[v].lastOrNull().let { it == null || it.endMs <= t + tolerance(it) } }
        // Si entran más notas que voces libres, se corta la voz que esté más cerca de terminar.
        if (free.size < g.size && free.size < k) {
            val busy = (0 until k).filter { it !in free }.sortedBy { out[it].last().endMs }
            val need = minOf(g.size, k) - free.size
            val steal = if (free.isEmpty()) busy.take(maxOf(1, need)) else busy.filter { out[it].last().let { n -> n.endMs - t < (n.endMs - n.startMs) / 2 } }.take(need)
            for (v in steal) { val n = out[v].last(); out[v][out[v].lastIndex] = n.copy(endMs = maxOf(n.startMs + 1, t)) }
            free = (free + steal).sorted()
        }
        if (free.isEmpty()) continue
        val pick = choose(g, free, k, out, mean, t)
        val lyric = g.firstNotNullOfOrNull { it.lyric }
        val newLine = g.any { it.newLine }
        free.forEachIndexed { x, v ->
            out[v].lastOrNull()?.let { n -> if (n.endMs > t) out[v][out[v].lastIndex] = n.copy(endMs = maxOf(n.startMs + 1, t)) }
            out[v] += g[pick[x]].copy(lyric = lyric, newLine = newLine)
        }
    }
    return out.mapIndexed { v, notes -> line(part, v, notes) }
}

private fun tolerance(n: Note) = minOf(80, (n.endMs - n.startMs) / 4)

private fun line(part: Part, v: Int, notes: List<Note>) = Part("${part.id}-${v + 1}", "${part.name} ${v + 1}", notes)

private fun topLine(sorted: List<Note>): List<Note> {
    val out = ArrayList<Note>()
    for (n in sorted) {
        val last = out.lastOrNull()
        if (last != null && n.startMs - last.startMs <= ONSET_MS) {
            if (n.pitch > last.pitch) out[out.lastIndex] = n.copy(lyric = n.lyric ?: last.lyric, newLine = n.newLine || last.newLine)
            else if (last.lyric == null && n.lyric != null) out[out.lastIndex] = last.copy(lyric = n.lyric, newLine = last.newLine || n.newLine)
            continue
        }
        if (last != null && last.endMs > n.startMs + tolerance(last)) {
            if (n.pitch < last.pitch) continue
        }
        if (last != null && last.endMs > n.startMs) out[out.lastIndex] = last.copy(endMs = n.startMs)
        out += n
    }
    return out
}

/** Índice de nota (de aguda a grave) para cada voz libre, sin cruces y con el menor movimiento posible. */
private fun choose(g: List<Note>, free: List<Int>, k: Int, out: Array<ArrayList<Note>>, mean: DoubleArray, t: Int): IntArray {
    val distinct = minOf(g.size, free.size)
    val cur = IntArray(free.size)
    var best = cur.copyOf()
    var bestCost = Double.MAX_VALUE
    fun cost(): Double {
        var c = 0.0
        for (x in free.indices) {
            val v = free[x]
            val p = g[cur[x]].pitch
            val prev = out[v].lastOrNull()
            if (prev != null) c += abs(p - prev.pitch) * (if (t - prev.endMs > 1500) 0.4 else 1.0)
            c += 0.35 * abs(p - mean[v])
            for (o in 0 until k) if (o !in free) {
                val h = out[o].last()
                if (h.endMs > t && (o < v && h.pitch < p || o > v && h.pitch > p)) c += 20
            }
        }
        // La nota más aguda y la más grave no se pierden.
        if (free.first() == 0 && cur.first() != 0) c += 30
        if (free.last() == k - 1 && cur.last() != g.lastIndex) c += 15
        return c
    }
    fun rec(x: Int, from: Int, used: Int) {
        if (x == free.size) {
            if (used == distinct) { val c = cost(); if (c < bestCost) { bestCost = c; best = cur.copyOf() } }
            return
        }
        for (n in from until g.size) {
            cur[x] = n
            rec(x + 1, n, if (x > 0 && cur[x - 1] == n) used else used + 1)
        }
    }
    rec(0, 0, 0)
    return best
}
