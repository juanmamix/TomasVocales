package com.juanmamix.tomasvocales.music

/** Silabeo del castellano (criterio de la RAE: la hache intercalada no rompe diptongos; "tl" va junto, como en América). */
internal object Silabas {
    private const val STRONG = "aeoáéóàèòâêôäëö"
    private const val ACCENTED_WEAK = "íú"
    private const val WEAK = "iuüïìù"
    private const val ACCENTS = "áéíóú"
    private val INSEPARABLE = setOf(
        "pr", "br", "tr", "dr", "cr", "gr", "fr", "kr", "vr",
        "pl", "bl", "cl", "gl", "fl", "kl", "tl",
        "ch", "ll", "rr", "qu", "gu", "sh",
    )

    private fun isStrong(c: Char) = c in STRONG
    private fun isAccentedWeak(c: Char) = c in ACCENTED_WEAK
    private fun isWeak(c: Char) = c in WEAK

    /** Marca qué letras suenan como vocal: la "u" muda de que/qui/gue/gui no, la "y" final sí. */
    private fun vowels(w: String): BooleanArray {
        val v = BooleanArray(w.length)
        for (i in w.indices) {
            val c = w[i]
            v[i] = when {
                isStrong(c) || isAccentedWeak(c) -> true
                c == 'u' && i > 0 && i + 1 < w.length && (w[i - 1] == 'q' || w[i - 1] == 'g') && w[i + 1] in "eiéí" -> false
                isWeak(c) -> true
                c == 'y' -> {
                    val next = w.getOrNull(i + 1)
                    next == null || !next.isLetter() || !(isStrong(next) || isAccentedWeak(next) || isWeak(next))
                }
                else -> false
            }
        }
        return v
    }

    /** ¿Las dos vocales van en la misma sílaba? */
    private fun together(a: Char, b: Char): Boolean {
        if (a == b) return false
        if (isStrong(a) && isStrong(b)) return false
        if (isAccentedWeak(a) && isStrong(b) || isStrong(a) && isAccentedWeak(b)) return false
        if (isWeak(a) && isWeak(b) && a.plain() == b.plain()) return false
        return true
    }

    private fun Char.plain() = when (this) { 'í', 'ï', 'ì' -> 'i'; 'ú', 'ü', 'ù' -> 'u'; else -> this }

    /**
     * Divide una palabra. Conserva mayúsculas y signos pegados. Si la palabra trae guiones escritos por el usuario
     * ("ho-ly") se respetan esos cortes.
     */
    fun split(word: String): List<String> {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return emptyList()
        val inner = trimmed.trim { it in "-–—" }
        if (inner.indexOf('-') > 0) {
            val bits = inner.split('-').filter { it.isNotEmpty() }
            if (bits.isNotEmpty()) return bits
        }
        val first = trimmed.indexOfFirst { it.isLetter() }
        if (first < 0) return listOf(trimmed)
        val last = trimmed.indexOfLast { it.isLetter() }
        val core = trimmed.substring(first, last + 1)
        val cuts = cuts(core.lowercase().let { if (it.length == core.length) it else core })
        val out = ArrayList<String>()
        var from = 0
        for (c in cuts + core.length) {
            out += core.substring(from, c)
            from = c
        }
        out[0] = trimmed.substring(0, first) + out[0]
        out[out.lastIndex] = out.last() + trimmed.substring(last + 1)
        return out
    }

    private fun cuts(w: String): List<Int> {
        val v = vowels(w)
        val nuclei = ArrayList<IntRange>()
        var i = 0
        while (i < w.length) {
            if (!v[i]) { i++; continue }
            val start = i
            var end = i
            var strong = isStrong(w[i])
            while (true) {
                var next = end + 1
                // Hache muda en el medio de un diptongo: "ahu-mar", "prohi-bir".
                if (next + 1 < w.length && w[next] == 'h' && v[next + 1] && isWeakPair(w[end], w[next + 1])) next++
                if (next >= w.length || !v[next] || !together(w[end], w[next])) break
                if (strong && isStrong(w[next])) {
                    // Fuerte + débil + fuerte: la débil se va con la segunda ("pa-ra-no-ia").
                    if (end > start) end--
                    break
                }
                if (strong && isWeak(w[end]) && end > start) break
                strong = strong || isStrong(w[next])
                end = next
            }
            nuclei += start..end
            i = end + 1
        }
        val cuts = ArrayList<Int>()
        for (k in 1 until nuclei.size) cuts += onset(w, nuclei[k - 1].last + 1, nuclei[k].first)
        if (w.startsWith("subray") || w.startsWith("sublun")) cuts[0] = 3
        return cuts
    }

