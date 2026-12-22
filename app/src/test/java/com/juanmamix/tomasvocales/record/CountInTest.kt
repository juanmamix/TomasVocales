package com.juanmamix.tomasvocales.record

import com.juanmamix.tomasvocales.audio.Routes
import com.juanmamix.tomasvocales.data.Beat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CountInTest {
    private val beats = (0 until 32).map { Beat(it * 500, it % 4 == 0) }

    @Test fun `cuenta desde el principio cae en tiempos negativos`() {
        val c = CountIn.of(0, 48000, beats, 4)
        assertEquals(listOf(-2000.0, -1500.0, -1000.0, -500.0), c.beatsMs)
        assertEquals(-2250.0, c.leadMs, 0.0); assertEquals(-108000L, c.leadFrame(48000))
        assertEquals(listOf(4, 4, 3, 2, 1, 1, 0), listOf(-2200.0, -1900.0, -1400.0, -900.0, -400.0, -1.0, 0.0).map { c.remaining(it) })
    }
    @Test fun `cuenta desde el medio queda en fase con la musica`() {
        val c = CountIn.of(48000L * 4 + 48 * 200, 48000, beats, 4) // 4,2 s: entre pulsos
        assertEquals(listOf(2000.0, 2500.0, 3000.0, 3500.0), c.beatsMs)
        assertEquals(1, c.remaining(4100.0)); assertEquals(0, c.remaining(4200.0))
    }
    @Test fun `sin pulsos, sin cuenta y despues del ultimo pulso`() {
        assertEquals(4, CountIn.of(96000, 48000, emptyList(), 4).beatsMs.size)
        val n = CountIn.of(96000, 48000, beats, 0); assertTrue(n.beatsMs.isEmpty()); assertEquals(0, n.remaining(0.0)); assertEquals(1750.0, n.leadMs, 0.0)
        assertEquals(19500.0, CountIn.of(48000L * 20, 48000, beats, 2).beatsMs.last(), 0.0)
        assertEquals(-1000.0, CountIn.of(0, 48000, beats.map { it.copy(ms = it.ms + 1000) }, 2).beatsMs.first(), 0.0)
    }
    @Test fun `curva de afinacion ida y vuelta`() {
        val f = File.createTempFile("curva", ".pitch"); val c = listOf(-40 to 60.25f, 0 to 61f, 20 to 72.5f)
        PitchCurve.write(f, c); assertEquals(c, PitchCurve.read(f)); assertTrue(PitchCurve.read(File("/no/existe")).isEmpty())
    }
    @Test fun `claves de ruta distintas por auricular`() {
        val a = Routes.describe(8, "WH-1000XM4"); val b = Routes.describe(8, "Galaxy Buds")
        assertNotEquals(a.key, b.key); assertEquals("Bluetooth · WH-1000XM4", a.label); assertTrue(a.isBluetooth && a.isHeadphones)
        assertTrue(!Routes.describe(2, "SM-A52").isHeadphones)
        assertEquals(a, Routes.pick(listOf(Routes.describe(2, ""), a, Routes.describe(4, "x")), listOf(2, 8, 4)))
    }
}
