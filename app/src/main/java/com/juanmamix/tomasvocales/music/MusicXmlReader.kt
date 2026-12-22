package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.Note
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

private const val MAX_XML = 64 shl 20

internal fun unzipMxl(bytes: ByteArray): ByteArray {
    val files = LinkedHashMap<String, ByteArray>()
    var total = 0
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val e = zip.nextEntry ?: break
            if (e.isDirectory || !Regex("(?i).*\\.(xml|musicxml)").matches(e.name)) continue
            val o = ByteArrayOutputStream()
            val buf = ByteArray(16384)
            while (true) {
                val n = zip.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_XML) throw ScoreImportException("La partitura es demasiado grande.")
                o.write(buf, 0, n)
            }
            files[e.name] = o.toByteArray()
        }
    }
    val root = files["META-INF/container.xml"]?.let { runCatching { parseXml(it).all("rootfile").firstOrNull()?.attr("full-path") }.getOrNull() }
    return files[root] ?: files.entries.firstOrNull { !it.key.startsWith("META-INF") }?.value
        ?: throw ScoreImportException("El archivo comprimido no trae una partitura MusicXML adentro.")
}

/** Árbol mínimo: alcanza para MusicXML y no depende de nada que falte en Android. */
private class Node(val name: String, private val attrs: Map<String, String>) {
    val kids = ArrayList<Node>(4)
    val sb = StringBuilder()
    val text get() = sb.toString().trim()
    fun attr(n: String) = attrs[n]
    fun kid(n: String) = kids.firstOrNull { it.name == n }
    fun kids(n: String) = kids.filter { it.name == n }
    fun value(n: String) = kid(n)?.text
    fun int(n: String) = value(n)?.toDoubleOrNull()?.toInt()
    fun all(n: String): List<Node> = kids.flatMap { (if (it.name == n) listOf(it) else emptyList()) + it.all(n) }
    fun with(more: List<Node>) = Node(name, attrs).also { it.kids += more }
    fun attrsMap() = attrs
}

private fun parseXml(bytes: ByteArray): Node {
    val stack = ArrayList<Node>()
    var root: Node? = null
    val handler = object : DefaultHandler() {
        // El DOCTYPE de MusicXML apunta a una DTD en internet: nunca se sale a buscarla.
        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
        override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) {
            val map = if (a.length == 0) emptyMap() else HashMap<String, String>().also { m -> for (i in 0 until a.length) m[a.getQName(i).ifEmpty { a.getLocalName(i) }] = a.getValue(i) }
            val n = Node((qName?.ifEmpty { localName } ?: localName).orEmpty().substringAfter(':'), map)
            if (stack.isEmpty()) root = n else stack.last().kids += n
            stack += n
        }
        override fun characters(ch: CharArray, start: Int, length: Int) { stack.lastOrNull()?.sb?.append(ch, start, length) }
        override fun endElement(uri: String?, localName: String?, qName: String?) { stack.removeAt(stack.lastIndex) }
    }
    val f = SAXParserFactory.newInstance()
    f.isNamespaceAware = false
    f.isValidating = false
    for (x in listOf(
        "http://apache.org/xml/features/nonvalidating/load-external-dtd",
        "http://xml.org/sax/features/external-general-entities",
        "http://xml.org/sax/features/external-parameter-entities",
    )) runCatching { f.setFeature(x, false) }
    try {
        f.newSAXParser().parse(InputSource(ByteArrayInputStream(bytes)), handler)
    } catch (e: Exception) {
        // Si el archivo llegó cortado pero ya hay compases, se usa lo que haya.
        if (root?.all("measure").orEmpty().size < 2) throw ScoreImportException("La partitura MusicXML está dañada o incompleta.", e)
    }
    return root ?: throw ScoreImportException("La partitura MusicXML está vacía.")
}

// ---------- Lectura ----------

