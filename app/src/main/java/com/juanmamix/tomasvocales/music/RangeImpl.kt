package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.VocalRange
import kotlin.math.abs

private val NAMES = listOf("Do", "Do#", "Re", "Re#", "Mi", "Fa", "Fa#", "Sol", "Sol#", "La", "La#", "Si")

internal fun noteName(midi: Int): String = NAMES[Math.floorMod(midi, 12)] + (Math.floorDiv(midi, 12) - 1)

internal fun fractionIn(part: Part, transpose: Int, low: Int, high: Int): Float {
    var total = 0L
    var inside = 0L
    for (n in part.notes) {
        val d = maxOf(1, n.endMs - n.startMs)
        total += d
        if (n.pitch + transpose in low..high) inside += d
    }
    return if (total == 0L) 1f else (inside.toDouble() / total).toFloat()
}

private const val MAX_T = 11
private const val MAX_O = 2
private const val SHIFTS = MAX_O * 2 + 1

/** Duración por altura, para no recorrer las notas en cada combinación. */
private class Profile(val part: Part) {
    val hist = LongArray(128)
    var total = 0L
    init { for (n in part.notes) { val d = maxOf(1, n.endMs - n.startMs).toLong(); hist[n.pitch.coerceIn(0, 127)] += d; total += d } }
    val mean = if (total == 0L) 0.0 else hist.indices.sumOf { it * hist[it].toDouble() } / total
}

/** Duración total de cada intervalo (alto − bajo) entre dos partes que suenan a la vez. */
private fun intervals(a: Part, b: Part): Map<Int, Long> {
    val out = HashMap<Int, Long>()
    val x = a.notes.sortedBy { it.startMs }
    val y = b.notes.sortedBy { it.startMs }
    var j0 = 0
    for (n in x) {
        while (j0 < y.size && y[j0].endMs <= n.startMs) j0++
        var j = j0
        while (j < y.size && y[j].startMs < n.endMs) {
            val o = minOf(n.endMs, y[j].endMs) - maxOf(n.startMs, y[j].startMs)
            if (o > 0) out.merge(n.pitch - y[j].pitch, o.toLong(), Long::plus)
            j++
        }
    }
    return out
}

