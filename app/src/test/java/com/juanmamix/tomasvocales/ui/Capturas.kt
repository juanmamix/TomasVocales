package com.juanmamix.tomasvocales.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.onNodeWithContentDescription
import com.juanmamix.tomasvocales.audio.*
import com.juanmamix.tomasvocales.data.GuidePreset
import com.juanmamix.tomasvocales.jobs.*
import com.juanmamix.tomasvocales.music.CatalogEntry
import com.juanmamix.tomasvocales.record.*
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Capturas de cada pantalla (build/capturas/). Fallan si una pantalla no se puede componer. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi", application = android.app.Application::class)
@OptIn(ExperimentalRoborazziApi::class)
class Capturas {
    @get:Rule val rule = createComposeRule()

    private fun foto(name: String, before: () -> Unit = {}, content: @Composable () -> Unit) {
        System.setProperty("roborazzi.test.record", "true")
        rule.mainClock.autoAdvance = false
        rule.setContent { FacistolTheme { content() } }
        rule.mainClock.advanceTimeBy(900); before(); rule.mainClock.advanceTimeBy(900)
        captureScreenRoboImage("build/capturas/$name.png")
    }
    private fun clock(ms: Long) = mutableLongStateOf(ms)

    @Test fun biblioteca() = foto("01-biblioteca") { LibraryScreen(Fake.library, false, false, LibraryActions()) }
    @Test fun bibliotecaVacia() = foto("02-biblioteca-vacia") { LibraryScreen(emptyList(), true, false, LibraryActions()) }
    @Test fun cancion() = foto("03-cancion") { SongScreen(SongUi(Fake.song, lines = Fake.lines, range = Fake.range, inRange = mapOf("v4" to .6f)), clock(9000), SongActions()) }
    @Test fun tono() = foto("04-tono", { rule.onNodeWithText("Tono +2").performClick() }) {
        SongScreen(SongUi(Fake.song, lines = Fake.lines, range = Fake.range, fit = com.juanmamix.tomasvocales.music.FitSuggestion(-3, emptyMap(), .52f, .94f, .8f, 1f, emptyList())), clock(9000), SongActions())
    }