private class XNote(
    val at: Long, val dur: Long, val pitch: Int, val voice: String, val staff: Int,
    val tieStart: Boolean, val tieStop: Boolean, val lyrics: Map<Int, Pair<String, Boolean>>, val chord: Boolean,
)

private class XMeasure {
    var length = 0L
    var nominal = 0L
    var num = 4
    var den = 4
    var implicit = false
    val notes = ArrayList<XNote>()
    val tempos = ArrayList<Pair<Long, Double>>()
    var forward = false
    var backward = 0
    var endingStart: Set<Int> = emptySet()
    var endingStop = false
    var segno = false; var coda = false; var fine = false
    var toCoda = false; var dalSegno = false; var daCapo = false
}

private class XPart(val name: String, val program: Int?, val percussion: Boolean, val measures: List<XMeasure>)

private fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)

internal fun readMusicXml(bytes: ByteArray): RawScore {
    var root = parseXml(bytes)
    if (root.name == "score-timewise") root = toPartwise(root)
    if (root.name != "score-partwise") throw ScoreImportException("Es un XML, pero no una partitura MusicXML.")

    var tpq = 1L
    for (d in root.all("divisions")) { val v = d.text.toDoubleOrNull()?.toLong() ?: continue; if (v > 0) tpq = tpq / gcd(tpq, v) * v }
    while (tpq % 24 != 0L) tpq *= if (tpq % 8 != 0L) 2 else 3

    val listed = root.kid("part-list")?.kids("score-part").orEmpty().associateBy { it.attr("id") }
    val parts = root.kids("part").map { p -> readPart(p, listed[p.attr("id")], tpq) }
    if (parts.isEmpty()) throw ScoreImportException("La partitura no tiene partes.")

    // Largo de cada compás: el más largo entre las partes (así funciona la anacrusa).
    val count = parts.maxOf { it.measures.size }
    val bars = List(count) { i ->
        val all = parts.mapNotNull { it.measures.getOrNull(i) }
        XMeasure().also { m ->
            val lead = all.maxByOrNull { it.length }!!
            m.num = lead.num; m.den = lead.den; m.nominal = lead.nominal
            m.length = lead.length.takeIf { it > 0 } ?: lead.nominal
            m.implicit = all.any { it.implicit }
            all.forEach { m.tempos += it.tempos }
            m.forward = all.any { it.forward }
            m.backward = all.maxOf { it.backward }
            m.endingStart = all.firstOrNull { it.endingStart.isNotEmpty() }?.endingStart.orEmpty()
            m.endingStop = all.any { it.endingStop }
            m.segno = all.any { it.segno }; m.coda = all.any { it.coda }; m.fine = all.any { it.fine }
            m.toCoda = all.any { it.toCoda }; m.dalSegno = all.any { it.dalSegno }; m.daCapo = all.any { it.daCapo }
        }
    }
    val sequence = unroll(bars)

    // Posición de cada compás ya desplegado, tempo y pulsos.
    val starts = LongArray(sequence.size + 1)
    for (i in sequence.indices) starts[i + 1] = starts[i] + bars[sequence[i]].length
    val tempo = sequence.flatMapIndexed { i, b -> bars[b].tempos.map { (o, q) -> starts[i] + o to q } }.sortedBy { it.first }
    class Seg(val tick: Long, val ms: Double, val bpm: Double)
    val first = tempo.firstOrNull()?.takeIf { it.first <= bars[sequence[0]].length }?.second ?: 120.0
    val segs = arrayListOf(Seg(0, 0.0, first))
    for ((t, q) in tempo) {
        val l = segs.last()
        if (q == l.bpm) continue
        if (t == l.tick) segs[segs.lastIndex] = Seg(t, l.ms, q) else segs += Seg(t, l.ms + (t - l.tick) * 60000.0 / l.bpm / tpq, q)
    }
    fun ms(t: Long): Int { val s = segs.last { it.tick <= t || it === segs[0] }; return (s.ms + (t - s.tick) * 60000.0 / s.bpm / tpq).ms() }

    val beats = ArrayList<Beat>()
    var carry = 0L
    for ((i, b) in sequence.withIndex()) {
        val m = bars[b]
        val pulse = Math.round(pulseQuarters(m.num, m.den, segs.last { it.tick <= starts[i] || it === segs[0] }.bpm) * tpq)
        val offset = when {
            i == 0 && m.length < m.nominal -> m.nominal - m.length
            carry > 0 && m.length < m.nominal && carry + m.length <= m.nominal -> carry
            else -> 0L
        }
        var p = Math.floorMod(-offset, pulse)
        while (p < m.length) { beats += Beat(ms(starts[i] + p), offset + p == 0L); p += pulse }
        carry = if ((offset + m.length) < m.nominal) offset + m.length else 0L
    }

    val tracks = ArrayList<RawTrack>()
    for (p in parts) {
        val lines = voices(p)
        lines.forEachIndexed { k, key ->
            val notes = render(p, key, sequence, starts, ::ms)
            if (notes.isNotEmpty()) tracks += RawTrack(if (lines.size > 1) numbered(p.name, k + 1) else p.name, withLineBreaks(notes), p.percussion, p.program)
        }
    }
    val title = root.kid("work")?.value("work-title")?.takeIf { it.isNotBlank() } ?: root.value("movement-title")?.takeIf { it.isNotBlank() }
        ?: root.kids("credit").firstOrNull { c -> c.value("credit-type") == "title" }?.kid("credit-words")?.text
    return RawScore(title, tracks, beats, ms(starts.last()))
}

