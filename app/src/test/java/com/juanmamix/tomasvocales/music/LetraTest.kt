package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.LyricLine
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LetraTest {
    @Test fun silabeo() {
        val words = """
            can-ción co-ra-zón pe-rro ca-lle no-che gui-ta-rra que-rer pin-güi-no ver-güen-za a-ma-ne-cer
            trans-por-te ins-tru-men-to cons-truc-ción abs-trac-to pers-pec-ti-va obs-tá-cu-lo ac-ción at-le-ta|a-tle-ta
            pa-ís ma-íz ba-úl rí-o dí-a ha-cí-a Ma-rí-a poe-ta|po-e-ta le-ón ca-er cre-er a-é-re-o
            ai-re cau-sa rei-na deu-da oi-go cie-lo sue-ño a-gua cui-da-do ciu-dad viu-da muy rey Pa-ra-guay buey
            es-tu-diáis a-ve-ri-guáis pro-hí-be|pro-hi-be bú-ho al-co-hol a-ho-ra a-hí al-mo-ha-da des-hie-lo
            sub-ra-yar blan-co so-bre ha-blar a-brir a-gra-da-ble a-cla-rar re-fle-jo a-flo-jar o-tro a-pla-zar a-pren-der
            ex-tra-ño e-xa-men ye-gua a-yer ma-yo hoy lim-pio ham-bre en-fer-mo in-no-var pe-ren-ne
            es-tre-lla Je-sús ni-ñi-to a-nun-cian-do de-rre-dor cu-ca-ra-cha ca-mi-nar
        """.trimIndent().split(Regex("\\s+")).filter { it.isNotBlank() }
        assertTrue(words.size >= 60)
        val bad = words.mapNotNull { w ->
            val opts = w.split('|')
            val got = Lyrics.syllabify(opts[0].replace("-", "")).joinToString("-")
            if (got in opts) null else "$w → $got"
        }
        assertEquals("", bad.joinToString("\n"))
        assertEquals(listOf("vi", "a", "je"), Lyrics.syllabify("vi-a-je"))
        assertEquals("¡Canción!", Lyrics.syllabify("¡Canción!").joinToString(""))
    }

    private fun part(vararg n: Triple<Int, Int, Int>) = Part("v", "Voz", n.map { Note(it.first, it.second, it.third) })
    private fun row(count: Int, from: Int = 0) = List(count) { Triple(from + it * 500, from + it * 500 + 490, 60 + it % 5) }

    @Test fun unaSilabaPorNota() {
        val p = Lyrics.attach(part(*(row(8) + row(5, 5000)).toTypedArray()), "Todo pasa y todo queda\npero lo nuestro")
        assertEquals(listOf("To-", "do", "pa-", "sa y", "to-", "do", "que-", "da", "pe-", "ro", "lo", "nues-", "tro"), p.notes.map { it.lyric })
        assertEquals(listOf(0, 8), p.notes.indices.filter { p.notes[it].newLine })
        val l = Lyrics.lines(Score(listOf(p), emptyList(), 8000), p)
        assertEquals(listOf("Todo pasa y todo queda", "pero lo nuestro"), l.map { it.text })
        assertEquals(5000, l[1].startMs)
    }

    @Test fun guionesYAlargues() {
        val p = Lyrics.attach(part(*row(5).toTypedArray()), "sol_ vi-a-je")
        assertEquals(listOf("sol", null, "vi-", "a-", "je"), p.notes.map { it.lyric })
    }

    @Test fun reemplazaLaLetraAnteriorYNoTocaNotas() {
        val base = part(*row(4).toTypedArray())
        val a = Lyrics.attach(base, "uno dos tres")
        val b = Lyrics.attach(a, "mesa rota")
        assertEquals(listOf("me-", "sa", "ro-", "ta"), b.notes.map { it.lyric })
        assertEquals(base.notes, b.notes.map { it.copy(lyric = null, newLine = false) })
        assertEquals(base, Lyrics.attach(a, "  \n "))
    }

    @Test fun lrc() {
        val l = Lyrics.parseLrc("\uFEFF[ar:Alguien]\n[00:12.50]Primera\n[00:05.1][01:02:030]Dos <00:06.00>veces\n[00:20]\n")
        assertEquals(listOf(LyricLine("Dos veces", 5100), LyricLine("Primera", 12500), LyricLine("", 20000), LyricLine("Dos veces", 62030)), l)
        assertEquals(listOf(LyricLine("hola"), LyricLine("chau")), Lyrics.parseLrc("hola\n\nchau\n"))
        assertEquals(500, Lyrics.parseLrc("[offset:500]\n[00:01.00]x")[0].startMs)
    }

    @Test fun dividirAcordes() {
        val chords = listOf(listOf(72, 67, 64), listOf(74, 67, 65), listOf(72, 67, 64), listOf(71, 67, 62))
        val p = Part("p", "Coro", chords.flatMapIndexed { i, c -> c.map { Note(i * 500, i * 500 + 500, it, lyric = if (it == c[0]) "la" else null, newLine = i == 0 && it == c[0]) } })
        val v = VoiceSplit.split(p, 3)
        assertEquals(listOf(listOf(72, 74, 72, 71), listOf(67, 67, 67, 67), listOf(64, 65, 64, 62)), v.map { x -> x.notes.map { it.pitch } })
        assertEquals(3, v.map { it.id }.toSet().size)
        assertTrue(v.all { it.notes[0].newLine && it.notes.all { n -> n.lyric == "la" } })
        val two = VoiceSplit.split(p, 2)
        assertEquals(listOf(72, 74, 72, 71), two[0].notes.map { it.pitch })
        assertEquals(listOf(64, 65, 64, 62), two[1].notes.map { it.pitch })
        assertEquals(1, VoiceSplit.split(Part("m", "M", listOf(Note(0, 1, 60))), 4).size)
    }

    /** Una pieza SATB aplastada en una sola pista vuelve a sus cuatro líneas. */
    @Test fun recuperaUnCoral() {
        val s = Catalog.score("amazing-grace")
        val v = VoiceSplit.split(Part("x", "Todo", s.parts.flatMap { it.notes }), 4)
        assertEquals(4, v.size)
        fun sounding(p: Part) = (100..s.endMs step 250).map { t -> p.notes.firstOrNull { it.startMs <= t && it.endMs > t }?.pitch }
        for (i in 0..3) {
            val a = sounding(s.parts[i]); val b = sounding(v[i])
            assertTrue("voz $i", a.indices.count { a[it] == b[it] } > a.size * 0.9)
        }
    }
}