    private val route = com.juanmamix.tomasvocales.audio.AudioRoute("k", "Auriculares con cable", true, false)
    private fun rec(phase: RecPhase, p: Float? = null, n: Int = 0, saved: com.juanmamix.tomasvocales.data.Take? = null) = RecState(phase, true, n, 0, .2f, p?.let { PitchReading(it, .9f, .1f) }, route, true, saved)
    private val trail = (4000..9300 step 25).mapNotNull { ms -> val n = Fake.parts[0].notes.firstOrNull { ms in it.startMs..it.endMs } ?: return@mapNotNull null; PitchPoint(ms, n.pitch + 2 + (.25f * Math.sin(ms / 28.0) + (if (ms in 6800..7600) .9 else .0) - (if (ms - n.startMs < 120) .8 else .0)).toFloat()) }
    @Composable private fun Camara(m: androidx.compose.ui.Modifier) = androidx.compose.foundation.layout.Box(m.background(androidx.compose.ui.graphics.Color(0xFF8A7F78)))
    private fun recUi(r: RecState) = RecordUi(Fake.song, Fake.song.voices[0], r, Fake.lines, GuidePreset.MY_LINE_AND_BASE, false, 4)
    @Test fun grabar() = foto("05-grabar") { RecordScreen(recUi(rec(RecPhase.RECORDING, 72.7f)), clock(9300), { trail }, RecordActions()) { Camara(it) } }
    @Test fun grabarAntes() = foto("06-grabar-antes") { RecordScreen(recUi(rec(RecPhase.IDLE)), clock(0), { emptyList() }, RecordActions()) { Camara(it) } }
    @Test fun cuenta() = foto("07-cuenta") { RecordScreen(recUi(rec(RecPhase.COUNT_IN, n = 3)), clock(0), { emptyList() }, RecordActions()) { Camara(it) } }
    @Test fun guardada() = foto("08-guardada") { RecordScreen(recUi(rec(RecPhase.SAVED, saved = Fake.voices[0].takes[2])), clock(9300), { trail }, RecordActions()) { Camara(it) } }
    @Test fun tomas() = foto("09-tomas") { val v = Fake.voices[0]; TakesScreen(TakesUi(Fake.song, v, v.takes[2], v.takes[1], 1, peaks = Fake.peaks(), inMs = 1000, outMs = Fake.end - 1500L), clock(21000), TakesActions()) { Camara(it) } }
    @Test fun mezcla() = foto("10-mezcla") { MixScreen(MixUi(Fake.song, true, mapOf("v1" to .7f, "v2" to .5f)), clock(21000), MixActions()) }
    private val conFinales = Fake.song.copy(voices = Fake.voices.map { v -> val t = v.takes.ifEmpty { Fake.voices[1].takes }; v.copy(takes = t, finalTakeId = t[0].id) })
    @Test fun video() = foto("11-video") { VideoScreen(VideoUi(conFinales), clock(21000), VideoActions()) { Camara(it) } }
    @Test fun exportando() = foto("12-exportando") { VideoScreen(VideoUi(conFinales, job = JobInfo("e", JobKind.EXPORT, "x", "Video", .62f, "Componiendo la grilla")), clock(0), VideoActions()) { Camara(it) } }
    @Test fun nueva() = foto("13-nueva") { NewSongScreen({}, {}, {}, {}, {}, {}, null, null) }
    @Test fun pistas() = foto("14-pistas") { TracksScreen("Noche de paz", {}, Fake.parts.mapIndexed { i, p -> TrackChoice(p.id, listOf("Soprano", "Contralto", "Hombres", "Batería")[i], listOf("S", "C", "H", "B")[i], i, i < 3, p.notes, Fake.end.toLong(), listOf("Do4 a La5 · con letra", "Sol3 a Re5", "Acordes de 2 notas", "Percusión")[i], if (i == 2) 2 else 1) }, null, {}, {}, {}, { _, _ -> }, {}, null, false) }
    @Test fun repertorio() = foto("15-repertorio", { rule.onNodeWithText("Adeste fideles").performClick() }) { CatalogScreen(listOf(
        CatalogEntry("a", "Noche de paz", "Franz Gruber", "castellano", listOf("Soprano", "Contralto", "Tenor", "Bajo"), 90, 62000, 1, "Gruber (1787–1863), letra de Federico Fliedner (1845–1901)", listOf("navidad")),
        CatalogEntry("b", "Adeste fideles", "John F. Wade", "latín", listOf("Soprano", "Contralto", "Tenor", "Bajo"), 100, 75000, 2, "John Francis Wade (1711–1786)", listOf("navidad")),
        CatalogEntry("c", "Dona nobis pacem", "Tradicional", "latín", listOf("Voz 1", "Voz 2", "Voz 3"), 100, 75000, 2, "Tradicional", listOf("canon")),
        CatalogEntry("d", "Frère Jacques", "Tradicional", "francés", listOf("Voz 1", "Voz 2", "Voz 3", "Voz 4"), 100, 45000, 1, "Tradicional", listOf("canon"))), "a", {}, {}, {}) }
    @Test fun rango() = foto("16-rango") { RangeScreen(RangeTest.State(true, PitchReading(62.2f, .9f, .1f), (46..61).associateWith { if (it % 5 == 0) .4f else 1.2f }, 46, 61, .2f), null, null, {}, {}, {}, {}) }
    @Test fun rangoListo() = foto("17-rango-listo") { RangeScreen(RangeTest.State(), null, Fake.range, {}, {}, {}, {}) }
    @Test fun calibrar() = foto("18-calibrar") { CalibrateScreen(LatencyTest.State(true, 0, 7, 12, (0..5).toSet(), .3f), "Auriculares con cable", true, null, 60.0, {}, {}, {}, {}) }
    @Test fun ajustes() = foto("19-ajustes") { SettingsScreen(com.juanmamix.tomasvocales.data.Settings(range = Fake.range), "WH-1000XM4", 184.0, 4_300_000_000, listOf(TrashItem("", "", "", "Tenor, toma 2", "Noche de paz · se borra en 12 días")), true, {}, {}, {}, {}, {}, {}, {}) }
    @Test fun youtube() = foto("20-youtube") { YouTubeScreen("Noche de paz", null, {}, {}) }
    @Test fun masAjustes() = foto("21-toma-ajustes", { rule.onNodeWithContentDescription("Más ajustes de la toma").performClick() }) { val v = Fake.voices[0]; TakesScreen(TakesUi(Fake.song, v, v.takes[2], v.takes[1], 0, peaks = Fake.peaks(), inMs = 1000, outMs = Fake.end - 1500L), clock(21000), TakesActions()) { Camara(it) } }
    @Test fun partes() = foto("22-partes") { val ps = Fake.song.voices.mapNotNull { Fake.song.partOf(it) }; val d = com.juanmamix.tomasvocales.music.Fragments.density(ps, Fake.end); val ideas = com.juanmamix.tomasvocales.music.Fragments.suggest(ps, Fake.song.score!!.beats)
        PartsScreen(PartsUi(Fake.song, ideas[0].startMs.toLong(), ideas[0].endMs.toLong(), ideas, FloatArray(d.size) { d[it] / d.max() }, false, 4, 4), clock(ideas[0].startMs + 3000L), PartsActions()) }
    @Test fun cancionTramo() = foto("23-cancion-tramo") { val s = com.juanmamix.tomasvocales.data.Songs.addFragment(Fake.song, "amor, todo duerme ya", 6000, 24000); SongScreen(SongUi(s, lines = Fake.lines), clock(9300), SongActions()) }
    @Test fun famosas() = foto("24-famosas", { rule.onNodeWithText("Bohemian Rhapsody").performClick() }) { CatalogScreen(emptyList(), null, {}, {}, {}) }
}