private fun numbered(name: String, n: Int) = if (name.isBlank()) "" else "$name $n"

private fun toPartwise(root: Node): Node {
    val parts = LinkedHashMap<String, Node>()
    for (m in root.kids("measure")) for (p in m.kids("part")) {
        parts.getOrPut(p.attr("id").orEmpty()) { Node("part", p.attrsMap()) }.kids += Node("measure", m.attrsMap()).with(p.kids)
    }
    return Node("score-partwise", root.attrsMap()).with(root.kids.filter { it.name != "measure" } + parts.values)
}

private fun readPart(p: Node, info: Node?, tpq: Long): XPart {
    var divisions = 1.0
    var num = 4
    var den = 4
    var transpose = 0
    var unpitched = 0
    var pitched = 0
    val measures = ArrayList<XMeasure>()
    for (mn in p.kids("measure")) {
        val m = XMeasure()
        m.implicit = mn.attr("implicit") == "yes"
        var cursor = 0L
        var lastStart = 0L
        fun ticks(v: String?) = Math.round((v?.toDoubleOrNull() ?: 0.0) * tpq / divisions)
        fun sound(s: Node, at: Long) {
            s.attr("tempo")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { m.tempos += at to it }
            if (s.attr("dacapo") == "yes") m.daCapo = true
            if (s.attr("dalsegno") != null) m.dalSegno = true
            if (s.attr("segno") != null) m.segno = true
            if (s.attr("coda") != null) m.coda = true
            if (s.attr("tocoda") != null) m.toCoda = true
            if (s.attr("fine") != null) m.fine = true
        }
        for (e in mn.kids) when (e.name) {
            "attributes" -> {
                e.value("divisions")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { divisions = it }
                e.kid("time")?.let { t ->
                    val b = t.kids("beats").sumOf { x -> x.text.split('+').sumOf { it.trim().toIntOrNull() ?: 0 } }
                    val bt = t.int("beat-type")
                    if (b > 0 && bt != null && bt > 0) { num = b; den = bt }
                }
                e.kid("transpose")?.let { t -> transpose = (t.int("chromatic") ?: 0) + 12 * (t.int("octave-change") ?: 0) }
            }
            "backup" -> cursor = maxOf(0L, cursor - ticks(e.value("duration")))
            "forward" -> { cursor += ticks(e.value("duration")); m.length = maxOf(m.length, cursor) }
            "sound" -> sound(e, cursor)
            "direction" -> {
                val at = maxOf(0L, cursor + ticks(e.value("offset")))
                val s = e.kid("sound")
                if (s != null) sound(s, at)
                if (s?.attr("tempo") == null) metronome(e)?.let { m.tempos += at to it }
                for (d in e.kids("direction-type")) { if (d.kid("segno") != null) m.segno = true; if (d.kid("coda") != null && s?.attr("tocoda") == null) m.coda = true }
            }
            "barline" -> {
                e.kid("repeat")?.let { r -> if (r.attr("direction") == "forward") m.forward = true else m.backward = r.attr("times")?.toIntOrNull() ?: 2 }
                e.kid("ending")?.let { x ->
                    if (x.attr("type") == "start") m.endingStart = x.attr("number").orEmpty().split(Regex("[^0-9]+")).mapNotNull { it.toIntOrNull() }.toSet().ifEmpty { setOf(1) }
                    else m.endingStop = true
                }
            }
            "note" -> {
                if (e.kid("grace") != null) continue
                val dur = ticks(e.value("duration"))
                val chord = e.kid("chord") != null
                val at = if (chord) lastStart else cursor
                if (!chord) { lastStart = cursor; cursor += dur; m.length = maxOf(m.length, cursor) }
                if (e.kid("cue") != null || e.kid("rest") != null || dur <= 0) continue
                val pitch = e.kid("pitch")
                val up = e.kid("unpitched")
                val midi = if (pitch != null) {
                    pitched++
                    val step = mapOf("C" to 0, "D" to 2, "E" to 4, "F" to 5, "G" to 7, "A" to 9, "B" to 11)[pitch.value("step")?.uppercase()] ?: continue
                    12 * ((pitch.int("octave") ?: 4) + 1) + step + Math.round(pitch.value("alter")?.toDoubleOrNull() ?: 0.0).toInt() + transpose
                } else if (up != null) { unpitched++; 38 } else continue
                val ties = e.kids("tie").map { it.attr("type") }
                val lyr = HashMap<Int, Pair<String, Boolean>>()
                for ((k, l) in e.kids("lyric").withIndex()) {
                    val sb = StringBuilder()
                    var syllabic = "single"
                    for (x in l.kids) when (x.name) {
                        "text" -> sb.append(x.text)
                        "elision" -> sb.append(' ')
                        "syllabic" -> syllabic = x.text
                    }
                    val t = sb.toString().trim()
                    if (t.isEmpty()) continue
                    val n = l.attr("number")?.filter { it.isDigit() }?.toIntOrNull() ?: (k + 1)
                    val goes = syllabic == "begin" || syllabic == "middle"
                    lyr[n] = (if (goes) t.trimEnd('-') + "-" else t) to (l.kid("end-line") != null || l.kid("end-paragraph") != null)
                }
                m.notes += XNote(at, dur, midi.coerceIn(0, 127), e.value("voice") ?: "1", e.int("staff") ?: 1, "start" in ties, "stop" in ties, lyr, chord)
            }
        }
        m.num = num; m.den = den
        m.nominal = tpq * 4 * num / den
        measures += m
    }
    val name = info?.value("part-name").orEmpty().ifBlank { info?.kid("score-instrument")?.value("instrument-name").orEmpty() }.replace(Regex("\\s+"), " ").trim()
    val midi = info?.kid("midi-instrument")
    val program = midi?.int("midi-program")?.minus(1)?.takeIf { it in 0..127 }
    val drums = unpitched > pitched || midi?.int("midi-channel") == 10
    return XPart(name, program, drums, measures)
}

