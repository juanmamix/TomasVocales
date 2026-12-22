package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.Part

/** Un pedazo de canción que vale la pena cantar. [voices]: cuántas voces distintas suenan juntas la mayor parte del tiempo. */
data class FragmentIdea(val startMs: Int, val endMs: Int, val voices: Int, val peak: Int, val title: String) {
    val lengthMs get() = endMs - startMs
}

/**
 * Busca los tramos donde más voces cantan A LA VEZ, cortados donde se respira: que no quede nadie con una
 * nota partida. Dos voces en unísono cuentan como una y pico: lo que interesa es la armonía.
 */
object Fragments {
    private const val STEP = 50

    /** Voces distintas sonando en cada paso de 50 ms. */
    fun density(parts: List<Part>, endMs: Int): FloatArray {
        val n = endMs / STEP + 1
        val out = FloatArray(n)
        val pitch = Array(parts.size) { ByteArray(n) }
        parts.forEachIndexed { i, p -> for (k in p.notes) for (t in k.startMs / STEP until minOf(n, (k.endMs + STEP - 1) / STEP)) pitch[i][t] = k.pitch.toByte() }
        val seen = HashSet<Byte>()
        for (t in 0 until n) {
            seen.clear(); var total = 0
            for (i in parts.indices) { val q = pitch[i][t]; if (q > 0) { total++; seen += q } }
            out[t] = seen.size + .25f * (total - seen.size)
        }
        return out
    }

    fun suggest(parts: List<Part>, beats: List<Beat> = emptyList(), minMs: Int = 8_000, maxMs: Int = 40_000, count: Int = 5): List<FragmentIdea> {
        val ps = parts.filter { it.notes.isNotEmpty() }
        if (ps.size < 2) return emptyList()
        val end = ps.maxOf { p -> p.notes.maxOf { it.endMs } }
        val d = density(ps, end); val n = d.size
        if (d.max() < 2f) return emptyList()
        val sum = FloatArray(n + 1); for (i in 0 until n) sum[i + 1] = sum[i] + d[i]
        // Notas que cada corte partiría al medio (con 60 ms de tolerancia: el MIDI humano no es exacto).
        val cut = IntArray(n + 1)
        for (p in ps) for (k in p.notes) for (t in (k.startMs + 60) / STEP + 1..(k.endMs - 60) / STEP) if (t in cut.indices) cut[t]++
        val downs = beats.filter { it.downbeat }.map { it.ms / STEP }.toHashSet()
        // Los renglones los marca la voz que más letra canta: en un coral, las demás llegan antes o después.
        val lead = ps.maxBy { p -> p.notes.count { it.lyric != null } }
        val lineStarts = lead.notes.filter { it.newLine }.map { it.startMs / STEP }.toHashSet()
        // Arrancar en la mitad de una palabra, o cortarla, suena a error.
        val midStart = HashSet<Int>(); val midEnd = HashSet<Int>()
        for (p in ps) { val l = p.notes.filter { it.lyric != null }; for (i in l.indices) { if (l[i].lyric!!.trimEnd().endsWith("-")) { midEnd += (l[i].endMs + STEP - 1) / STEP; if (i + 1 < l.size) midStart += l[i + 1].startMs / STEP } } }
        val silent = BooleanArray(n + 1) { it >= n || d[it] == 0f }

        // Cada corte candidato, con lo que cuesta. Uno solo por cada medio segundo: el mejor.
        fun best(times: Collection<Int>, cost: (Int) -> Float) = times.filter { it in 0..n }.groupBy { it / 10 }.map { (_, l) -> l.minBy(cost) }.map { it to cost(it) }.filter { it.second < ps.size * .5f + 1.2f }.sortedBy { it.first }
        fun near(s: Set<Int>, t: Int, by: Int = 2) = (-by..by).any { t + it in s }
        val starts = best(ps.flatMap { p -> p.notes.map { it.startMs / STEP } }.toSet()) { t -> cut[t].toFloat() + (if (near(lineStarts, t)) 0f else 1f) + (if (t in midStart) 1.5f else 0f) + (if (t == 0 || silent[t - 1]) 0f else .3f) + (if (downs.isEmpty() || near(downs, t)) 0f else .15f) }
        val ends = best(ps.flatMap { p -> p.notes.map { (it.endMs + STEP - 1) / STEP } }.toSet()) { t -> cut[minOf(t, n)].toFloat() + (if (t >= n || silent[t] || near(lineStarts, t)) 0f else 1f) + (if (t in midEnd) 1.5f else 0f) }

        // Con letra, un tramo empieza donde empieza un renglón y termina donde termina otro.
        val byLine = lineStarts.size >= 3
        val from = if (byLine) starts.filter { near(lineStarts, it.first) } else starts
        val until = if (byLine) ends.filter { (t, _) -> t >= n || silent[t] || near(lineStarts, t, 5) } else ends
        return pick(from, until, d, sum, minMs, maxMs, count, ps, end).ifEmpty { if (byLine) pick(starts, ends, d, sum, minMs, maxMs, count, ps, end) else emptyList() }
    }

    private fun pick(starts: List<Pair<Int, Float>>, ends: List<Pair<Int, Float>>, d: FloatArray, sum: FloatArray, minMs: Int, maxMs: Int, count: Int, ps: List<Part>, end: Int): List<FragmentIdea> {
        val n = d.size
        class W(val a: Int, val b: Int, val s: Float)
        val all = ArrayList<W>()
        for ((a, ca) in starts) for ((b, cb) in ends) {
            val len = (b - a) * STEP
            if (len < minMs) continue
            if (len > maxMs) break
            val mean = (sum[minOf(b, n)] - sum[a]) / (b - a)
            // A igual cantidad de voces, mejor un largo de historia o reel (15 a 30 s) que uno mínimo.
            val size = if (len < 15_000) (15_000 - len) / 7_000f * .25f else if (len > 30_000) (len - 30_000) / 10_000f * .25f else 0f
            all += W(a, b, mean - .35f * (ca + cb) - size)
        }
        all.sortByDescending { it.s }
        val pick = ArrayList<W>()
        for (w in all) {
            if (pick.size == count) break
            if (pick.any { o -> minOf(o.b, w.b) - maxOf(o.a, w.a) > .3f * minOf(o.b - o.a, w.b - w.a) }) continue
            pick += w
        }
        return pick.map { w ->
            val inside = d.copyOfRange(w.a, minOf(w.b, n)).filter { it > 0 }.sorted()
            val typical = if (inside.isEmpty()) 0 else inside[inside.size / 2].toInt()
            FragmentIdea(w.a * STEP, minOf(w.b * STEP, end), typical, inside.lastOrNull()?.toInt() ?: 0, title(ps, w.a * STEP, w.b * STEP))
        }.filter { it.voices >= 2 }
    }

    /** Las primeras palabras que se cantan en el tramo; vacío si no hay letra. */
    fun title(parts: List<Part>, from: Int, to: Int): String {
        val p = parts.maxByOrNull { p -> p.notes.count { it.lyric != null && it.startMs in from - 60 until to } } ?: return ""
        val sb = StringBuilder()
        for (k in p.notes) {
            val l = k.lyric?.trim()?.ifEmpty { null } ?: continue
            if (k.startMs < from - 60 || k.startMs >= to) continue
            if (k.newLine && sb.length > 8) break
            sb.append(if (l.endsWith("-")) l.dropLast(1) else "$l ")
            if (sb.length > 26 && !l.endsWith("-")) { sb.append("…"); break }
        }
        return sb.toString().replace(Regex("[\\s,;.:]+…"), "…").trim().trimEnd(',', ';', '.', ':')
    }
}