    private fun isWeakPair(a: Char, b: Char) =
        !isAccentedWeak(a) && !isAccentedWeak(b) && (isWeak(a) != isWeak(b) || isWeak(a) && isWeak(b) && a.plain() != b.plain())

    /** Dónde empieza la sílaba siguiente dentro de las consonantes [a, b). */
    private fun onset(w: String, a: Int, b: Int): Int {
        val n = b - a
        if (n <= 1) return a
        val two = w.substring(b - 2, b)
        // "des-hie-lo", "des-ha-cer": ahí la ese es del prefijo; en "su-shi" van juntas.
        if (two == "sh" && (w.startsWith("desh") || w.startsWith("dish")) && a == 2) return b - 1
        if (two in INSEPARABLE) {
            return b - 2
        }
        return b - 1
    }

    /** Índice de la sílaba tónica. */
    fun stressed(syllables: List<String>): Int {
        if (syllables.size <= 1) return 0
        val i = syllables.indexOfFirst { s -> s.lowercase().any { it in ACCENTS } }
        if (i >= 0) return i
        val end = syllables.last().lowercase().trimEnd { !it.isLetter() }.lastOrNull() ?: return syllables.lastIndex
        return if (end in "aeiouns") syllables.size - 2 else syllables.lastIndex
    }

    private val ATONIC = setOf(
        "el", "la", "los", "las", "lo", "un", "de", "del", "al", "a", "en", "con", "por", "y", "e", "o", "u", "ni", "que",
        "si", "se", "me", "te", "le", "les", "nos", "os", "mi", "tu", "su", "mis", "tus", "sus", "sin", "pues", "mas",
    )

    fun isAtonicWord(word: String) = word.lowercase().trim { !it.isLetter() } in ATONIC

    private fun soundsVowelAtStart(word: String): Char? {
        val w = word.lowercase().trimStart { !it.isLetter() }
        if (w.isEmpty()) return null
        val i = if (w[0] == 'h') 1 else 0
        val c = w.getOrNull(i) ?: return null
        if (w == "y") return 'i'
        // hie-, hue-, ia-, ue-: arrancan con sonido de consonante, no hacen sinalefa cómoda.
        val n = w.getOrNull(i + 1)
        if (c in "iu" && n != null && isStrong(n)) return null
        return if (isStrong(c) || isAccentedWeak(c) || isWeak(c)) c else null
    }

    private fun soundsVowelAtEnd(word: String): Char? {
        val c = word.lowercase().trimEnd { !it.isLetter() }.lastOrNull() ?: return null
        if (c == 'y') return 'i'
        return if (isStrong(c) || isAccentedWeak(c) || isWeak(c)) c else null
    }

    /**
     * Qué tan natural es unir el final de [a] con el principio de [b] en una sola nota: 0 = no se puede;
     * 3 = muy natural (misma vocal o las dos átonas), 2 = razonable, 1 = forzada.
     */
    fun sinalefa(a: String, aStressedEnd: Boolean, b: String, bStressedStart: Boolean): Int {
        val x = soundsVowelAtEnd(a) ?: return 0
        val y = soundsVowelAtStart(b) ?: return 0
        val pause = a.trimEnd().lastOrNull()?.let { it in ".;:!?…" } == true
        if (pause) return 0
        val comma = a.trimEnd().endsWith(",")
        val base = when {
            !aStressedEnd && !bStressedStart -> 3
            strip(x) == strip(y) -> 3
            !(aStressedEnd && bStressedStart) -> 2
            else -> 1
        }
        return if (comma) 1 else base
    }

    private fun strip(c: Char) = when (c) { 'á' -> 'a'; 'é' -> 'e'; 'í' -> 'i'; 'ó' -> 'o'; 'ú', 'ü' -> 'u'; else -> c }
}
