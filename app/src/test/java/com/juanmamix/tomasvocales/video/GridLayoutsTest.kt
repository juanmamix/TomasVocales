package com.juanmamix.tomasvocales.video

import com.juanmamix.tomasvocales.data.*
import com.juanmamix.tomasvocales.music.TimedLine
import com.juanmamix.tomasvocales.music.TimedSyllable
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class GridLayoutsTest {
    private fun ids(n: Int) = List(n) { "v$it" }
    private fun rowsOf(cells: List<Cell>) = cells.groupBy { (it.y * 1000).toInt() }.toSortedMap().values.map { it.size }

    /** Las celdas cubren el lienzo exactamente una vez. */
    private fun assertTiles(cells: List<Cell>, what: String) {
        assertEquals(what, 1f, cells.sumOf { (it.w * it.h).toDouble() }.toFloat(), 0.002f)
        for (a in cells) {
            assertTrue(what, a.x >= -1e-4 && a.y >= -1e-4 && a.x + a.w <= 1.0001 && a.y + a.h <= 1.0001)
            for (b in cells) if (a !== b) {
                val ox = minOf(a.x + a.w, b.x + b.w) - maxOf(a.x, b.x)
                val oy = minOf(a.y + a.h, b.y + b.h) - maxOf(a.y, b.y)
                assertTrue("$what se pisan $a $b", ox < 1e-3 || oy < 1e-3)
            }
        }
    }

    @Test fun todasLasPlantillasLlenanElLienzo() {
        for (aspect in Aspect.entries) for (t in Template.entries) for (n in 1..20) {
            val c = GridLayouts.cells(VideoLayout(aspect = aspect, template = t, leadVoiceId = "v1"), ids(n))
            assertEquals(n, c.size)
            assertEquals(ids(n).toSet(), c.map { it.voiceId }.toSet())
            assertTiles(c, "$aspect $t $n")
        }
    }

    @Test fun filasEnVertical() {
        fun r(n: Int) = rowsOf(GridLayouts.cells(VideoLayout(), ids(n)))
        assertEquals(listOf(1), r(1)); assertEquals(listOf(1, 1), r(2)); assertEquals(listOf(1, 2), r(3))
        assertEquals(listOf(2, 2), r(4)); assertEquals(listOf(2, 2, 1), r(5)); assertEquals(listOf(2, 2, 2), r(6))
        assertEquals(listOf(2, 2, 2, 1), r(7)); assertEquals(listOf(2, 2, 2, 2), r(8)); assertEquals(listOf(3, 3, 3), r(9))
        assertEquals(listOf(3, 3, 2, 2), r(10)); assertEquals(listOf(3, 3, 3, 2), r(11)); assertEquals(listOf(3, 3, 3, 3), r(12))
    }

    @Test fun filasEnHorizontal() {
        fun r(n: Int) = rowsOf(GridLayouts.cells(VideoLayout(aspect = Aspect.WIDE), ids(n)))
        for (n in 1..4) assertEquals(listOf(n), r(n))
        assertEquals(listOf(3, 2), r(5)); assertEquals(listOf(4, 4), r(8)); assertEquals(listOf(6, 6), r(12))
    }

    @Test fun solistaMasGrandeQueElResto() {
        for (aspect in Aspect.entries) for (n in 2..12) {
            val c = GridLayouts.cells(VideoLayout(aspect = aspect, template = Template.LEAD, leadVoiceId = "v1"), ids(n))
            assertEquals("v1", c[0].voiceId)
            assertTrue("$aspect $n", c.drop(1).all { it.w * it.h < c[0].w * c[0].h })
        }
        // Sin solista elegida (o si no está), la primera.
        assertEquals("v0", GridLayouts.cells(VideoLayout(template = Template.LEAD, leadVoiceId = "otra"), ids(3))[0].voiceId)
    }

    @Test fun franjas() {
        assertTrue(GridLayouts.cells(VideoLayout(template = Template.STRIPS), ids(4)).all { it.w == 1f })
        assertTrue(GridLayouts.cells(VideoLayout(template = Template.STRIPS, aspect = Aspect.WIDE), ids(4)).all { it.h == 1f })
    }

    @Test fun separacionSoloEntreCeldas() {
        val c = GridLayouts.cells(VideoLayout(gap = 20), ids(4))
        val (w, h) = GridLayouts.canvasSize(Aspect.VERTICAL, 1080)
        assertEquals(0f, c[0].x, 0f); assertEquals(1f, c[3].x + c[3].w, 1e-5f)
        assertEquals(0.02f * 1080, (c[1].x - c[0].x - c[0].w) * w, 0.1f)
        assertEquals(0.02f * 1080, (c[2].y - c[0].y - c[0].h) * h, 0.1f)
    }

    @Test fun tamaños() {
        assertEquals(1080 to 1920, GridLayouts.canvasSize(Aspect.VERTICAL, 1080))
        assertEquals(720 to 1280, GridLayouts.canvasSize(Aspect.VERTICAL, 720))
        assertEquals(1080 to 1350, GridLayouts.canvasSize(Aspect.PORTRAIT_4_5, 1080))
        assertEquals(720 to 900, GridLayouts.canvasSize(Aspect.PORTRAIT_4_5, 720))
        assertEquals(1080 to 1080, GridLayouts.canvasSize(Aspect.SQUARE, 1080))
        assertEquals(1920 to 1080, GridLayouts.canvasSize(Aspect.WIDE, 1080))
    }

    private fun song(vararg ins: Long?, layout: VideoLayout = VideoLayout()) = Song(
        id = "s", title = "Prueba", lengthFrames = 48000 * 20, createdAt = 0, layout = layout,
        voices = ins.mapIndexed { i, t ->
            Voice("v$i", "Voz $i", "$i", i, finalTakeId = "t$i", takes = listOf(
                Take("t$i", 1, 0, audioStartFrame = 0, videoStartMs = 0.0, latencyMs = 0.0, vocalFrames = 48000 * 10, inFrame = t)))
        })

    @Test fun lasVocesEntranDeAUna() {
        val l = VideoLayout(template = Template.ENTRANCES)
        val s = song(null, 48000L * 4, 48000L * 8, layout = l)
        fun at(sec: Double) = GridLayouts.cellsAt(l, s, (sec * 48000).toLong())
        assertEquals(listOf("v0"), at(0.0).map { it.voiceId })
        assertEquals(1f, at(3.4)[0].h, 0f)
        // A mitad de la animación, la nueva ya está en su lugar, debajo.
        val mid = at(3.75)
        assertEquals(listOf("v1", "v0"), mid.map { it.voiceId })
        assertEquals(0.5f, mid[0].y, 1e-4f); assertEquals(0.75f, mid[1].h, 0.01f)
        assertEquals(GridLayouts.cells(l, listOf("v0", "v1")), at(4.0))
        assertEquals(GridLayouts.cells(l, listOf("v0", "v1", "v2")), at(8.0))
        // Sin saltos: entre cuadros de 60 fps ningún borde se mueve más de 5% del lienzo.
        var prev = at(0.0).associateBy { it.voiceId }
        for (i in 1..20 * 60) {
            val now = at(i / 60.0).associateBy { it.voiceId }
            for ((id, c) in now) prev[id]?.let { p -> assertTrue("salto en $i", abs(p.y - c.y) < 0.06 && abs(p.x - c.x) < 0.06 && abs(p.h - c.h) < 0.06) }
            prev = now
        }
    }

    @Test fun entradasCasiJuntasVanJuntas() {
        val l = VideoLayout(template = Template.ENTRANCES)
        val s = song(48000L, 48000L * 6, 48000L * 6 + 9600, layout = l)
        assertEquals(listOf("v0"), GridLayouts.cellsAt(l, s, 0).map { it.voiceId }) // antes de que cante nadie
        assertEquals(3, GridLayouts.cellsAt(l, s, 48000L * 6).size)
    }

    @Test fun vocesSilenciadasOSinFinalNoVan() {
        val s = song(null, null, null)
        val t = s.copy(voices = s.voices.mapIndexed { i, v -> if (i == 0) v.copy(muted = true) else if (i == 1) v.copy(finalTakeId = null) else v })
        assertEquals(listOf("v2"), GridLayouts.voicesInVideo(t).map { it.id })
    }

    /** Al exportar un fragmento, las entradas cuentan desde su comienzo. */
    @Test fun fragmentoEnEntradas() {
        fun l(from: Double, to: Double) = VideoLayout(template = Template.ENTRANCES, rangeInFrame = (from * 48000).toLong(), rangeOutFrame = (to * 48000).toLong())
        fun at(l: VideoLayout, sec: Double) = GridLayouts.cellsAt(l, song(null, 48000L * 4, 48000L * 8, 48000L * 12, layout = l), (sec * 48000).toLong()).map { it.voiceId }
        // v0 canta 0–10 s, y las otras hasta el segundo 10 también (v3 queda sin nada).
        assertEquals(listOf("v0", "v1"), at(l(5.0, 9.0), 5.0))          // ya venían cantando
        assertEquals(listOf("v0", "v1"), at(l(3.8, 9.0), 3.8))          // entra enseguida: sin animación a medias
        assertEquals(GridLayouts.cells(VideoLayout(), listOf("v0", "v1")), l(3.8, 9.0).let { GridLayouts.cellsAt(it, song(null, 48000L * 4, layout = it), (3.8 * 48000).toLong()) })
        assertEquals(3, at(l(5.0, 9.0), 8.0).size)
        assertEquals(listOf("v0", "v1"), at(l(5.0, 7.0), 6.9))          // v2 entra después del tramo
        // En cualquier plantilla, quien no canta en el tramo no ocupa lugar; con "siempre", sí.
        val s = song(null, 48000L * 4, layout = VideoLayout(rangeInFrame = 0, rangeOutFrame = 48000L * 3))
        assertEquals(listOf("v0"), GridLayouts.voicesInVideo(s).map { it.id })
        assertEquals(2, GridLayouts.voicesInVideo(s.copy(layout = s.layout.copy(silentMode = SilentMode.ALWAYS))).size)
    }

    /** El video dura lo mismo que tramo + cola (±1 cuadro), sostiene el último instante y termina en el fondo. */
    @Test fun colaDeLaReverb() {
        val from = 24777L; val to = from + 60_123L; val tail = 70_000L
        val c = ExportClock(from, to, tail, 48000)
        assertEquals((60_123 + 70_000) / 48000.0, c.frames / 30.0, 1 / 30.0)
        assertTrue(c.frames / 30.0 >= c.audioFrames / 48000.0)
        assertEquals(from, c.songFrame(0)); assertEquals(from + 1600, c.songFrame(1))
        assertEquals(to - 1, c.songFrame(c.frames - 1))
        assertEquals(0f, c.fade(37), 0f); assertEquals(1f, c.fade(c.frames - 1), 0f)
        for (i in 1 until c.frames) assertTrue(c.fade(i) >= c.fade(i - 1) && c.songFrame(i) >= c.songFrame(i - 1))
        val dry = ExportClock(0, 48000, 0, 48000)
        assertEquals(30, dry.frames); assertEquals(0f, dry.fade(29), 0f); assertEquals(29 * 1600L, dry.songFrame(29))
    }

    @Test fun recorteYEncuadre() {
        val c = Crop.of(9 / 16f, 1f) // vertical en celda cuadrada: todo el ancho, 9/16 del alto
        assertEquals(0f, c.l, 1e-5f); assertEquals(9 / 16f, c.b - c.t, 1e-5f); assertEquals(0.5f, (c.t + c.b) / 2, 1e-5f)
        val z = Crop.of(1f, 1f, Framing(2f, 0f, 1f)) // el centro se limita al borde
        assertEquals(Crop(0f, 0.5f, 0.5f, 1f), z)
        assertEquals(Crop(0f, 0f, 1f, 1f), Crop.of(1f, 1f, Framing(0.2f, 0.9f, 0.9f)))
    }

    @Test fun placaTituloYLetra() {
        val s = song(48000L * 2, layout = VideoLayout(showTitle = true, showLyrics = true, rangeInFrame = 48000))
        val lines = listOf(
            TimedLine(3000, 4000, listOf(TimedSyllable("No", 3000, 3500), TimedSyllable("che ", 3500, 4000))),
            TimedLine(4200, 5000, listOf(TimedSyllable("paz", 4200, 5000))),
        )
        val b = SceneBuilder(s, 720, 1280, lyrics = lines)
        fun at(ms: Int) = b.at(ms * 48L)
        assertEquals(1f, at(1700).cells[0].plate, 0f)
        assertEquals(0.5f, at(1875).cells[0].plate, 0.01f)
        assertEquals(0f, at(2000).cells[0].plate, 0f)
        assertEquals(0f, at(9999).cells[0].plate, 0f)
        assertEquals(1f, at(10250).cells[0].plate, 0.01f)
        assertEquals(0f, at(900).title, 0f); assertEquals(1f, at(2000).title, 0f); assertEquals(0f, at(4000).title, 0f)
        assertNull(at(2600).lyric); assertEquals(0, at(3200).lyric!!.line); assertEquals(1, at(4000).lyric!!.line); assertNull(at(5700).lyric)
        val dim = SceneBuilder(s.copy(layout = s.layout.copy(silentMode = SilentMode.DIM)), 720, 1280).at(0).cells[0]
        assertEquals(0f, dim.plate, 0f); assertEquals(1f, dim.dim, 0f)
        assertEquals(1f, SceneBuilder(s, 720, 1280, setOf("v0")).at(48000 * 5).cells[0].plate, 0f)
    }

    /** Con la rama de música sin integrar (o una partitura rota) la letra falta, pero nada falla. */
    @Test fun letraSinPartituraUsaRenglonesConTiempo() {
        val s = song(0L, layout = VideoLayout(showLyrics = true)).copy(lyrics = listOf(LyricLine("Noche de paz", 1000), LyricLine("sin tiempo"), LyricLine("noche de amor", 3000)))
        val l = SceneBuilder.lyricsOf(s)
        assertEquals(listOf("Noche de paz", "noche de amor"), l.map { it.text })
        assertEquals(3000, l[0].endMs)
    }
}
