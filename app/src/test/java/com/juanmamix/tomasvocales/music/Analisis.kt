package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score

/** Controles de escritura coral sobre una partitura ya armada: paralelas, cruces, disonancias. */
internal object Analisis {
    class Hallazgo(val tipo: String, val ms: Int, val texto: String) {
        override fun toString() = "$tipo @${ms}ms $texto"
    }

    private val CHORDS: Set<Set<Int>> = run {
        val shapes = listOf(
            listOf(0, 4, 7), listOf(0, 3, 7), listOf(0, 3, 6), listOf(0, 4, 7, 10), listOf(0, 3, 7, 10), listOf(0, 4, 7, 11),
            listOf(0, 3, 6, 10), listOf(0, 3, 6, 9),
        )
        val out = HashSet<Set<Int>>()
        for (r in 0..11) for (s in shapes) {
            out += s.map { (it + r) % 12 }.toSet()
            if (s.size == 4) out += listOf(s[0], s[1], s[3]).map { (it + r) % 12 }.toSet() // séptima sin quinta
            if (s.size == 4) out += listOf(s[0], s[2], s[3]).map { (it + r) % 12 }.toSet() // séptima sin tercera
            out += listOf(s[0], s[2]).map { (it + r) % 12 }.toSet()
            out += listOf(s[0], s[1]).map { (it + r) % 12 }.toSet()
            if (s.size == 4) out += listOf(s[0], s[3]).map { (it + r) % 12 }.toSet()
        }
        out += (0..11).map { setOf(it) }
        out
    }

    private fun at(p: List<Note>, ms: Int) = p.lastOrNull { it.startMs <= ms && it.endMs > ms }

    fun paralelas(score: Score, contrary: Boolean = false): List<Hallazgo> {
        val out = ArrayList<Hallazgo>()
        val ps = score.parts
        for (a in ps.indices) for (b in a + 1 until ps.size) {
            val x = ps[a].notes
            val y = ps[b].notes
            val times = (x.map { it.startMs } + y.map { it.startMs }).distinct().sorted()
            for ((t0, t1) in times.zipWithNext()) {
                val x0 = at(x, t0) ?: continue; val y0 = at(y, t0) ?: continue
                val x1 = at(x, t1) ?: continue; val y1 = at(y, t1) ?: continue
                if (x0.pitch == x1.pitch || y0.pitch == y1.pitch) continue
                // Un silencio de respiración corta el enlace.
                if (x0 !== x1 && x1.startMs - x0.endMs > 60 || y0 !== y1 && y1.startMs - y0.endMs > 60) continue
                val i0 = Math.floorMod(x0.pitch - y0.pitch, 12)
                val i1 = Math.floorMod(x1.pitch - y1.pitch, 12)
                if (i0 != i1 || i0 != 0 && i0 != 7) continue
                val same = (x1.pitch > x0.pitch) == (y1.pitch > y0.pitch)
                if (same || contrary) out += Hallazgo(
                    if (same) "paralelas" else "antiparalelas", t1,
                    "${ps[a].id}-${ps[b].id} ${if (i0 == 0) "8ª" else "5ª"}: ${NoteNames.of(x0.pitch)}/${NoteNames.of(y0.pitch)} → ${NoteNames.of(x1.pitch)}/${NoteNames.of(y1.pitch)}",
                )
            }
        }
        return out
    }

    fun cruces(score: Score): List<Hallazgo> {
        val out = ArrayList<Hallazgo>()
        for ((a, b) in score.parts.zipWithNext()) for (t in (a.notes + b.notes).map { it.startMs }.distinct().sorted()) {
            val x = at(a.notes, t) ?: continue
            val y = at(b.notes, t) ?: continue
            if (x.pitch < y.pitch) out += Hallazgo("cruce", t, "${a.id} ${NoteNames.of(x.pitch)} debajo de ${b.id} ${NoteNames.of(y.pitch)}")
        }
        return out
    }

