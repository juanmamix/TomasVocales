package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import kotlin.math.roundToInt

class ScoreImportException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** Lo que entregan los lectores antes de nombrar y clasificar las pistas. */
internal class RawTrack(
    val name: String,
    val notes: List<Note>,
    val percussion: Boolean = false,
    /** Programa General MIDI, o null si el archivo no lo dice. */
    val program: Int? = null,
)

internal class RawScore(val title: String?, val tracks: List<RawTrack>, val beats: List<Beat>, val endMs: Int)

internal fun parseScoreFile(bytes: ByteArray, fileName: String): ImportedScore {
    if (bytes.isEmpty()) throw ScoreImportException("El archivo está vacío.")
    val raw = try {
        when {
            findMidi(bytes) >= 0 -> readMidi(bytes, findMidi(bytes), fileName.endsWith(".kar", true))
            bytes.size > 3 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() -> readMusicXml(unzipMxl(bytes))
            looksLikeXml(bytes) -> readMusicXml(bytes)
            else -> throw ScoreImportException("No reconozco este archivo. Probá con un MIDI (.mid, .kar) o una partitura MusicXML (.musicxml, .xml, .mxl).")
        }
    } catch (e: ScoreImportException) {
        throw e
    } catch (e: Exception) {
        throw ScoreImportException("No se pudo leer la partitura: el archivo parece dañado.", e)
    }
    if (raw.tracks.none { it.notes.isNotEmpty() }) throw ScoreImportException("El archivo no tiene notas.")
    return classify(raw, fileName)
}

private fun findMidi(b: ByteArray): Int {
    fun at(i: Int, s: String) = i + s.length <= b.size && s.indices.all { b[i + it] == s[it].code.toByte() }
    if (at(0, "MThd")) return 0
    if (at(0, "RIFF")) for (i in 0..minOf(b.size - 4, 4096)) if (at(i, "MThd")) return i
    return -1
}

private fun looksLikeXml(b: ByteArray): Boolean {
    var i = 0
    if (b.size >= 2 && (b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() || b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte())) return true
    if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte()) i = 3
    while (i < b.size && b[i] in listOf<Byte>(32, 9, 10, 13)) i++
    return i < b.size && b[i] == '<'.code.toByte()
}

/** UTF-8 si es válido; si no, Windows-1252 (lo usual en archivos viejos). */
internal fun decodeText(b: ByteArray): String {
    val s = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        String(b, runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1))
    }
    return s.replace("\u0000", "").removePrefix("\uFEFF")
}

// ---------- Nombres ----------

