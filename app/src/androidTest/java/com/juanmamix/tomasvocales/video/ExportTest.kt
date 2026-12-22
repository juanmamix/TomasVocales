package com.juanmamix.tomasvocales.video

import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.juanmamix.tomasvocales.data.Aspect
import com.juanmamix.tomasvocales.data.SilentMode
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Template
import com.juanmamix.tomasvocales.data.VideoLayout
import com.juanmamix.tomasvocales.jobs.JobHandle
import com.juanmamix.tomasvocales.music.TimedLine
import com.juanmamix.tomasvocales.music.TimedSyllable
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Exporta de verdad en el aparato y revisa el MP4. Los archivos quedan en Movies/TomasVocales para mirarlos con ffmpeg. */
@RunWith(AndroidJUnit4::class)
class ExportTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val cr = ctx.contentResolver

    private fun export(repo: SongRepository, song: Song, name: String, lyrics: List<TimedLine>? = null,
                       ladder: List<Float> = listOf(4f, 2f, 1f), job: JobHandle = JobHandle({ _, _ -> }, { true })): Uri {
        val t0 = System.currentTimeMillis()
        val uri = GridExport(ctx, repo, song.copy(title = name), Synthetic.CAMERA_MS, job, { a, b, _ -> Synthetic.click(a, b) }, lyrics, ladder = ladder).run()
        Log.i("ExportTest", "$name: ${System.currentTimeMillis() - t0} ms → $uri")
        return uri
    }

    private class Facts(val w: Int, val h: Int, val frames: Int, val videoPts: List<Long>, val audioUs: Long)

    private fun facts(uri: Uri): Facts {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        assertEquals(2, ex.trackCount)
        val v = (0..1).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "video/avc" }
        val f = ex.getTrackFormat(v)
        val audio = ex.getTrackFormat(1 - v)
        assertEquals("audio/mp4a-latm", audio.getString(MediaFormat.KEY_MIME))
        ex.selectTrack(v)
        val pts = ArrayList<Long>()
        while (ex.sampleTime >= 0) { pts.add(ex.sampleTime); ex.advance() }
        ex.release()
        return Facts(f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT), pts.size, pts.sorted(), audio.getLong(MediaFormat.KEY_DURATION))
    }

    private fun assertCfr(f: Facts, frames: Int) {
        assertEquals(frames, f.frames)
        f.videoPts.forEachIndexed { i, p -> assertEquals(i * 1_000_000.0 / 30, p.toDouble(), 60.0) }
        assertEquals(frames * 1_000_000.0 / 30, f.audioUs.toDouble(), 40_000.0)
    }

    private fun frame(uri: Uri, i: Int): Bitmap {
        val m = MediaMetadataRetriever()
        try { m.setDataSource(ctx, uri); return m.getFrameAtIndex(i)!! } finally { m.release() }
    }

    /** Punto (0..1) dentro de la celda del video derecho, teniendo en cuenta el recorte centrado. */
    private fun Bitmap.at(c: Cell, x: Float, y: Float): Int {
        val k = Crop.of(9 / 16f, c.w * width / (c.h * height))
        // Un punto recortado caería en la celda de al lado y se leería otra voz sin darse cuenta.
        check(x in k.l..k.r && y in k.t..k.b) { "($x, $y) queda fuera del recorte $k" }
        val px = (c.x + c.w * (x - k.l) / (k.r - k.l)) * width
        val py = (c.y + c.h * (y - k.t) / (k.b - k.t)) * height
        return getPixel(px.toInt().coerceIn(0, width - 1), py.toInt().coerceIn(0, height - 1))
    }

    private fun near(want: Int, got: Int, what: String, tol: Int = 40) {
        for (s in listOf(16, 8, 0)) assertEquals("$what: ${Integer.toHexString(want)} vs ${Integer.toHexString(got)}", (want shr s and 255).toFloat(), (got shr s and 255).toFloat(), tol.toFloat())
    }

    private fun light(p: Int) = ((p shr 16 and 255) + (p shr 8 and 255) + (p and 255)) / 3

    /** Lee el contador binario de la toma en esa celda. */
    private fun Bitmap.counter(c: Cell): Int = (0 until 8).fold(0) { a, b -> a * 2 + if (light(at(c, 0.14f + b * 0.1f, 0.615f)) > 128) 1 else 0 }

    private fun Bitmap.assertVoice(c: Cell, i: Int) {
        near(Synthetic.COLORS[i], at(c, 0.8f, 0.5f), "color de la voz $i")
        assertOnly(c, Synthetic.COLORS[i], "voz $i")
        // La F está derecha y no espejada.
        assertTrue("F izquierda $i", light(at(c, 0.30f, 0.54f)) > 170)
        assertTrue("F brazo $i", light(at(c, 0.68f, 0.38f)) > 170)
        near(Synthetic.COLORS[i], at(c, 0.68f, 0.52f), "hueco de la F $i")
    }

    /** Nada de otra voz en ningún lado de la celda: los bordes laterales y las esquinas son todos del mismo color. */
    private fun Bitmap.assertOnly(c: Cell, rgb: Int, what: String, tol: Int = 40) {
        for (v in listOf(0.2f, 0.35f, 0.5f, 0.72f, 0.8f, 0.97f)) for (u in listOf(0.03f, 0.97f)) {
            val x = ((c.x + c.w * u) * width).toInt(); val y = ((c.y + c.h * v) * height).toInt()
            // El contador es negro y puede llegar cerca del borde.
            if (light(getPixel(x, y)) > 12) near(rgb, getPixel(x, y), "$what en $u, $v", tol)
        }
    }

    private fun expectedCounter(song: Song, i: Int, songMs: Double) =
        ((songMs + 1000.0 / 60 - song.voices[i].finalTake!!.videoOffsetMs(Synthetic.CAMERA_MS)) * 30 / 1000).toInt()

    private fun rows() = cr.query(MediaStore.setIncludePending(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)),
        arrayOf(MediaStore.Video.Media._ID), null, null, null)!!.use { it.count }

    private fun leftovers() = File(ctx.cacheDir, "export").listFiles()?.size ?: 0

    @Test fun cuatroVocesDistintasOrientaciones() {
        val (repo, s) = Synthetic.song(ctx, 4, 2.0, VideoLayout(quality = 720, silentMode = SilentMode.ALWAYS, showInitials = false))
        val uri = export(repo, s, "t-cuatro")
        val f = facts(uri)
        assertEquals(setOf(720, 1280), setOf(f.w, f.h))
        frame(uri, 0).let { assertEquals(720 to 1280, it.width to it.height) } // ya girado, si el encoder solo acepta acostado
        assertCfr(f, 60)
        val cells = GridLayouts.cells(s.layout, s.voices.map { it.id })
        for (n in listOf(20, 50)) {
            val b = frame(uri, n)
            for (i in 0..3) {
                b.assertVoice(cells[i], i)
                assertEquals("cuadro $n voz $i", expectedCounter(s, i, n * 1000.0 / 30), b.counter(cells[i]))
            }
        }
        assertEquals(0, leftovers())
    }

    /** Nueve voces con distintos topes de decodificadores: las tandas no cambian ni un cuadro. */
    @Test fun nueveVocesPorTandas() {
        val (repo, s) = Synthetic.song(ctx, 9, 2.0, VideoLayout(quality = 720, gap = 8), w = 640, h = 368)
        for ((name, ladder) in listOf("t-nueve-k4" to listOf(4f), "t-nueve-k1" to listOf(1f))) {
            val uri = export(repo, s, name, ladder = ladder)
            assertCfr(facts(uri), 60)
            val cells = GridLayouts.cells(s.layout, s.voices.map { it.id })
            val b = frame(uri, 20)
            for (i in 0..8) {
                b.assertVoice(cells[i], i)
                assertEquals("$name voz $i", expectedCounter(s, i, 20 * 1000.0 / 30), b.counter(cells[i]))
            }
        }
    }

    /** Recorte → placa; MP4 corrupto, vacío o inexistente → placa; rango; título y letra. */
    @Test fun placasRangoTituloYLetra() {
        val (repo, s0) = Synthetic.song(ctx, 6, 2.0, VideoLayout(quality = 720, showTitle = true, showLyrics = true,
            rangeInFrame = 19200, rangeOutFrame = 19200 + 72000), w = 640, h = 368) { i, t ->
            when (i) { 0 -> t.copy(inFrame = 48000); 1 -> t.copy(outFrame = 48000); 4 -> t.copy(id = "sin", hasVideo = false); else -> t }
        }
        // v2: basura; v3: cortado a la mitad y sin índice; v4: sin video.
        val broken = s0.copy(voices = s0.voices.mapIndexed { i, v -> if (i in 2..3) v.copy(takes = v.takes.map { it.copy(id = "roto$i") }, finalTakeId = "roto$i") else v })
        repo.takeVideo(s0.id, "roto2").writeBytes(ByteArray(50_000) { (it * 31).toByte() })
        repo.takeVideo(s0.id, "roto3").writeBytes(repo.takeVideo(s0.id, "t3").readBytes().let { withoutIndex(it).copyOf(it.size / 2) })
        val lines = listOf(TimedLine(700, 1900, listOf("No", "che ", "de ", "paz, ", "no", "che ", "de ", "a", "mor").mapIndexed { i, x -> TimedSyllable(x, 700 + i * 140, 840 + i * 140) }))
        val uri = export(repo, broken, "t-placas", lines)
        assertCfr(facts(uri), 45)
        val cells = GridLayouts.cells(s0.layout, s0.voices.map { it.id })
        val plate = 0x1A343D
        fun corner(b: Bitmap, i: Int) = b.getPixel(((cells[i].x + cells[i].w * 0.92f) * b.width).toInt(), ((cells[i].y + cells[i].h * 0.93f) * b.height).toInt())
        val a = frame(uri, 6); val z = frame(uri, 40) // 0,6 s y 1,73 s de la canción
        near(plate, corner(a, 0), "v0 antes de entrar", 12); near(Synthetic.COLORS[0], corner(z, 0), "v0 cantando")
        near(Synthetic.COLORS[1], corner(a, 1), "v1 cantando"); near(plate, corner(z, 1), "v1 después de salir", 12)
        for (i in 2..4) for (b in listOf(a, z)) { near(plate, corner(b, i), "v$i sin video", 12); if (i < 4) b.assertOnly(cells[i], plate, "placa v$i", 12) } // sobre v4 pasa la letra
        near(Synthetic.COLORS[5], corner(z, 5), "v5")
    }

    /**
     * Fragmento de la canción que no cae en un borde de cuadro: el primer cuadro y la primera muestra son
     * los del tramo, el golpe suena con el destello, el título va al principio del tramo, y en ENTRANCES
     * quien ya cantaba está desde el arranque.
     */
    @Test fun fragmentoExacto() {
        val from = 24777L; val to = from + 60_123L // 0,516 s … 1,769 s
        val (repo, s0) = Synthetic.song(ctx, 4, 2.0, VideoLayout(quality = 480, template = Template.ENTRANCES, showTitle = true,
            showInitials = false, rangeInFrame = from, rangeOutFrame = to), w = 640, h = 368) { i, t ->
            when (i) { 2 -> t.copy(inFrame = 72000); 3 -> t.copy(outFrame = 20000); else -> t } // v2 entra a 1,5 s; v3 no canta en el tramo
        }
        val uri = export(repo, s0, "t-fragmento")
        val n = 38 // 60123 frames = 37,6 cuadros
        assertCfr(facts(uri), n)
        val fromMs = from / 48.0
        val two = GridLayouts.cells(s0.layout, listOf("v0", "v1"))
        frame(uri, 0).let { b -> for (i in 0..1) { b.assertVoice(two[i], i); assertEquals("primer cuadro $i", expectedCounter(s0, i, fromMs), b.counter(two[i])) } }
        val three = GridLayouts.cells(s0.layout, listOf("v0", "v1", "v2"))
        frame(uri, n - 1).let { b -> for (i in 0..2) assertEquals("último cuadro $i", expectedCounter(s0, i, fromMs + (n - 1) * 1000.0 / 30), b.counter(three[i])) }
        // Destello y golpe: mismo instante, contado desde el comienzo del tramo.
        val flash = (0 until n).first { k -> light(frame(uri, k).at(two[0], 0.8f, 0.5f)) > 200 } * 1000.0 / 30
        val click = clickMs(uri)
        Log.i("ExportTest", "fragmento: destello $flash ms, golpe $click ms, esperado ${Synthetic.FLASH_MS - fromMs}")
        assertEquals(Synthetic.FLASH_MS - fromMs, click, 2.0)
        assertEquals(click, flash, 1000.0 / 30)
    }

    private fun clickMs(uri: Uri): Double {
        val ex = MediaExtractor(); ex.setDataSource(ctx, uri, null)
        val a = (0..1).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        ex.selectTrack(a)
        assertEquals(0L, ex.sampleTime)
        val packets = ArrayList<ByteArray>(); val buf = java.nio.ByteBuffer.allocate(65536)
        while (true) { buf.clear(); val k = ex.readSampleData(buf, 0); if (k < 0) break; packets.add(ByteArray(k).also { buf.get(it) }); ex.advance() }
        val pcm = AacEncoder.decodeLeft(ex.getTrackFormat(a), packets)
        ex.release()
        return pcm.indexOfFirst { kotlin.math.abs(it.toInt()) > 6000 } / 48.0
    }

    /** Según la versión, Android pone el índice al final o al principio: cortar el archivo no alcanza para que falte. */
    private fun withoutIndex(b: ByteArray): ByteArray = b.copyOf().also { o ->
        for (i in 0 until o.size - 4) if (String(o, i, 4, Charsets.ISO_8859_1) == "moov") o[i] = 'x'.code.toByte()
    }

    /** Cortado a la mitad pero con el índice al principio: se ve su propio comienzo y nunca otra voz. */
    @Test fun cortadoConIndice() {
        val (repo, s) = Synthetic.song(ctx, 3, 2.0, VideoLayout(quality = 480, showInitials = false), w = 640, h = 368)
        val whole = repo.takeVideo(s.id, "t1").readBytes()
        repo.takeVideo(s.id, "medio").writeBytes(whole.copyOf(whole.size / 2))
        val t = s.copy(voices = s.voices.map { v -> if (v.id == "v1") v.copy(takes = v.takes.map { it.copy(id = "medio") }, finalTakeId = "medio") else v })
        val uri = export(repo, t, "t-medio")
        assertCfr(facts(uri), 60)
        val cells = GridLayouts.cells(s.layout, s.voices.map { it.id })
        val b = frame(uri, 55)
        b.assertVoice(cells[0], 0); b.assertVoice(cells[2], 2)
        val p = b.getPixel(((cells[1].x + cells[1].w * 0.95f) * b.width).toInt(), ((cells[1].y + cells[1].h * 0.9f) * b.height).toInt())
        b.assertOnly(cells[1], if (light(p) in 45..58) 0x1A343D else Synthetic.COLORS[1], "v1 cortada")
    }

    /** Un archivo que abre bien pero cuyo contenido está dañado a mitad: sigue el resto. */
    @Test fun contenidoDañadoAMitad() {
        val (repo, s) = Synthetic.song(ctx, 2, 2.0, VideoLayout(quality = 480), w = 640, h = 368)
        val good = repo.takeVideo(s.id, "t1")
        val bad = repo.takeVideo(s.id, "ruido")
        val bytes = good.readBytes()
        // El índice va al final; se ensucia el medio de los datos.
        for (i in bytes.size / 3 until bytes.size / 2) bytes[i] = (i * 7919 shr 3).toByte()
        bad.writeBytes(bytes)
        val t = s.copy(voices = s.voices.map { v -> if (v.id == "v1") v.copy(takes = v.takes.map { it.copy(id = "ruido") }, finalTakeId = "ruido") else v })
        val uri = export(repo, t, "t-ruido")
        assertCfr(facts(uri), 60)
        frame(uri, 40).assertVoice(GridLayouts.cells(s.layout, listOf("v0", "v1"))[0], 0)
    }

    /** El audio sigue sonando después del tramo: las dos pistas duran igual y el video se funde al fondo. */
    @Test fun colaDeReverb() {
        val (repo, s) = Synthetic.song(ctx, 1, 2.0, VideoLayout(quality = 480, showInitials = false, rangeInFrame = 24000, rangeOutFrame = 48000), w = 640, h = 368)
        val uri = GridExport(ctx, repo, s.copy(title = "t-cola"), Synthetic.CAMERA_MS, JobHandle({ _, _ -> }, { true }), { a, b, _ -> Synthetic.click(a, b + 48000) }, tail = 48000).run()
        assertCfr(facts(uri), 45)
        val full = Cell("v0", 0f, 0f, 1f, 1f)
        val held = expectedCounter(s, 0, 47_999 / 48.0)
        assertEquals(held, frame(uri, 15).counter(full)); assertEquals(held, frame(uri, 22).counter(full))
        near(0x10242B, frame(uri, 44).at(full, 0.5f, 0.5f), "fondo", 12)
        // El golpe (a 1,2 s de la canción) cae dentro de la cola y está entero.
        assertEquals(700.0, clickMs(uri), 2.0)
    }

    /** En el emulador, el decodificador por omisión abre bien y nunca entrega nada: tiene que seguir con el de Android. */
    @Test fun decodificadorTrabado() {
        val (repo, s) = Synthetic.song(ctx, 1, 2.0, VideoLayout(quality = 480, rangeOutFrame = 9600), w = 640, h = 368)
        VideoTrackDecoder.distrustHardware = false
        try { frame(export(repo, s, "t-trabado"), 3).assertVoice(Cell("v0", 0f, 0f, 1f, 1f), 0) } finally { VideoTrackDecoder.distrustHardware = true }
    }

    @Test fun otrasPlantillas() {
        val (repo, s) = Synthetic.song(ctx, 5, 2.0, VideoLayout(quality = 480), w = 640, h = 368)
        val lead = s.copy(layout = VideoLayout(quality = 480, aspect = Aspect.WIDE, template = Template.LEAD, leadVoiceId = "v2", gap = 12))
        val u = export(repo, lead, "t-solista")
        facts(u).let { assertEquals(854 to 480, it.w to it.h) }
        frame(u, 20).assertVoice(GridLayouts.cells(lead.layout, s.voices.map { it.id })[0], 2)
        val entra = s.copy(layout = VideoLayout(quality = 480, aspect = Aspect.PORTRAIT_4_5, template = Template.ENTRANCES),
            voices = s.voices.take(3).mapIndexed { i, v -> v.copy(takes = v.takes.map { it.copy(inFrame = if (i == 0) null else if (i == 1) 36000 else 66000) }) })
        val e = export(repo, entra, "t-entradas")
        facts(e).let { assertEquals(480 to 600, it.w to it.h); assertCfr(it, 60) }
        frame(e, 2).assertVoice(Cell("v0", 0f, 0f, 1f, 1f), 0)
        frame(e, 56).let { b -> GridLayouts.cells(entra.layout, listOf("v0", "v1", "v2")).forEachIndexed { i, c -> b.assertVoice(c, i) } }
    }

    @Test fun cancelarNoDejaNada() {
        val (repo, s) = Synthetic.song(ctx, 4, 2.0, VideoLayout(quality = 480))
        val before = rows()
        var fraction = 0f
        val job = JobHandle({ f, _ -> fraction = f }, { fraction < 0.4f })
        assertThrows(CancellationException::class.java) { export(repo, s, "t-cancelado", job = job) }
        assertEquals(before, rows())
        assertEquals(0, leftovers())
    }

    @Test fun erroresClaros() {
        val (repo, s) = Synthetic.song(ctx, 2, 2.0, VideoLayout(quality = 480), w = 640, h = 368)
        val before = rows()
        assertThrows(IllegalStateException::class.java) { export(repo, s.copy(voices = s.voices.map { it.copy(finalTakeId = null) }), "x") }
        assertThrows(IllegalStateException::class.java) { export(repo, s.copy(layout = s.layout.copy(rangeInFrame = 9, rangeOutFrame = 9)), "x") }
        // Una canción de 30 horas no entra en ningún teléfono.
        val huge = s.copy(lengthFrames = 48000L * 3600 * 300)
        val e = assertThrows(IllegalStateException::class.java) { export(repo, huge, "x") }
        assertTrue(e.message, e.message!!.matches(Regex("No alcanza el espacio\\. Liberá \\d+ MB")))
        // Falla la mezcla con la fila sin crear, y después con el video a medio hacer.
        assertThrows(IllegalStateException::class.java) {
            GridExport(ctx, repo, s, 60.0, JobHandle({ _, l -> if (l.startsWith("Armando")) error("se rompió") }, { true }), { a, b, _ -> Synthetic.click(a, b) }).run()
        }
        assertEquals(before, rows())
        assertEquals(0, leftovers())
    }

    @Test fun copiaLivianaYMiniatura() {
        val (repo, s) = Synthetic.song(ctx, 4, 2.0, VideoLayout(quality = 480, silentMode = SilentMode.ALWAYS, showInitials = false))
        for (i in 0..1) {
            repo.cacheDir(s.id).listFiles()!!.forEach { it.delete() }
            val mini = VideoFiles.thumbnail(repo, s.id, "t$i", 320)!!
            assertEquals(180 to 320, mini.width to mini.height)
            mini.assertVoice(Cell("", 0f, 0f, 1f, 1f), i)
            assertNotNull(VideoFiles.thumbnail(repo, s.id, "t$i", 320))
            val p = VideoFiles.ensureProxy(repo, s.id, "t$i")!!
            val info = VideoInfo.probe(p)!!
            assertEquals(listOf(360, 640, 0), listOf(info.width, info.height, info.rotation))
            val m = MediaMetadataRetriever()
            m.setDataSource(p.path)
            for (n in listOf(0, 31, 74)) m.getFrameAtIndex(n)!!.let { b ->
                b.assertVoice(Cell("", 0f, 0f, 1f, 1f), i)
                assertEquals(n, b.counter(Cell("", 0f, 0f, 1f, 1f)))
            }
            m.release()
            assertEquals(p.lastModified(), VideoFiles.ensureProxy(repo, s.id, "t$i")!!.lastModified())
        }
        repo.takeVideo(s.id, "nada").writeBytes(ByteArray(100))
        assertNull(VideoFiles.ensureProxy(repo, s.id, "nada"))
        assertNull(VideoFiles.thumbnail(repo, s.id, "nada"))
    }
}