    /** En cada pulso: o suena un acorde conocido, o las notas extrañas vienen preparadas o se mueven por grado conjunto. */
    fun disonancias(score: Score, onlyDownbeats: Boolean = false): List<Hallazgo> {
        val out = ArrayList<Hallazgo>()
        for (b in score.beats) {
            if (onlyDownbeats && !b.downbeat) continue
            val now = score.parts.mapNotNull { p -> at(p.notes, b.ms + 1)?.let { p to it } }
            if (now.size < 2) continue
            if (now.map { it.second.pitch % 12 }.toSet() in CHORDS) continue
            val ok = (1 until (1 shl now.size)).any { mask ->
                val extra = now.filterIndexed { i, _ -> mask shr i and 1 == 1 }
                val rest = now.filterIndexed { i, _ -> mask shr i and 1 == 0 }
                extra.size <= 2 && rest.size >= 2 && rest.map { it.second.pitch % 12 }.toSet() in CHORDS && extra.all { (p, n) -> justified(p, n, b.ms) }
            }
            if (!ok) out += Hallazgo("disonancia", b.ms, now.joinToString(" ") { NoteNames.of(it.second.pitch) })
        }
        return out
    }

    private fun justified(p: Part, n: Note, beat: Int): Boolean {
        val i = p.notes.indexOf(n)
        val prev = p.notes.getOrNull(i - 1)
        val next = p.notes.getOrNull(i + 1)
        val prepared = n.startMs < beat - 5 || prev != null && prev.pitch == n.pitch
        val stepIn = prev != null && kotlin.math.abs(prev.pitch - n.pitch) <= 2
        val stepOut = next != null && kotlin.math.abs(next.pitch - n.pitch) <= 2
        return stepOut && (prepared || stepIn || next!!.pitch < n.pitch) || prepared && stepIn
    }

    fun rangos(score: Score, limits: Map<String, IntRange>): List<Hallazgo> = score.parts.flatMap { p ->
        val r = limits[p.name] ?: (48..79)
        p.notes.filter { it.pitch !in r }.map { Hallazgo("rango", it.startMs, "${p.name} ${NoteNames.of(it.pitch)}") }
    }

    /** Saltos difíciles: séptimas, novenas y tritonos. */
    fun saltos(score: Score): List<Hallazgo> = score.parts.flatMap { p ->
        p.notes.zipWithNext().filter { (a, b) -> b.startMs - a.endMs < 200 && kotlin.math.abs(a.pitch - b.pitch).let { it == 6 || it == 10 || it == 11 || it > 12 } }
            .map { (a, b) -> Hallazgo("salto", b.startMs, "${p.id} ${NoteNames.of(a.pitch)} → ${NoteNames.of(b.pitch)}") }
    }
}

internal val RANGOS = mapOf("Soprano" to 58..79, "Contralto" to 55..74, "Tenor" to 48..69, "Bajo" to 41..62)

/** Informe por consola para revisar el repertorio a mano. */
fun main() {
    for (e in Catalog.entries()) {
        val p = Repertorio.piece(e.id)
        val s = p.score
        val q = 60000.0 / e.bpm
        println("== ${e.id} ${e.durationMs / 1000}s bpm ${e.bpm} compases ${p.bars.values.first().size - 1} " + s.parts.joinToString { x -> "${x.id}:${NoteNames.of(x.notes.minOf { it.pitch })}–${NoteNames.of(x.notes.maxOf { it.pitch })}" })
        fun pos(ms: Int): String { val d = s.beats.filter { it.downbeat && it.ms <= ms + 2 }; return "c${d.size}+${"%.2f".format((ms - (d.lastOrNull()?.ms ?: 0)) / q)}" }
        for (h in (if ("canon" in e.tags && "T" !in p.bars) emptyList() else Analisis.paralelas(s, true) + Analisis.cruces(s)) + Analisis.disonancias(s) + Analisis.rangos(s, RANGOS) + Analisis.saltos(s)) println("   ${pos(h.ms)} $h")
        val lens = p.bars.values.first().zipWithNext { a, b -> b - a }
        println("   compases: " + lens.groupingBy { it }.eachCount())
    }
}
