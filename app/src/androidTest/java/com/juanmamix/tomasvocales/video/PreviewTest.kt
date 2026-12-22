package com.juanmamix.tomasvocales.video

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.juanmamix.tomasvocales.data.Framing
import com.juanmamix.tomasvocales.data.SilentMode
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.Template
import com.juanmamix.tomasvocales.data.VideoLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** La vista previa dibuja sobre un ImageReader, así se puede leer lo que mostró. */
@RunWith(AndroidJUnit4::class)
class PreviewTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    /** Pantalla de mentira: guarda la última imagen y el color de un punto de cada una. */
    private class Screen(val w: Int, val h: Int, val probeX: Float = 0.9f, val probeY: Float = 0.5f) {
        private val thread = HandlerThread("pantalla").apply { start() }
        private val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        val surface get() = reader.surface
        @Volatile var last: Bitmap? = null
        val seen = java.util.Collections.synchronizedList(ArrayList<Int>())
        init {
            reader.setOnImageAvailableListener({ r ->
                r.acquireNextImage()?.use { im ->
                    val p = im.planes[0]
                    val b = Bitmap.createBitmap(p.rowStride / 4, h, Bitmap.Config.ARGB_8888)
                    b.copyPixelsFromBuffer(p.buffer)
                    val c = Bitmap.createBitmap(b, 0, 0, w, h)
                    seen.add(c.getPixel((probeX * w).toInt(), (probeY * h).toInt()))
                    last = c
                }
            }, Handler(thread.looper))
        }
        fun close() { reader.close(); thread.quitSafely() }
    }

    private fun light(p: Int) = ((p shr 16 and 255) + (p shr 8 and 255) + (p and 255)) / 3
    private fun Bitmap.at(c: Cell, x: Float, y: Float): Int {
        val k = Crop.of(9 / 16f, c.w * width / (c.h * height))
        return getPixel(((c.x + c.w * (x - k.l) / (k.r - k.l)) * width).toInt().coerceIn(0, width - 1), ((c.y + c.h * (y - k.t) / (k.b - k.t)) * height).toInt().coerceIn(0, height - 1))
    }
    private fun Bitmap.counter(c: Cell) = (0 until 8).fold(0) { a, b -> a * 2 + if (light(at(c, 0.14f + b * 0.1f, 0.615f)) > 128) 1 else 0 }

    /** Antes de que empiece el video de la toma se sostiene su primer cuadro. */
    private fun expected(song: Song, i: Int, songMs: Double) =
        ((songMs + 1000.0 / 60 - song.voices[i].finalTake!!.videoOffsetMs(Synthetic.CAMERA_MS)) * 30 / 1000).toInt().coerceAtLeast(0)

    private fun waitFor(what: String, timeoutMs: Long = 20_000, get: () -> Any?, want: Any?) {
        val t0 = SystemClock.uptimeMillis()
        var got: Any? = null
        while (SystemClock.uptimeMillis() - t0 < timeoutMs) {
            got = runCatching { get() }.getOrNull()
            if (got == want) { Log.i("PreviewTest", "$what: ${SystemClock.uptimeMillis() - t0} ms"); return }
            Thread.sleep(20)
        }
        assertEquals(what, want, got)
    }

    private fun save(b: Bitmap, name: String) = File(File(ctx.getExternalFilesDir(null), "recorrido").apply { mkdirs() }, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }

    @Test fun grillaSigueAlTransporte() {
        val (repo, s) = Synthetic.song(ctx, 4, 2.0, VideoLayout(quality = 720, silentMode = SilentMode.ALWAYS, showInitials = false), w = 640, h = 368)
        s.voices.forEach { assertNotNull(Proxies.ensure(repo, s.id, it.finalTakeId!!)) }
        val tr = Synthetic.FakeTransport(s.lengthFrames)
        val cells = GridLayouts.cells(s.layout, s.voices.map { it.id })
        val a = Screen(360, 640)
        val pv = VideoPreviews.grid(ctx, repo, s, tr)
        fun check(sc: Screen, ms: Int, what: String) = waitFor(what, get = { cells.map { sc.last!!.counter(it) } }, want = List(4) { expected(s, it, ms.toDouble()) })
        try {
            pv.setSurface(a.surface, a.w, a.h)
            check(a, 0, "arranque")
            for (ms in listOf(1500, 400, 433, 1900, 100)) { tr.seek(ms * 48L); check(a, ms, "salto a $ms") }

            // Reproduciendo (en cámara lenta: el emulador no llega a tiempo real) avanza y va en sincronía.
            tr.seek(300 * 48L); check(a, 300, "antes de reproducir")
            tr.speed = 0.15; a.seen.clear()
            tr.play()
            var worst = 0
            repeat(12) {
                Thread.sleep(400)
                val before = tr.positionFrames() / 48.0
                val b = a.last!!
                val off = (0..3).maxOf { kotlin.math.abs(b.counter(cells[it]) - expected(s, it, before)) }
                worst = maxOf(worst, off)
            }
            tr.pause()
            Log.i("PreviewTest", "reproduciendo: ${a.seen.size} cuadros, desvío máximo $worst")
            assertTrue("desvío $worst", worst <= 2)
            waitFor("pausa", get = { cells.map { a.last!!.counter(it) } }, want = List(4) { expected(s, it, tr.positionFrames() / 48.0) })
            save(a.last!!, "vista-grilla.png")

            // Cambio de superficie, con otra proporción: la imagen queda centrada.
            pv.setSurface(null, 0, 0)
            val b = Screen(480, 640)
            pv.setSurface(b.surface, b.w, b.h)
            tr.seek(1000 * 48L)
            waitFor("superficie nueva", get = { cells.map { Bitmap.createBitmap(b.last!!, 60, 0, 360, 640).counter(it) } }, want = List(4) { expected(s, it, 1000.0) })
            // Cambiar la composición en vivo.
            val two = s.copy(voices = s.voices.mapIndexed { i, v -> v.copy(muted = i >= 2) })
            val half = GridLayouts.cells(s.layout, listOf("v0", "v1"))
            pv.update(two)
            waitFor("dos voces", get = { half.map { Bitmap.createBitmap(b.last!!, 60, 0, 360, 640).counter(it) } }, want = List(2) { expected(s, it, 1000.0) })
            pv.setSurface(null, 0, 0); b.close()
        } finally { pv.release(); a.close() }
    }

    /** Un fragmento en ENTRANCES se ve igual que en el export: quien ya cantaba está desde el comienzo. */
    @Test fun fragmentoEnVivo() {
        val (repo, s) = Synthetic.song(ctx, 4, 2.0, VideoLayout(quality = 720, template = Template.ENTRANCES, showInitials = false,
            rangeInFrame = 24777, rangeOutFrame = 84900), w = 640, h = 368) { i, t ->
            when (i) { 2 -> t.copy(inFrame = 72000); 3 -> t.copy(outFrame = 20000); else -> t }
        }
        s.voices.forEach { Proxies.ensure(repo, s.id, it.finalTakeId!!) }
        val tr = Synthetic.FakeTransport(s.lengthFrames)
        val a = Screen(360, 640)
        val pv = VideoPreviews.grid(ctx, repo, s, tr)
        try {
            tr.seek(24777)
            pv.setSurface(a.surface, a.w, a.h)
            val two = GridLayouts.cells(s.layout, listOf("v0", "v1"))
            waitFor("comienzo del tramo", get = { two.map { a.last!!.counter(it) } }, want = List(2) { expected(s, it, 24777 / 48.0) })
            tr.seek(80_000)
            val three = GridLayouts.cells(s.layout, listOf("v0", "v1", "v2"))
            waitFor("las tres", get = { three.map { a.last!!.counter(it) } }, want = List(3) { expected(s, it, 80_000 / 48.0) })
        } finally { pv.release(); a.close() }
    }

    @Test fun compararTomasSinParpadeo() {
        val (repo, s0) = Synthetic.song(ctx, 2, 2.0, VideoLayout(), w = 640, h = 368)
        val takes = s0.voices.map { it.finalTake!! }
        val s = s0.copy(voices = listOf(s0.voices[0].copy(takes = takes)))
        takes.forEach { Proxies.ensure(repo, s.id, it.id) }
        val tr = Synthetic.FakeTransport(s.lengthFrames)
        val a = Screen(360, 640)
        val pv = VideoPreviews.takes(ctx, repo, s, "v0", takes.map { it.id }, tr)
        val full = Cell("v0", 0f, 0f, 1f, 1f)
        fun want(i: Int, ms: Double) = ((ms + 1000.0 / 60 - takes[i].videoOffsetMs(Synthetic.CAMERA_MS)) * 30 / 1000).toInt()
        fun near(p: Int, rgb: Int) = listOf(16, 8, 0).all { kotlin.math.abs((p shr it and 255) - (rgb shr it and 255)) < 40 }
        try {
            tr.seek(600 * 48L)
            pv.setSurface(a.surface, a.w, a.h)
            waitFor("toma A", get = { a.last!!.counter(full) to near(a.seen.last(), Synthetic.COLORS[0]) }, want = want(0, 600.0) to true)
            pv.show("t1")
            waitFor("toma B", get = { a.last!!.counter(full) to near(a.seen.last(), Synthetic.COLORS[1]) }, want = want(1, 600.0) to true)
            tr.speed = 0.15; a.seen.clear(); tr.play()
            repeat(10) { pv.show("t${it % 2}"); Thread.sleep(250) }
            tr.pause()
            val odd = a.seen.filter { p -> !near(p, Synthetic.COLORS[0]) && !near(p, Synthetic.COLORS[1]) }
            Log.i("PreviewTest", "A/B: ${a.seen.size} cuadros, ${odd.size} ajenos, ${a.seen.zipWithNext().count { (x, y) -> near(x, Synthetic.COLORS[0]) != near(y, Synthetic.COLORS[0]) }} cambios")
            assertTrue("cuadros que no son ni A ni B: ${odd.map(Integer::toHexString)}", odd.isEmpty() && a.seen.size > 8)
            // Encuadre en vivo: con zoom al centro, la F queda más grande.
            pv.show("t0"); tr.seek(600 * 48L)
            pv.update(s.copy(voices = s.voices.map { v -> v.copy(takes = v.takes.map { it.copy(framing = Framing(2f, 0.3f, 0.45f)) }) }))
            waitFor("encuadre", get = { light(a.last!!.getPixel(180, 320)) > 170 }, want = true)
            save(a.last!!, "vista-encuadre.png")
        } finally { pv.release(); a.close() }
    }
}
