package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Score

/** Nombre del acorde que suena en cada momento (cifrado americano con inversión), para revisar la armonía. */
internal object Acordes {
    private val names = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val shapes = linkedMapOf(
        "" to setOf(0, 4, 7), "m" to setOf(0, 3, 7), "7" to setOf(0, 4, 7, 10), "dim" to setOf(0, 3, 6), "m7" to setOf(0, 3, 7, 10),
        "maj7" to setOf(0, 4, 7, 11), "m7b5" to setOf(0, 3, 6, 10), "dim7" to setOf(0, 3, 6, 9), "7(no5)" to setOf(0, 4, 10), "m7(no5)" to setOf(0, 3, 10),
        "maj7(no5)" to setOf(0, 4, 11), "5" to setOf(0, 7), "(3)" to setOf(0, 4), "(m3)" to setOf(0, 3),
    )

    fun name(pitches: List<Int>): String {
        if (pitches.isEmpty()) return "-"
        val pcs = pitches.map { it % 12 }.toSet()
        val bass = pitches.min() % 12
        if (pcs.size == 1) return names[bass] + "·"
        for (root in listOf(bass) + (0..11)) for ((n, s) in shapes) if (s.map { (it + root) % 12 }.toSet() == pcs) return names[root] + n + if (root != bass) "/" + names[bass] else ""
        return "?" + pcs.joinToString("") { names[it] }
    }

    fun at(s: Score, ms: Int) = name(s.parts.mapNotNull { p -> p.notes.lastOrNull { it.startMs <= ms && it.endMs > ms }?.pitch })
}

fun main(args: Array<String>) {
    for (e in Catalog.entries()) {
        if (args.isNotEmpty() && e.id !in args) continue
        val s = Catalog.score(e.id)
        println("== ${e.id}")
        println(s.beats.joinToString("") { (if (it.downbeat) "| " else "") + Acordes.at(s, it.ms + 3) + " " })
    }
}
