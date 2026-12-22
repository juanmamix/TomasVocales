package com.juanmamix.tomasvocales.music

import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.VocalRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RangoTest {
    private val baritono = VocalRange(40, 64, 45, 60)
    private val mezzo = VocalRange(57, 81, 60, 74)

    @Test fun nombres() {
        assertEquals("Do4", NoteNames.of(60)); assertEquals("Fa#3", NoteNames.of(54)); assertEquals("Mi2", NoteNames.of(40))
        assertEquals("La3", NoteNames.of(57)); assertEquals("Si-1", NoteNames.of(11))
    }

    @Test fun siYaEntraNoSeToca() {
        val p = Part("a", "x", List(8) { Note(it * 500, it * 500 + 500, 48 + it) })
        val f = RangeFit.suggest(listOf(p), baritono)
        assertEquals(0, f.transpose); assertEquals(0, f.octaveShifts["a"]); assertEquals(1f, f.inRangeAfter); assertTrue(f.stillOut.isEmpty())
    }

    @Test fun unaPersonaCantaTodoElCoro() {
        for (e in Catalog.entries()) for (r in listOf(baritono, mezzo)) {
            val s = Catalog.score(e.id)
            val f = RangeFit.suggest(s.parts, r)
            assertTrue(f.transpose in -11..11 && f.octaveShifts.values.all { abs(it) <= 2 })
            assertEquals(s.parts.map { it.id }.toSet(), f.octaveShifts.keys)
            assertTrue("${e.id} $f", f.inRangeAfter >= 0.97f && f.inRangeAfter >= f.inRangeBefore)
            // Lo informado coincide con lo que se obtiene aplicándolo.
            for (p in s.parts) {
                val x = RangeFit.inRange(p, f.transpose + 12 * f.octaveShifts[p.id]!!, r)
                assertEquals("${e.id} ${p.id}", p.id in f.stillOut, x < 1f)
            }
        }
    }

    @Test fun baritonoBajaLaSopranoUnaOctava() {
        val f = RangeFit.suggest(Catalog.score("noche-de-paz").parts, baritono)
        assertTrue(f.toString(), f.octaveShifts["S"] == -1 && abs(f.transpose) <= 6 && f.stillOut.isEmpty())
        val g = RangeFit.suggest(Catalog.score("noche-de-paz").parts, mezzo)
        assertTrue(g.toString(), g.octaveShifts["S"] == 0 && g.octaveShifts["B"]!! >= 1)
    }

    @Test fun sinNotas() {
        val f = RangeFit.suggest(listOf(Part("a", "x", emptyList())), mezzo)
        assertEquals(0, f.transpose); assertTrue(f.stillOut.isEmpty())
    }

    @Test fun afinacion() {
        val p = Part("a", "x", listOf(Note(0, 1000, 60), Note(1000, 2000, 64)))
        fun curve(f: (Int) -> Float) = (0 until 2000 step 10).map { it to f(it) }
        assertEquals(100, Tuning.score(p, 0, curve { if (it < 1000) 60.2f else 63.7f }, 0, 2000))
        assertEquals(100, Tuning.score(p, 0, curve { if (it < 1000) 48f else 76f }, 0, 2000)) // octava indistinta
        assertEquals(100, Tuning.score(p, -2, curve { if (it < 1000) 58f else 62f }, 0, 2000))
        assertEquals(50, Tuning.score(p, 0, curve { 60f }, 0, 2000)!!.let { Math.round(it / 10f) * 10 })
        assertEquals(0, Tuning.score(p, 0, curve { 0f }, 0, 2000))
        assertEquals(100, Tuning.score(p, 0, curve { 60f }, 0, 1000))
        assertNull(Tuning.score(p, 0, curve { 60f }, 3000, 4000))
    }
}
