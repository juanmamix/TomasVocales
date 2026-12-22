package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score

/**
 * Repertorio incluido: un archivo de texto por pieza en resources/repertorio.
 *
 * Encabezado "clave: valor" y después la música, en un ABC reducido:
 *  - `S | F3G F2 D6 | ...`  renglón de música de la voz S (se pueden repetir; se van sumando). Las barras separan compases.
 *    Notas: C..B octava de Do4, c..b la de arriba, "," baja y "'" sube; ^ _ = alteraciones (valen hasta la barra);
 *    duración detrás (2, 3/2, /2) en unidades de `unidad`; z silencio; "-" liga con la nota siguiente de igual altura.
 *  - `S: No-che de paz,`  letra de la voz S: un renglón de letra por línea. "-" corta sílabas, "_" alarga una nota más,
 *    "~" une dos palabras en una nota. Las voces sin letra propia toman la de la voz indicada en `letra` por ataque simultáneo.
 *  - `S2: ...` segunda estrofa: la música se repite entera.
 *  - `copia: S > A 2 -12` canon: A repite a S dos compases después, transportada −12.
 */
internal object Repertorio {
    private val IDS = listOf(
        "noche-de-paz", "cucaracha", "adeste-fideles", "himno-alegria", "frere-jacques", "row-row-row", "amazing-grace", "greensleeves",
        "auld-lang-syne", "when-the-saints", "jingle-bells", "deck-the-halls", "joy-to-the-world", "god-rest-ye", "aloha-oe",
        "tallis-canon", "es-ist-ein-ros", "o-haupt", "jesu-meine-freude",
    )

    internal class Piece(val entry: CatalogEntry, val score: Score, val head: Map<String, String>, val bars: Map<String, List<Double>>)

    private val pieces: Map<String, Piece> by lazy { IDS.associateWith { load(it) } }
    val entries: List<CatalogEntry> by lazy { pieces.values.map { it.entry } }

    fun score(id: String): Score = piece(id).score
    fun piece(id: String): Piece = pieces[id] ?: throw IllegalArgumentException("No existe la pieza \"$id\" en el repertorio.")

    private fun load(id: String): Piece {
        val s = Repertorio::class.java.classLoader!!.getResourceAsStream("repertorio/$id.txt") ?: error("Falta repertorio/$id.txt")
        return parse(id, s.use { it.readBytes().toString(Charsets.UTF_8) })
    }

    private class N(val at: Double, var dur: Double, val pitch: Int?)
    private class V(val id: String, val name: String) {
        val music = StringBuilder()
        val lyrics = sortedMapOf<Int, ArrayList<String>>()
        var notes: List<N> = emptyList()
        /** Comienzo de cada compás, en negras. */
        var bars: List<Double> = emptyList()
        var total = 0.0
    }

    fun parse(id: String, text: String): Piece {
        val head = LinkedHashMap<String, String>()
        val voices = LinkedHashMap<String, V>()
        val copies = ArrayList<List<String>>()
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore("%").trim()
            if (line.isEmpty()) continue
            val m = Regex("""^([A-Z][a-z]?)(\d?)\s*([|:])\s*(.*)$""").find(line)
            if (m != null && voices.containsKey(m.groupValues[1])) {
                val v = voices[m.groupValues[1]]!!
                if (m.groupValues[3] == "|") v.music.append(m.groupValues[4]).append(" | ")
                else v.lyrics.getOrPut(m.groupValues[2].toIntOrNull() ?: 1) { ArrayList() } += m.groupValues[4]
                continue
            }
            val k = line.substringBefore(':').trim()
            val value = line.substringAfter(':').trim()
            if (k == "copia") { copies += value.split(Regex("[\\s>]+")); continue }
            head[k] = value
            if (k == "voces") value.split(',').forEach { x -> val (a, b) = x.trim().split(Regex("\\s+"), 2); voices[a] = V(a, b) }
        }
        fun h(k: String) = head[k] ?: error("$id: falta \"$k\"")
        val (num, den) = h("compas").split('/').map { it.toInt() }
        val barLen = num * 4.0 / den
        val unit = h("unidad").split('/').let { 4.0 * it[0].toDouble() / it[1].toDouble() }
        val pulse = h("pulso").split('/').let { 4.0 * it[0].toDouble() / it[1].toDouble() }
        val bpm = h("bpm").toInt()
        val msPerQuarter = 60000.0 / bpm / pulse

