package com.juanmamix.tomasvocales.recorrido

import android.Manifest
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.data.LibraryItem
import com.juanmamix.tomasvocales.data.VocalRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/** De punta a punta, tocando la pantalla: canción del repertorio → fragmento → cuatro voces → mezcla → video. */
@RunWith(AndroidJUnit4::class)
class RecorridoTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val d = UiDevice.getInstance(ins)
    private val ctx = ins.targetContext
    private val dir = File(ctx.getExternalFilesDir(null), "recorrido").apply { mkdirs() }
    private var n = 0

    @Before fun permisos() {
        Configurator.getInstance().waitForIdleTimeout = 0
        for (p in listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
            runCatching { ins.uiAutomation.grantRuntimePermission(ctx.packageName, p) }
    }

    private fun foto(name: String) { Thread.sleep(500); d.takeScreenshot(File(dir, "%02d-%s.png".format(++n, name))) }
    private fun re(t: String) = Pattern.compile(".*" + Pattern.quote(t) + ".*", Pattern.CASE_INSENSITIVE or Pattern.DOTALL)
    private fun busca(t: String, ms: Long): UiObject2? {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            // Sin esto, lo que entra al desplazar una lista puede no aparecer nunca.
            if (android.os.Build.VERSION.SDK_INT >= 34) ins.uiAutomation.clearCache()
            val o = d.findObject(By.text(re(t))) ?: d.findObject(By.desc(re(t)))
            if (o != null) return o
            Thread.sleep(150)
        }
        return null
    }
    private fun ve(t: String, ms: Long = 20_000): UiObject2 = busca(t, ms) ?: run { foto("FALTA-${t.filter { it.isLetterOrDigit() }.take(20)}"); error("No aparece «$t». En pantalla: " + d.findObjects(By.pkg(ctx.packageName)).mapNotNull { runCatching { it.text ?: it.contentDescription }.getOrNull() }.joinToString(" | ").take(600)) }
    private fun toca(t: String, ms: Long = 20_000) { val b = ve(t, ms).visibleBounds; d.click(b.centerX(), b.centerY()); Thread.sleep(400) }

    /** Espera a que en ese pedazo de pantalla (fracciones) se vea la cámara del emulador: una casa verde. */
    private fun camara(que: String, x0: Float, y0: Float, x1: Float, y1: Float, ms: Long = 25_000) {
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < ms) {
            val b = ins.uiAutomation.takeScreenshot().copy(android.graphics.Bitmap.Config.ARGB_8888, false)
            var verdes = 0
            for (i in 0 until 20) for (j in 0 until 20) {
                val c = b.getPixel((b.width * (x0 + (x1 - x0) * (i + .5f) / 20)).toInt(), (b.height * (y0 + (y1 - y0) * (j + .5f) / 20)).toInt())
                val g = c shr 8 and 255; if (g > 90 && g > (c and 255) + 40 && g > (c shr 16 and 255) + 20) verdes++
            }
            if (verdes > 60) { android.util.Log.i("Recorrido", "$que: imagen a los ${System.currentTimeMillis() - t0} ms"); return }
            Thread.sleep(200)
        }
        foto("SIN-IMAGEN-$que"); error("$que: nunca se vio el video")
    }

    /** Baja por la lista hasta que aparezca. */
    private fun baja(t: String) { repeat(8) { if (busca(t, 600) != null) return; d.swipe(d.displayWidth / 2, d.displayHeight * 8 / 10, d.displayWidth / 2, d.displayHeight * 7 / 10, 25); Thread.sleep(400) }; ve(t, 500) }

    @Test fun deCeroAVideo() {
        d.wakeUp()
        ctx.startActivity(ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
        ve("Nueva canción", 60_000); foto("biblioteca")
        App.prefs.update { it.copy(range = VocalRange(43, 67, 47, 62)) }

        toca("Repertorio para"); ve("Noche de paz"); foto("repertorio")
        toca("Escuchar Noche de paz"); Thread.sleep(2500); foto("repertorio-suena")
        toca("Noche de paz"); toca("Cantar esta")
        ve("Agregar voz"); Thread.sleep(3000); foto("cancion")
        val song = (App.repo.items.value.first() as LibraryItem.Ok).song
        assertEquals(4, song.voices.size)
        toca("Escuchar todo"); Thread.sleep(3000); foto("cancion-suena"); toca("Pausar")
        toca("Tono"); Thread.sleep(500); foto("tono"); d.pressBack()

        toca("Toda la canción"); ve("Donde más voces"); foto("partes")
        toca("Cantar esta parte"); ve("Agregar voz"); foto("cancion-tramo")
        val f = App.repo.get(song.id)!!.focus!!
        // Un tramo de 5 s alcanza para probar y termina antes.
        App.repo.update(song.id) { s -> com.juanmamix.tomasvocales.data.Songs.addFragment(s, "Prueba", f.inMs, f.inMs + 5000) }
        Thread.sleep(500)

        for ((i, v) in song.voices.withIndex()) {
            toca("Grabar ${v.name}")
            ve("Grabar"); Thread.sleep(2500); if (i == 0) foto("grabar-antes")
            d.findObject(By.desc("Grabar"))!!.click()
            if (i == 0) { Thread.sleep(1800); foto("cuenta"); Thread.sleep(4500); foto("grabando") }
            ve("Es la final", 60_000); if (i == 0) foto("guardada")
            if (i == 0) { toca("Otra vez"); Thread.sleep(3000); ve("Es la final", 60_000) }
            toca("Es la final"); ve("Agregar voz")
        }
        val s = App.repo.get(song.id)!!
        for (v in s.voices) { val t = v.finalTake!!; assertTrue("Toma sin video: ${t.warnings}", t.hasVideo); assertTrue(t.vocalFrames > s.sampleRate * 4L) }
        assertEquals(2, s.voices[0].activeTakes.size)
        foto("cancion-completa")

        d.findObject(By.desc(re("${s.voices[0].name}, ")))!!.click()
        ve("Entro acá"); camara("tomas", .1f, .1f, .9f, .4f); foto("tomas")
        toca("Toma 1"); toca("Escuchar"); Thread.sleep(1500); camara("tomas-suena", .1f, .1f, .9f, .4f, 6_000); foto("tomas-suena"); toca("Pausar"); d.pressBack()

        toca("Mezcla"); ve("La sala"); toca("Escuchar la mezcla"); Thread.sleep(2500); foto("mezcla"); d.pressBack()

        toca("Video"); ve("Exportar video"); for ((i, x) in listOf(.24f, .51f).withIndex()) for ((j, y) in listOf(.05f, .25f).withIndex()) camara("video-$i$j", x, y, x + .24f, y + .15f); foto("video")
        toca("Franjas"); Thread.sleep(1500); foto("video-franjas"); toca("Grilla")
        baja("720"); Thread.sleep(600); toca("720"); foto("video-opciones"); toca("Exportar video"); Thread.sleep(1500); foto("exportando")
        ve("Tu coro está listo", 240_000); foto("listo")
        val uri = (App.jobs.jobs.value.first { it.id == "exp:${s.id}" }.status as com.juanmamix.tomasvocales.jobs.JobStatus.Done).result!!
        MediaMetadataRetriever().use { r ->
            r.setDataSource(ctx, android.net.Uri.parse(uri))
            assertEquals("720", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)); assertEquals("1280", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
            assertEquals("yes", r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong(); // El tramo más la cola de la reverb.
            val cola = com.juanmamix.tomasvocales.audio.OfflineMix.tailFrames(App.repo.get(s.id)!!) * 1000 / s.sampleRate
            assertTrue("dura $ms, cola $cola", ms in 5000 + cola - 150..5000 + cola + 150)
            File(dir, "cuadro.png").outputStream().use { o -> r.getFrameAtTime(2_500_000)!!.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o) }
        }
        d.pressBack(); d.pressBack(); ve("Nueva canción"); foto("biblioteca-final")

        toca("Ajustes de sonido"); ve("Papelera"); foto("ajustes")
        toca("Rango vocal"); toca("Medir de nuevo"); Thread.sleep(2000); foto("rango"); toca("Listo"); Thread.sleep(500); foto("rango-sin-voz")
    }
}
