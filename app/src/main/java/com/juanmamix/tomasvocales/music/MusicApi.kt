package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.LyricLine
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.VocalRange

// CONTRATO (rama música): Kotlin puro, sin clases de Android (se prueba en la JVM).

data class ImportedTrack(
    val part: Part,
    val low: Int,
    val high: Int,
    /** Máximo de notas simultáneas: > 1 = acordes, se puede dividir con [VoiceSplit]. */
    val polyphony: Int,
    val hasLyrics: Boolean,
    /** Sugerencia: true si parece una voz cantable; false para batería, bajo eléctrico, etc. */
    val likelyVocal: Boolean,
    /** Nombre e inicial sugeridos ("Soprano", "S"). */
    val suggestedName: String,
    val suggestedInitial: String,
)

data class ImportedScore(val title: String?, val tracks: List<ImportedTrack>, val score: Score)

object ScoreImport {
    /** Detecta y lee MIDI (.mid/.kar, formatos 0 y 1, con letra) o MusicXML (.musicxml/.xml/.mxl). Error claro en español. */
    fun parse(bytes: ByteArray, fileName: String): ImportedScore = parseScoreFile(bytes, fileName)
}

object MidiExport {
    /** MIDI formato 1: una pista por parte, con nombre, compás, tempo y letra (0x05). [transposeByPart]: partId → semitonos. */
    fun write(score: Score, transposeByPart: Map<String, Int> = emptyMap()): ByteArray = writeMidi(score, transposeByPart)
}

object VoiceSplit {
    /** Divide una parte con acordes en hasta [voices] líneas monofónicas, de la más aguda a la más grave, con conducción suave. */
    fun split(part: Part, voices: Int): List<Part> = splitVoices(part, voices)
}

object Lyrics {
    fun parseLrc(text: String): List<LyricLine> = readLrc(text)
    /** Reparte una letra pegada (renglones) en las notas de la parte, silabeando castellano (con sinalefas razonables), una sílaba por nota.
     * Para forzar la separación se pueden escribir guiones dentro de la palabra ("can-ción") y "_" para alargar una nota más. */
    fun attach(part: Part, text: String): Part = attachLyrics(part, text)
    /** Renglones con tiempo, armados desde las sílabas de la parte (o de otra parte con letra si esta no tiene). */
    fun lines(score: Score, part: Part?): List<TimedLine> = timedLines(score, part)
    fun syllabify(word: String): List<String> = Silabas.split(word)
}

data class TimedSyllable(val text: String, val startMs: Int, val endMs: Int)
data class TimedLine(val startMs: Int, val endMs: Int, val syllables: List<TimedSyllable>) {
    val text get() = syllables.joinToString("") { it.text }
}

data class FitSuggestion(
    val transpose: Int,
    /** partId → corrimiento de octava */
    val octaveShifts: Map<String, Int>,
    /** 0..1: proporción (ponderada por duración) de notas dentro de la zona cómoda, y dentro del rango total. */
    val comfortBefore: Float, val comfortAfter: Float,
    val inRangeBefore: Float, val inRangeAfter: Float,
    /** partIds que siguen teniendo notas fuera del rango. */
    val stillOut: List<String>,
)

object RangeFit {
    /** Busca la transposición global (-11..+11) y octavas por parte que mejor caen en el rango de UNA persona que canta todas las voces. A igualdad, la menor transposición. */
    fun suggest(parts: List<Part>, range: VocalRange): FitSuggestion = suggestFit(parts, range)
    /** Porcentaje (0..1 por duración) de la parte dentro del rango con esa transposición. */
    fun inRange(part: Part, transpose: Int, range: VocalRange): Float = fractionIn(part, transpose, range.low, range.high)
}

object Tuning {
    /** Porcentaje 0..100 del tiempo de nota cantado a ±50 cents (octava indistinta), dada la curva (ms, midi). null si no hay notas en el tramo. */
    fun score(part: Part, transpose: Int, curve: List<Pair<Int, Float>>, fromMs: Int, toMs: Int): Int? = tuningScore(part, transpose, curve, fromMs, toMs)
}

object NoteNames { /** "Do4", "Fa#3" */ fun of(midi: Int): String = noteName(midi) }

/** Repertorio incluido: solo obras de dominio público. */
data class CatalogEntry(
    val id: String, val title: String, val composer: String, val language: String,
    val voices: List<String>, val bpm: Int, val durationMs: Int,
    /** 1 fácil .. 3 difícil */ val level: Int,
    /** Por qué es de dominio público (autores y fechas). */ val rights: String,
    val tags: List<String>,
)

object Catalog {
    fun entries(): List<CatalogEntry> = Repertorio.entries
    /** IllegalArgumentException si el id no existe. */
    fun score(id: String): Score = Repertorio.score(id)
}