private fun metronome(direction: Node): Double? {
    val m = direction.kids("direction-type").firstNotNullOfOrNull { it.kid("metronome") } ?: return null
    val per = Regex("\\d+([.,]\\d+)?").find(m.value("per-minute") ?: return null)?.value?.replace(',', '.')?.toDoubleOrNull() ?: return null
    var q = when (m.value("beat-unit")) { "whole" -> 4.0; "half" -> 2.0; "eighth" -> 0.5; "16th" -> 0.25; "32nd" -> 0.125; else -> 1.0 }
    var add = q / 2
    repeat(m.kids("beat-unit-dot").size) { q += add; add /= 2 }
    return (per * q).takeIf { it > 0 }
}

/** Orden real de los compases: repeticiones, casillas y saltos D.C./D.S. (sin repetir otra vez después del salto). */
private fun unroll(bars: List<XMeasure>): List<Int> {
    val out = ArrayList<Int>()
    var i = 0
    var from = 0
    var pass = 1
    var jumped = false
    val limit = bars.size * 12 + 64
    // Casilla vigente en cada compás.
    val ending = arrayOfNulls<Set<Int>>(bars.size)
    var cur: Set<Int>? = null
    for ((k, m) in bars.withIndex()) {
        if (m.endingStart.isNotEmpty()) cur = m.endingStart
        ending[k] = cur
        if (m.endingStop || m.backward > 0) cur = null
    }
    val lastPass = HashMap<Int, Int>()
    while (i < bars.size && out.size < limit) {
        val m = bars[i]
        if (m.forward && i != from) { from = i; pass = 1 }
        val e = ending[i]
        val use = if (jumped) Int.MAX_VALUE else pass
        if (e != null) {
            val maxHere = lastPass.getOrPut(from) { (from until bars.size).takeWhile { it == from || !bars[it].forward }.flatMap { ending[it].orEmpty() }.maxOrNull() ?: 1 }
            if ((if (use == Int.MAX_VALUE) maxHere else use) !in e) { i++; continue }
        }
        out += i
        if (jumped && m.fine) break
        if (jumped && m.toCoda) { val c = (i + 1 until bars.size).firstOrNull { bars[it].coda }; if (c != null) { i = c; continue } }
        if (!jumped && m.backward > 0) {
            val times = maxOf(m.backward, if (e != null) (lastPass[from] ?: 2) else 2)
            if (pass < times && (e == null || e.maxOrNull()!! < times || pass < e.maxOrNull()!!)) { pass++; i = from; continue }
            from = i + 1; pass = 1
        }
        if (!jumped && (m.daCapo || m.dalSegno)) {
            jumped = true
            i = if (m.dalSegno) bars.indexOfFirst { it.segno }.coerceAtLeast(0) else 0
            continue
        }
        i++
    }
    return out
}

