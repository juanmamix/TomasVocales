package com.juanmamix.tomasvocales.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepertorioTest {
    private val ids = Catalog.entries().map { it.id }

    /** Escritura original de Bach: no se le corrigen cruces ni quintas. */
    private val historicas = setOf("o-haupt", "jesu-meine-freude")
    private fun canonAlUnisono(id: String) = "A" in Repertorio.piece(id).bars && "T" !in Repertorio.piece(id).bars

    @Test fun catalogoCompleto() {
        assertTrue(ids.size >= 12)
        assertEquals(ids.size, ids.toSet().size)
        for (e in Catalog.entries()) {
            assertTrue(e.id, e.rights.length > 40 && Regex("\\d{4}|siglo").containsMatchIn(e.rights))
            assertTrue(e.id, e.level in 1..3 && e.tags.isNotEmpty() && e.voices.size in 3..5 && e.language.isNotBlank())
            assertEquals(e.durationMs, Catalog.score(e.id).endMs)
            assertTrue(e.id, e.durationMs in 20_000..100_000)
            assertEquals(e.voices, Catalog.score(e.id).parts.map { it.name })
        }
    }

    @Test(expected = IllegalArgumentException::class) fun idInexistente() { Catalog.score("no-existe") }

    @Test fun compasesCompletosEIguales() {
        for (id in ids) {
            val p = Repertorio.piece(id)
            val (n, d) = p.head["compas"]!!.split('/').map { it.toInt() }
            val bar = n * 4.0 / d
            val lens = p.bars.values.first().zipWithNext { a, b -> b - a }
            for (v in p.bars.values) assertEquals("$id: barras distintas entre voces", p.bars.values.first(), v)
            for (l in lens.subList(1, lens.lastIndex)) assertEquals(id, bar, l, 1e-9)
            // Anacrusa + último compás completan uno.
            if (lens.first() < bar) assertEquals(id, bar, lens.first() + lens.last(), 1e-9) else assertEquals(id, bar, lens.last(), 1e-9)
        }
    }

    @Test fun vocesMonofonicasYTerminanJuntas() {
        for (id in ids) {
            val s = Catalog.score(id)
            for (p in s.parts) for ((a, b) in p.notes.zipWithNext()) assertTrue("$id ${p.id} @${b.startMs}", a.endMs <= b.startMs + 1 && b.endMs > b.startMs)
            if (!canonAlUnisono(id)) for (p in s.parts) assertEquals("$id ${p.id}", s.endMs, p.notes.last().endMs)
        }
    }

    @Test fun letraEnTodasLasVoces() {
        for (id in ids) {
            val s = Catalog.score(id)
            for (p in s.parts) {
                assertTrue("$id ${p.id}", p.notes.first().lyric != null && p.notes.first().newLine)
                assertTrue("$id ${p.id}: palabra sin terminar", !p.notes.last { it.lyric != null }.lyric!!.endsWith("-"))
                val lines = Lyrics.lines(s, p)
                assertTrue("$id ${p.id}", lines.size >= 4 && lines.none { it.text.contains("-") && it.text.contains("- ") })
                for ((a, b) in lines.zipWithNext()) assertTrue(id, a.endMs <= b.startMs + 5)
            }
        }
        assertEquals(
            listOf("Noche de paz, noche de amor,", "todo duerme en derredor.", "Entre los astros que esparcen su luz,", "bella anunciando al niñito Jesús,", "brilla la estrella de paz,", "brilla la estrella de paz."),
            Lyrics.lines(Catalog.score("noche-de-paz"), Catalog.score("noche-de-paz").part("B")).map { it.text },
        )
    }

    /** La app corta fragmentos por renglón: toda parte marca con newLine la primera nota de cada frase. */
    @Test fun todasLasPartesMarcanLosRenglones() {
        for (id in ids) {
            val s = Catalog.score(id)
            val top = Lyrics.lines(s, s.parts[0]).map { it.text }
            for (p in s.parts) {
                val marks = p.notes.filter { it.newLine }
                assertTrue("$id ${p.id}", marks.all { it.lyric != null })
                assertEquals("$id ${p.id}", Lyrics.lines(s, p).map { it.startMs }, marks.map { it.startMs })
                if (p.name != "Tenor" && p.name != "Bajo") assertEquals("$id ${p.id}", top, Lyrics.lines(s, p).map { it.text })
            }
        }
    }

    @Test fun rangosCantables() {
        for (id in ids - "o-haupt") assertEquals(id, emptyList<Any>(), Analisis.rangos(Catalog.score(id), RANGOS))
    }

    @Test fun conduccionDeVoces() {
        for (id in ids.filter { !canonAlUnisono(it) } - historicas) {
            val s = Catalog.score(id)
            assertEquals(id, "", Analisis.paralelas(s, contrary = true).joinToString("\n"))
            assertEquals(id, "", Analisis.cruces(s).joinToString("\n"))
        }
        for (id in historicas) assertEquals(id, "", Analisis.paralelas(Catalog.score(id)).joinToString("\n"))
    }

    @Test fun sinDisonanciasSinPreparar() {
        for (id in ids) assertEquals(id, "", Analisis.disonancias(Catalog.score(id)).joinToString("\n"))
    }

    /** Que el control de verdad detecte errores. */
    @Test fun elControlDetectaErrores() {
        fun s(top: String, low: String, mid: String? = null) = Repertorio.parse(
            "x", "titulo: x\nautor: x\nidioma: x\nderechos: x\netiquetas: x\nnivel: 1\ncompas: 4/4\nunidad: 1/4\npulso: 1/4\nbpm: 60\ntono: C\nvoces: S Soprano, ${if (mid != null) "A Contralto, " else ""}B Bajo\nS | $top\n${if (mid != null) "A | $mid\n" else ""}B | $low\nS: a b c d\n",
        ).score
        assertEquals(1, Analisis.paralelas(s("G A E C", "C D C G,")).size)
        assertTrue(Analisis.disonancias(s("c F c A", "C, D, G, F,", "G E G A")).isNotEmpty())
        assertFalse(Analisis.cruces(s("C C C C", "C D C C")).isEmpty())
    }

    @Test fun canonesEscalonados() {
        val s = Catalog.score("frere-jacques")
        val bar = 4 * 60000 / 116.0
        s.parts.forEachIndexed { i, p ->
            assertEquals(i * 2 * bar, p.notes.first().startMs.toDouble(), 2.0)
            assertEquals(s.parts[0].notes.map { it.pitch to it.lyric }, p.notes.map { it.pitch to it.lyric })
        }
        // Tallis: el tenor repite a la soprano una octava abajo, un compás después.
        val t = Catalog.score("tallis-canon")
        val top = t.part("S")!!.notes.take(28).map { it.pitch - 12 }
        assertEquals(top, t.part("T")!!.notes.drop(4).take(28).map { it.pitch })
    }

    @Test fun pulsosConAnacrusa() {
        val s = Catalog.score("amazing-grace") // 3/4 con anacrusa de una negra, dos estrofas
        assertFalse(s.beats[0].downbeat)
        assertTrue(s.beats[1].downbeat)
        val downs = s.beats.indices.filter { s.beats[it].downbeat }
        for ((a, b) in downs.zipWithNext()) assertEquals(3, b - a)
        assertEquals(s.endMs, s.beats.last().ms + Math.round(60000 / 84.0).toInt())
    }

    @Test fun melodiasConocidas() {
        fun inicio(id: String, n: Int) = Catalog.score(id).parts[0].notes.take(n).map { NoteNames.of(it.pitch) }.joinToString(" ")
        assertEquals("Si4 Si4 Do5 Re5 Re5 Do5 Si4 La4 Sol4 Sol4 La4 Si4 Si4 La4 La4", inicio("himno-alegria", 15))
        assertEquals("Fa4 Sol4 La4 Fa4 Fa4 Sol4 La4 Fa4 La4 La#4 Do5", inicio("frere-jacques", 11))
        assertEquals("Fa4 Sol4 Fa4 Re4 Fa4 Sol4 Fa4 Re4 Do5 Do5 La4", inicio("noche-de-paz", 11))
    }
}