internal fun suggestFit(parts: List<Part>, range: VocalRange): FitSuggestion {
    val live = parts.filter { it.notes.isNotEmpty() }
    val cl = range.comfortLow.coerceAtLeast(range.low)
    val ch = range.comfortHigh.coerceAtMost(range.high)
    fun weighted(lo: Int, hi: Int, shift: (Part) -> Int): Float {
        val total = live.sumOf { p -> p.notes.sumOf { maxOf(1, it.endMs - it.startMs).toLong() } }
        if (total == 0L) return 1f
        return live.sumOf { p ->
            fractionIn(p, shift(p), lo, hi).toDouble() * p.notes.sumOf { maxOf(1, it.endMs - it.startMs).toLong() }
        }.div(total).toFloat()
    }
    if (live.isEmpty()) return FitSuggestion(0, parts.associate { it.id to 0 }, 1f, 1f, 1f, 1f, emptyList())

    val prof = live.map(::Profile)
    val all = prof.sumOf { it.total }.toDouble()
    // Las partes graves van después; el "cruce" se mide contra el orden original.
    val order = prof.indices.sortedByDescending { prof[it].mean }
    val pairs = ArrayList<Triple<Int, Int, Map<Int, Long>>>()
    for (a in order.indices) for (b in a + 1 until order.size) {
        if (prof[order[a]].mean - prof[order[b]].mean > 0.5) pairs += Triple(order[a], order[b], intervals(live[order[a]], live[order[b]]))
    }
    val pairTotal = pairs.sumOf { it.third.values.sum() }.toDouble().coerceAtLeast(1.0)

    /** Puntaje de una parte sola con corrimiento total s. */
    fun own(p: Profile, s: Int): Double {
        var u = 0.0
        var out = false
        for (k in p.hist.indices) {
            val d = p.hist[k]
            if (d == 0L) continue
            val q = k + s
            u += d * when {
                q in cl..ch -> 5.0
                q in range.low..range.high -> 4.0
                else -> { out = true; -0.15 * minOf(24, if (q < range.low) range.low - q else q - range.high) }
            }
        }
        // Una sola nota incantable arruina la voz aunque dure poco.
        return u / all - if (out) 0.35 / prof.size else 0.0
    }

    val ownTable = prof.map { p -> DoubleArray(2 * (MAX_T + 12 * MAX_O) + 1) { own(p, it - (MAX_T + 12 * MAX_O)) } }
    fun ownAt(p: Int, t: Int, o: Int) = ownTable[p][t + 12 * o + MAX_T + 12 * MAX_O] - 0.06 * abs(o) / prof.size
    // Cruce de un par según la diferencia de octavas entre ambas.
    val crossTable = pairs.map { (_, _, iv) ->
        DoubleArray(2 * SHIFTS - 1) { k ->
            val rel = 12 * (k - (SHIFTS - 1))
            iv.entries.sumOf { (d, ms) -> if (d >= 0 && d + rel < 0) ms.toDouble() else 0.0 } / pairTotal
        }
    }
    fun crossing(o: IntArray): Double {
        var c = 0.0
        for ((k, p) in pairs.withIndex()) c += crossTable[k][o[p.first] - o[p.second] + SHIFTS - 1]
        return 0.6 * c
    }
    fun value(t: Int, o: IntArray) = o.indices.sumOf { ownAt(it, t, o[it]) } - crossing(o) - 0.012 * abs(t)

    var bestT = 0
    var bestO = IntArray(live.size)
    var best = value(0, bestO)
    fun offer(t: Int, o: IntArray) {
        val v = value(t, o)
        if (v > best + 1e-9) { best = v; bestT = t; bestO = o.copyOf() }
    }
    val ts = (0..MAX_T).flatMap { if (it == 0) listOf(0) else listOf(-it, it) }
    for (t in ts) {
        if (live.size <= 4) {
            val o = IntArray(live.size) { -MAX_O }
            while (true) {
                offer(t, o)
                var k = 0
                while (k < o.size && o[k] == MAX_O) { o[k] = -MAX_O; k++ }
                if (k == o.size) break
                o[k]++
            }
        } else {
            // Muchas partes: cada una a su mejor octava y después mejoras de a una.
            val o = IntArray(live.size) { p -> (-MAX_O..MAX_O).sortedBy { abs(it) }.maxByOrNull { ownAt(p, t, it) }!! }
            repeat(6) {
                var moved = false
                for (p in o.indices) {
                    val keep = o[p]
                    var bv = value(t, o); var bo = keep
                    for (x in -MAX_O..MAX_O) { o[p] = x; val v = value(t, o); if (v > bv + 1e-9) { bv = v; bo = x } }
                    o[p] = bo
                    if (bo != keep) moved = true
                }
                if (!moved) return@repeat
            }
            offer(t, o)
        }
    }
    val shifts = live.indices.associate { live[it].id to bestO[it] }
    fun total(p: Part) = bestT + 12 * (shifts[p.id] ?: 0)
    return FitSuggestion(
        transpose = bestT,
        octaveShifts = parts.associate { it.id to (shifts[it.id] ?: 0) },
        comfortBefore = weighted(cl, ch) { 0 }, comfortAfter = weighted(cl, ch, ::total),
        inRangeBefore = weighted(range.low, range.high) { 0 }, inRangeAfter = weighted(range.low, range.high, ::total),
        stillOut = live.filter { p -> p.notes.any { it.pitch + total(p) !in range.low..range.high } }.map { it.id },
    )
}

internal fun tuningScore(part: Part, transpose: Int, curve: List<Pair<Int, Float>>, fromMs: Int, toMs: Int): Int? {
    val notes = part.notes.filter { it.startMs < toMs && it.endMs > fromMs }.sortedBy { it.startMs }
    if (notes.isEmpty()) return null
    val pts = curve.sortedBy { it.first }
    val hops = pts.zipWithNext { a, b -> b.first - a.first }.filter { it > 0 }.sorted()
    val hop = if (hops.isEmpty()) 10.0 else hops[hops.size / 2].toDouble()
    var good = 0.0
    var total = 0.0
    for (n in notes) {
        // El ataque y el final de cada nota no cuentan: ahí están los portamentos y las consonantes.
        val d = n.endMs - n.startMs
        val a = maxOf(fromMs, n.startMs + minOf(60, d / 5))
        val b = minOf(toMs, n.endMs - minOf(40, d / 8))
        if (b <= a) continue
        var i = pts.binarySearch { it.first.compareTo(a) }.let { if (it < 0) -it - 1 else it }
        var voiced = 0
        var ok = 0
        while (i < pts.size && pts[i].first < b) {
            val m = pts[i].second
            if (m.isFinite() && m > 0f) {
                voiced++
                val diff = Math.floorMod(Math.round((m - n.pitch - transpose) * 100.0), 1200L).toInt()
                if (diff <= 50 || diff >= 1150) ok++
            }
            i++
        }
        // Se toleran consonantes y respiraciones (hasta 40 % sin altura); más silencio que eso baja el puntaje.
        val den = maxOf(voiced.toDouble(), 0.6 * (b - a) / hop, 1.0)
        good += ok / den * (b - a)
        total += b - a
    }
    return if (total <= 0.0) null else Math.round(100 * good / total).toInt().coerceIn(0, 100)
}