private class VoiceKey(val staff: Int?, val voice: String, val partner: VoiceKey?)

/** Voces cantables de una parte: normalmente por <voice>; si el mismo número se usa en dos pentagramas, por pentagrama y voz. */
private fun voices(p: XPart): List<VoiceKey> {
    val notes = p.measures.flatMap { it.notes }
    if (notes.isEmpty()) return emptyList()
    val byVoice = notes.groupBy { it.voice }
    val split = byVoice.values.any { v -> val s = v.groupingBy { it.staff }.eachCount(); s.size > 1 && s.values.minOrNull()!! * 10 > v.size }
    val keys = if (split) notes.groupBy { it.staff to it.voice }.map { (k, v) -> Triple(k.first as Int?, k.second, v) }
    else byVoice.map { (k, v) -> Triple(null as Int?, k, v) }
    val sorted = keys.sortedWith(compareBy<Triple<Int?, String, List<XNote>>> { (_, _, v) -> v.groupingBy { it.staff }.eachCount().maxByOrNull { it.value }!!.key }
        .thenBy { it.second.toIntOrNull() ?: 99 }.thenBy { it.second })
    val out = ArrayList<VoiceKey>()
    var prevStaff = -1
    for ((s, v, n) in sorted) {
        val staff = n.groupingBy { it.staff }.eachCount().maxByOrNull { it.value }!!.key
        val same = sorted.count { (_, _, m) -> m.groupingBy { it.staff }.eachCount().maxByOrNull { it.value }!!.key == staff }
        // Segunda voz del pentagrama: en los compases donde no está escrita canta con la primera.
        out += VoiceKey(s, v, if (same == 2 && staff == prevStaff) out.last() else null)
        prevStaff = staff
    }
    return out
}