        for (v in voices.values) if (v.music.isNotEmpty()) readMusic(id, v, unit, keySignature(h("tono")))
        for (c in copies) {
            val (src, dst, bars) = c
            val a = voices[src]!!
            val b = voices[dst]!!
            val shift = bars.toInt() * barLen
            val tr = c.getOrNull(3)?.toInt() ?: 0
            b.notes = a.notes.filter { it.at + shift < a.total - 1e-9 }.map { N(it.at + shift, it.dur, it.pitch?.plus(tr)) }
            b.bars = a.bars
            b.total = a.total
            if (b.lyrics.isEmpty()) a.lyrics.forEach { (k, l) -> b.lyrics[k] = ArrayList(l) }
        }
        val lead = voices.values.first()
        val stanzas = voices.values.maxOf { it.lyrics.keys.maxOrNull() ?: 1 }
        fun ms(q: Double) = (q * msPerQuarter).ms()

        val textVoice = voices[head["letra"] ?: lead.id]!!
        val parts = voices.values.map { v ->
            val out = ArrayList<Note>()
            for (st in 1..stanzas) {
                val off = (st - 1) * lead.total
                val sung = v.notes.filter { it.pitch != null }
                val syl: Map<N, Pair<String, Boolean>> = if (v.lyrics.isNotEmpty()) lay(id, v, st) else {
                    follow(id, v, sung, lay(id, textVoice, st).entries.map { it.key.at to it.value })
                }
                for (n in sung) {
                    val a = ms(off + n.at)
                    val l = syl[n]
                    out += Note(a, ms(off + n.at + n.dur), n.pitch!!, 90, l?.first, l?.second ?: false)
                }
            }
            Part(v.id, v.name, out)
        }
        // Pulsos: la anacrusa se cuenta hacia atrás desde la primera barra.
        val beats = ArrayList<Beat>()
        for (st in 0 until stanzas) {
            val off = st * lead.total
            val b = lead.bars
            for (k in b.indices) {
                val end = b.getOrNull(k + 1) ?: lead.total
                val len = end - b[k]
                val pickup = k == 0 && len < barLen - 1e-9 && head["libre"] == null
                val first = if (pickup) { val r = len % pulse; if (r < 1e-9) 0.0 else r } else 0.0
                var p = first
                // Resto del último compás incompleto antes de repetir.
                while (p < len - 1e-9) { beats += Beat(ms(off + b[k] + p), p == 0.0 && !pickup); p += pulse }
            }
        }
        val endMs = ms(lead.total * stanzas)
        val entry = CatalogEntry(
            id, h("titulo"), h("autor"), h("idioma"), voices.values.map { it.name }, bpm, endMs, h("nivel").toInt(), h("derechos"),
            h("etiquetas").split(',').map { it.trim() },
        )
        return Piece(entry, Score(parts, beats, endMs), head, voices.mapValues { it.value.bars + it.value.total })
    }

    /**
     * Reparte la letra de la voz principal en otra voz: cada sílaba va en la primera nota que ataca antes de la sílaba siguiente;
     * si no hay ninguna (la voz viene ligada), en la última nota anterior que haya quedado sin sílaba.
     */
    private fun follow(id: String, v: V, sung: List<N>, from: List<Pair<Double, Pair<String, Boolean>>>): Map<N, Pair<String, Boolean>> {
        val out = LinkedHashMap<N, Pair<String, Boolean>>()
        for ((k, x) in from.withIndex()) {
            val (at, s) = x
            val next = from.getOrNull(k + 1)?.first ?: Double.MAX_VALUE
            val n = sung.firstOrNull { it.at > at - 1e-6 && it.at < next - 1e-6 && it !in out }
                ?: sung.lastOrNull { it.at < at && it.at + it.dur > at + 1e-6 && it !in out }
            checkNotNull(n) { "$id ${v.id}: la sílaba \"${s.first}\" (negra $at) no tiene nota" }
            out[n] = s
        }
        return out
    }

    private fun lay(id: String, v: V, stanza: Int): Map<N, Pair<String, Boolean>> {
        val out = LinkedHashMap<N, Pair<String, Boolean>>()
        val sung = v.notes.filter { it.pitch != null }
        var i = 0
        for (line in v.lyrics[stanza] ?: v.lyrics[1] ?: return out) {
            var first = true
            for (word in line.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
                val syl = Regex("[^-_]+|-|_").findAll(word).map { it.value }.toList()
                for ((k, s) in syl.withIndex()) {
                    if (s == "-") continue
                    check(i < sung.size) { "$id ${v.id}: sobran sílabas en \"$line\"" }
                    if (s == "_") { i++; continue }
                    val goes = syl.drop(k + 1).any { it != "-" && it != "_" }
                    out[sung[i]] = (s.replace('~', ' ') + if (goes) "-" else "") to first
                    first = false
                    i++
                }
            }
        }
        check(i == sung.size) { "$id ${v.id} estrofa $stanza: ${sung.size - i} notas sin letra" }
        return out
    }

    private fun keySignature(key: String): Map<Char, Int> {
        val n = mapOf("C" to 0, "G" to 1, "D" to 2, "A" to 3, "E" to 4, "B" to 5, "F#" to 6, "F" to -1, "Bb" to -2, "Eb" to -3, "Ab" to -4, "Db" to -5)[key]
            ?: error("Tono desconocido: $key")
        return if (n >= 0) "FCGDAEB".take(n).associateWith { 1 } else "BEADGCF".take(-n).associateWith { -1 }
    }

    private val TOKEN = Regex("""\||([\^_=]*)([A-Ga-gz])([,']*)(\d*)(/+\d*)?(-?)""")

    private fun readMusic(id: String, v: V, unit: Double, key: Map<Char, Int>) {
        val notes = ArrayList<N>()
        val bars = arrayListOf(0.0)
        val local = HashMap<String, Int>()
        var at = 0.0
        var tie: N? = null
        val src = v.music.toString().replace(Regex("[()\\s]+"), " ")
        var pos = 0
        for (m in TOKEN.findAll(src)) {
            check(src.substring(pos, m.range.first).isBlank()) { "$id ${v.id}: no entiendo \"${src.substring(pos, m.range.first)}\"" }
            pos = m.range.last + 1
            if (m.value == "|") {
                local.clear()
                if (at > bars.last() + 1e-9) bars += at
                continue
            }
            val (acc, letter, oct, up, down, link) = m.destructured
            val d = (up.toIntOrNull() ?: 1).toDouble() / (if (down.isEmpty()) 1 else down.trimStart('/').toIntOrNull() ?: (1 shl down.length))
            val dur = d * unit
            var pitch: Int? = null
            if (letter != "z") {
                val c = letter[0].uppercaseChar()
                val octave = (if (letter[0].isLowerCase()) 1 else 0) + oct.count { it == '\'' } - oct.count { it == ',' }
                val slot = "$c$octave"
                if (acc.isNotEmpty()) local[slot] = acc.count { it == '^' } - acc.count { it == '_' }
                val step = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11)[c]!!
                // La ligadura a través de la barra conserva la alteración.
                val held = tie?.takeIf { it.pitch != null && Math.floorMod(it.pitch - 60 - 12 * octave, 12).let { p -> p == Math.floorMod(step + 1, 12) || p == Math.floorMod(step - 1, 12) || p == step } && acc.isEmpty() }
                pitch = held?.pitch ?: (60 + 12 * octave + step + (local[slot] ?: key[c] ?: 0))
            }
            val t = tie
            if (t != null && t.pitch == pitch) { t.dur += dur; if (link.isEmpty()) tie = null } else {
                check(t == null) { "$id ${v.id}: ligadura a otra altura en ${m.value}" }
                val n = N(at, dur, pitch)
                notes += n
                tie = if (link.isNotEmpty()) n else null
            }
            at += dur
        }
        check(src.substring(pos).isBlank()) { "$id ${v.id}: no entiendo \"${src.substring(pos)}\"" }
        if (bars.last() >= at - 1e-9) bars.removeAt(bars.lastIndex)
        v.notes = notes
        v.bars = bars
        v.total = at
    }
}