internal fun fold(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

private class VoiceKind(val name: String, val initial: String, val words: Regex)

private val KINDS = listOf(
    VoiceKind("Mezzo", "Mz", Regex("""\b(mezzo\w*|mezo\w*|ms|mz|mezzosoprano)\b""")),
    VoiceKind("Soprano", "S", Regex("""\b(sopran\w*|sop|s|cantus|superius|discantus|treble|tiple)\d*\b""")),
    VoiceKind("Contralto", "C", Regex("""\b(contralt\w*|alt|alto|altos|alti|altus|a)\d*\b""")),
    VoiceKind("Barítono", "Br", Regex("""\b(bariton\w*|bar|br|barit)\d*\b""")),
    VoiceKind("Tenor", "T", Regex("""\b(tenor\w*|ten|t)\d*\b""")),
    VoiceKind("Bajo", "B", Regex("""\b(bajo|bajos|bass|basses|basso|bassi|bassus|bajo coral|b)\d*\b""")),
)
private val INSTRUMENT = Regex(
    """piano|organ|guitar|guitarra|bajo electrico|electric bass|bass guitar|synth|string|cuerda|violin|viol|cello|flut|flaut|clarinet|oboe|sax|trumpet|trompet|horn|corno|brass|drum|bater|percus|timpan|harp|arpa|marimba|vibra|bell|campana|pad|keyboard|teclado|accordion|acordeon|contrabass|contrabajo|click|chord|acorde|rhythm|slap|finger""",
)
private val SINGING = Regex("""\b(voz|voces|voice|voices|vocal\w*|vox|choir|choeur|chorus|coro|chant|canto|cantante|singer|gesang|stimme|melod\w*|solo|solista|lead)\b""")
private val GENERIC = Regex("""^(track|pista|staff|part|parte|instrument|instrumento|midi out|musicxml part|voice|voz|channel|canal|piano|unnamed|untitled|sin titulo|p|coro|choir|chorus|vocals?|voces|voices)?[\s\-_#.:]*\d*$""")

private fun polyphony(notes: List<Note>): Int {
    // Se recortan los finales: el legato con un poquito de solapamiento no es un acorde.
    val ev = ArrayList<IntArray>(notes.size * 2)
    for (n in notes) {
        val d = n.endMs - n.startMs
        ev += intArrayOf(n.startMs, 1)
        ev += intArrayOf(maxOf(n.startMs + 1, n.endMs - minOf(60, d / 4)), -1)
    }
    ev.sortWith(compareBy({ it[0] }, { it[1] }))
    var now = 0
    var max = 0
    for (e in ev) { now += e[1]; max = maxOf(max, now) }
    return max
}

private fun median(notes: List<Note>) = notes.map { it.pitch }.sorted().let { it[it.size / 2] }

private fun classify(raw: RawScore, fileName: String): ImportedScore {
    class T(val t: RawTrack, val id: String) {
        val folded = fold(t.name)
        val poly = polyphony(t.notes)
        val low = t.notes.minOf { it.pitch }
        val high = t.notes.maxOf { it.pitch }
        val lyrics = t.notes.any { it.lyric != null }
        val instrument = INSTRUMENT.containsMatchIn(folded)
        var kind = if (instrument) null else KINDS.firstOrNull { it.words.containsMatchIn(folded.replace(Regex("[^a-z0-9]+"), " ")) }
        val generic = GENERIC.matches(folded.trim())
        var vocal = false
    }
    val list = raw.tracks.filter { it.notes.isNotEmpty() }.mapIndexed { i, t -> T(t, "p${i + 1}") }
    val choir = list.count { it.kind != null && it.kind!!.name != "Bajo" }
    for (t in list) {
        val span = t.high - t.low
        val singable = t.low >= 33 && t.high <= 93 && span <= 31
        val prog = t.t.program
        if (t.kind?.name == "Bajo" && !t.lyrics && (choir == 0 && prog != null && prog in 32..39 || choir == 0 && list.size > 2 && t.low < 36)) t.kind = null
        t.vocal = !t.t.percussion && singable && when {
            t.lyrics -> true
            t.instrument -> false
            t.kind != null -> t.poly <= 3
            SINGING.containsMatchIn(t.folded) -> t.poly <= 4
            prog != null && prog in 52..54 -> t.poly <= 4
            prog != null && (prog in 32..39 || prog in 96..127) -> false
            else -> t.poly == 1
        }
    }
    // Voces sin nombre útil: se nombran por registro, de la más aguda a la más grave.
    val unnamed = list.filter { it.vocal && it.kind == null && (it.generic || it.t.name.isBlank()) }
    val names = HashMap<T, VoiceKind>()
    fun k(n: String) = KINDS.first { it.name == n }
    if (unnamed.size > 1 && list.none { it.vocal && it.kind != null }) {
        val sorted = unnamed.sortedByDescending { median(it.t.notes) }
        val set = when (sorted.size) {
            2 -> if (median(sorted[1].t.notes) >= 58) listOf("Soprano", "Contralto") else if (median(sorted[0].t.notes) >= 60) listOf("Soprano", "Bajo") else listOf("Tenor", "Bajo")
            3 -> if (median(sorted[2].t.notes) >= 57) listOf("Soprano", "Mezzo", "Contralto") else if (median(sorted[0].t.notes) >= 62) listOf("Soprano", "Contralto", "Bajo") else listOf("Tenor", "Barítono", "Bajo")
            4 -> if (median(sorted[0].t.notes) >= 62) listOf("Soprano", "Contralto", "Tenor", "Bajo") else listOf("Tenor", "Tenor", "Barítono", "Bajo")
            else -> sorted.map { t -> val m = median(t.t.notes); if (m >= 69) "Soprano" else if (m >= 62) "Contralto" else if (m >= 55) "Tenor" else "Bajo" }
        }
        sorted.forEachIndexed { i, t -> names[t] = k(set[i]) }
    }
    val kinds = list.map { names[it] ?: it.kind?.takeIf { _ -> !it.t.percussion } }
    val count = kinds.filterNotNull().groupingBy { it.name }.eachCount()
    val seen = HashMap<String, Int>()
    val tracks = list.mapIndexed { i, t ->
        val kind = kinds[i]
        val (name, initial) = when {
            t.t.percussion -> "Percusión" to "P"
            kind != null -> {
                val n = (seen[kind.name] ?: 0) + 1
                seen[kind.name] = n
                if (count[kind.name]!! > 1) "${kind.name} $n" to "${kind.initial.first()}$n" else kind.name to kind.initial
            }
            t.t.name.isNotBlank() && !t.generic -> t.t.name.trim() to initials(t.t.name)
            t.t.name.isNotBlank() -> t.t.name.trim().let { if (it.any { c -> c.isDigit() } || list.size == 1) it else "$it ${i + 1}" } to "${i + 1}"
            else -> "Pista ${i + 1}" to "${i + 1}"
        }
        val part = Part(t.id, t.t.name.trim().ifBlank { name }, t.t.notes)
        ImportedTrack(part, t.low, t.high, t.poly, t.lyrics, t.vocal, name, initial)
    }
    val title = raw.title?.trim()?.takeIf { it.isNotEmpty() } ?: fileName.substringAfterLast('/').substringBeforeLast('.')
        .replace('_', ' ').replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() }
    val score = Score(tracks.zip(list).filter { !it.second.t.percussion }.map { it.first.part }, raw.beats, raw.endMs)
    return ImportedScore(title, tracks, score)
}

private fun initials(name: String): String {
    val w = name.trim().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    if (w.isEmpty()) return "?"
    val second = w.drop(1).firstOrNull { it.length > 2 || it[0].isDigit() }
    return (w[0].take(1) + (second?.take(1) ?: "")).uppercase()
}

// ---------- Pulsos ----------

/** Unidad de pulso en negras: en 6/8, 9/8 y 12/8 es la negra con puntillo, salvo que quede muy lenta. */
internal fun pulseQuarters(num: Int, den: Int, quarterBpm: Double): Double {
    val unit = 4.0 / den
    val compound = den >= 8 && num % 3 == 0 && num > 3
    return if (compound && quarterBpm / (unit * 3) >= 48) unit * 3 else unit
}

internal fun Double.ms() = roundToInt()