private fun VoiceKey.of(m: XMeasure) = m.notes.filter { it.voice == voice && (staff == null || it.staff == staff) }

private fun render(p: XPart, key: VoiceKey, sequence: List<Int>, starts: LongArray, ms: (Long) -> Int): List<Note> {
    class Out(val at: Long, var end: Long, val pitch: Int, var lyric: String?, var newLine: Boolean, var open: Boolean)
    val follower = p.measures.indices.filter { i -> key.partner != null && key.of(p.measures[i]).isEmpty() && key.partner.of(p.measures[i]).isNotEmpty() }.toSet()
    // La primera voz pierde las notas de abajo de sus acordes en los compases que comparte con la segunda.
    val leaderOf = if (key.partner == null) voices(p).firstOrNull { it.partner?.voice == key.voice && it.partner.staff == key.staff } else null
    val shared = leaderOf?.let { f -> p.measures.indices.filter { f.of(p.measures[it]).isEmpty() }.toSet() }.orEmpty()
    fun notesOf(b: Int): List<XNote> {
        val m = p.measures[b]
        return if (b in follower) key.partner!!.of(m).groupBy { it.at }.values.map { c -> c.minByOrNull { it.pitch }!!.let { n -> XNote(n.at, n.dur, n.pitch, n.voice, n.staff, n.tieStart, n.tieStop, c.firstOrNull { it.lyrics.isNotEmpty() }?.lyrics.orEmpty(), false) } }
        else if (b in shared) key.of(m).groupBy { it.at }.values.map { c -> c.maxByOrNull { it.pitch }!!.let { n -> XNote(n.at, n.dur, n.pitch, n.voice, n.staff, n.tieStart, n.tieStop, c.firstOrNull { it.lyrics.isNotEmpty() }?.lyrics.orEmpty(), false) } }
        else key.of(m)
    }
    // Partes sin letra propia en otra voz del mismo pentagrama no se completan acá: lo resuelve Lyrics.lines.
    val out = ArrayList<Out>()
    val times = HashMap<Int, Int>()
    var lineEnd = false
    for ((i, b) in sequence.withIndex()) {
        if (b >= p.measures.size) continue
        val pass = (times[b] ?: 0) + 1
        times[b] = pass
        val ns = notesOf(b)
        val verses = ns.flatMap { it.lyrics.keys }.toSet()
        val verse = if (pass in verses) pass else verses.minOrNull() ?: 1
        for (n in ns.sortedWith(compareBy({ it.at }, { it.chord }))) {
            val at = starts[i] + n.at
            val tied = if (n.tieStop) out.lastOrNull { it.open && it.pitch == n.pitch && it.end == at } else null
            if (tied != null) { tied.end = at + n.dur; tied.open = n.tieStart; continue }
            val l = n.lyrics[verse]
            out += Out(at, at + n.dur, n.pitch, l?.first, l != null && lineEnd, n.tieStart)
            if (l != null) lineEnd = l.second
        }
    }
    val any = out.any { it.newLine }
    return out.mapIndexed { i, n ->
        val s = ms(n.at)
        Note(s, maxOf(s + 1, ms(n.end)), n.pitch, 90, n.lyric, n.newLine || any && n.lyric != null && out.take(i).none { it.lyric != null })
    }.sortedWith(compareBy({ it.startMs }, { -it.pitch }))
}
