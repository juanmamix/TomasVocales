package com.juanmamix.tomasvocales.ui

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.data.*
import com.juanmamix.tomasvocales.music.Catalog
import com.juanmamix.tomasvocales.music.Fragments
import com.juanmamix.tomasvocales.music.MidiExport
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/** El camino de «traigo un MIDI»: archivo → pistas → canción, más copia de seguridad y sugerencias. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
class ImportarTest {
    private val app = ApplicationProvider.getApplicationContext<App>()
    private fun espera(ms: Long = 20_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok() && System.currentTimeMillis() < end) { shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20) }; assertTrue("se quedó esperando", ok()) }

    @Test fun midiConLetraHastaCancion() {
        App.repo.loadAll(); App.prefs.update { it.copy(range = VocalRange(43, 67, 47, 62)) }
        val sc = Catalog.score("noche-de-paz")
        val f = File(app.cacheDir, "Mi cancion.kar").apply { writeBytes(MidiExport.write(sc)) }
        val vm = ImportViewModel()
        vm.want(FAMOUS[0]); var ready = false
        vm.openScore(Uri.fromFile(f)) { ready = true }
        espera { ready || vm.error.value != null }
        assertNull(vm.error.value)
        assertEquals("Bohemian Rhapsody", vm.title.value)
        assertEquals(4, vm.tracks.value.size); assertEquals(4, vm.tracks.value.map { it.initial }.toSet().size)
        vm.change(vm.tracks.value[3].copy(on = false))
        var id: String? = null; vm.done { id = it }; espera { id != null || vm.error.value != null }
        val s = App.repo.get(id!!)!!
        assertEquals("Queen", s.subtitle); assertEquals(3, s.voices.size); assertEquals(3, s.score!!.parts.size)
        assertTrue("sin letra", linesFor(s, s.voices[0]).size >= 6)
        assertTrue(s.voices.all { s.partOf(it) != null })

        val out = ByteArrayOutputStream(); Backup.write(App.repo, s.id, out)
        val back = Backup.read(App.repo, out.toByteArray().inputStream())
        assertNotEquals(s.id, back.id); assertEquals(s.copy(id = "", createdAt = 0), back.copy(id = "", createdAt = 0))
    }

    @Test fun todoElRepertorioSeAbreYSugiere() {
        for (e in Catalog.entries()) {
            val sc = Catalog.score(e.id)
            assertEquals(e.id, e.voices.size, sc.parts.size)
            val ideas = Fragments.suggest(sc.parts, sc.beats)
            println("${e.title}: " + ideas.joinToString { "${it.voices}v ${it.startMs / 1000}-${it.endMs / 1000}s «${it.title}»" })
            assertTrue("${e.title} sin sugerencias", ideas.isNotEmpty())
            assertTrue(ideas.all { it.lengthMs in 7_900..40_100 && it.endMs <= sc.endMs + 100 })
        }
    }

    @Test fun laLetraConTiemposReemplazaALasSilabasYLaPlanaSeReparte() {
        val s = Song("x", title = "x", lengthFrames = 1, createdAt = 0, score = Catalog.score("noche-de-paz"), voices = Catalog.score("noche-de-paz").parts.mapIndexed { i, p -> Voice("v$i", p.name, "$i", i, p.id) })
        val t = withLyrics(s, "[00:01.00]la la\n[00:03.00]le le"); assertEquals(listOf("la la", "le le"), linesFor(t, t.voices[0]).map { it.text }); assertEquals(1000, linesFor(t, null)[0].startMs)
        val p = withLyrics(t, "ma-ma ma-ma\npa-pa"); assertTrue(p.voices.all { v -> p.partOf(v)!!.notes.any { it.lyric != null } }); assertTrue(linesFor(p, p.voices[1])[0].text.startsWith("mama"))
    }

    @Test fun unZipCualquieraNoEntra() {
        App.repo.loadAll()
        val z = ByteArrayOutputStream().also { o -> java.util.zip.ZipOutputStream(o).use { it.putNextEntry(java.util.zip.ZipEntry("../../fuera.txt")); it.write(1); it.closeEntry() } }.toByteArray()
        assertThrows(IllegalStateException::class.java) { Backup.read(App.repo, z.inputStream()) }
        assertFalse(File(app.filesDir, "fuera.txt").exists()); assertTrue(App.repo.items.value.isEmpty())
    }
}
