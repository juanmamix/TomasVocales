package com.juanmamix.tomasvocales.net

import com.juanmamix.tomasvocales.music.Catalog
import com.juanmamix.tomasvocales.music.MidiExport
import com.juanmamix.tomasvocales.music.ScoreImport
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/** Contra un servidor propio: nada de esto toca páginas de verdad. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DescargaTest {
    @get:Rule val tmp = TemporaryFolder()
    private class R(val body: ByteArray, val type: String, val disp: String? = null, val code: String = "200 OK")
    private val rutas = HashMap<String, R>(); private val pedidos = java.util.concurrent.CopyOnWriteArrayList<String>()
    private lateinit var srv: ServerSocket
    private val base get() = "http://127.0.0.1:${srv.localPort}"
    private val midi by lazy { MidiExport.write(Catalog.score("noche-de-paz")) }

    @Before fun abrir() {
        srv = ServerSocket(0)
        thread(isDaemon = true) { while (true) { val c = runCatching { srv.accept() }.getOrNull() ?: break; c.use {
            val r = c.getInputStream().bufferedReader(); val head = generateSequence { r.readLine()?.takeIf { l -> l.isNotEmpty() } }.toList(); pedidos += head.joinToString("\n")
            val x = rutas[head.first().split(' ')[1]] ?: R(ByteArray(0), "text/plain", code = "404 Not Found")
            val o = c.getOutputStream(); o.write("HTTP/1.1 ${x.code}\r\nContent-Type: ${x.type}\r\nContent-Length: ${x.body.size}\r\n${x.disp?.let { d -> "Content-Disposition: $d\r\n" } ?: ""}Connection: close\r\n\r\n".toByteArray()); o.write(x.body); o.flush()
        } } }
    }
    @After fun cerrar() = srv.close()
    private fun zip(vararg e: Pair<String, ByteArray>) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> e.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } }.toByteArray()
    private fun falla(ruta: String): String = assertThrows(DescargaException::class.java) { Descarga.traer(base + ruta, tmp.root) }.message!!

    @Test fun traeElMidiAunqueLePonganOtroNombre() {
        rutas["/uploads/81.mid"] = R(midi, "audio/midi"); rutas["/dl?id=3"] = R(midi, "application/octet-stream", "attachment; filename=\"Mi Cancion.mid\""); rutas["/getter-9"] = R(midi, "application/octet-stream")
        for (u in rutas.keys) { val f = Descarga.traer(base + u, tmp.root, "agente", "a=b", "https://x"); assertEquals("mid", f.extension); assertEquals(4, ScoreImport.parse(f.readBytes(), f.name).tracks.size); println("$u -> ${f.name}") }
        assertTrue(pedidos.first().contains("Cookie: a=b"))
        assertEquals("Mi Cancion.mid", Descarga.traer("$base/dl?id=3", tmp.root).name)
    }
    @Test fun abreZipsYNoSaleDeLaCarpeta() {
        rutas["/z.zip"] = R(zip("leeme.txt" to byteArrayOf(1), "../../afuera.mid" to midi), "application/zip"); rutas["/v.zip"] = R(zip("leeme.txt" to byteArrayOf(1)), "application/zip")
        rutas["/p.mxl"] = R(zip("META-INF/container.xml" to byteArrayOf(1), "score.xml" to byteArrayOf(1)), "application/zip")
        val f = Descarga.traer("$base/z.zip", tmp.root); assertEquals(tmp.root.canonicalPath, f.canonicalFile.parent); assertArrayEquals(midi, f.readBytes())
        assertEquals("p.mxl", Descarga.traer("$base/p.mxl", tmp.root).name); assertTrue("ningún MIDI" in falla("/v.zip"))
    }
    @Test fun explicaPorQueNoSePudo() {
        rutas["/h.mid"] = R("<!DOCTYPE html><html>entrá".toByteArray(), "text/html"); rutas["/p.mid"] = R(ByteArray(0), "text/plain", code = "403 Forbidden"); rutas["/x.exe"] = R(byteArrayOf(77, 90, 1), "application/octet-stream")
        assertTrue("otra página" in falla("/h.mid")); assertTrue("iniciar sesión" in falla("/p.mid")); assertTrue("404" in falla("/nada")); assertTrue("no es un MIDI" in falla("/x.exe"))
        assertThrows(DescargaException::class.java) { Descarga.traer("http://ejemplo.invalid/a.mid", tmp.root) }
        rutas["/g.mid"] = R(midi, "audio/midi"); assertThrows(DescargaException::class.java) { Descarga.traer("$base/g.mid", tmp.root, max = 100) }
        assertTrue("quedaron restos: ${tmp.root.list()!!.toList()}", tmp.root.list()!!.isEmpty())
    }
    @Test fun cualesSeBajanDirecto() {
        assertTrue(Descarga.esMusica("https://a.com/x/Cancion.MID?k=1")); assertTrue(Descarga.esMusica("https://a.com/base.mp3")); assertFalse(Descarga.esMusica("https://a.com/cancion.mid/ver")); assertFalse(Descarga.esMusica("https://a.com/"))
    }
    @Test fun letras() {
        rutas["/api/search?q=el+arroyo"] = R("""[{"id":1,"trackName":"El arroyo","artistName":"Coro","duration":200.0,"instrumental":false,"plainLyrics":"uno dos\ntres","syncedLyrics":null,"otro":9},
            {"id":2,"trackName":"El arroyo","artistName":"Coro","duration":95.4,"instrumental":false,"plainLyrics":null,"syncedLyrics":"[00:01.00] uno dos\n[00:03.50] tres"},
            {"id":3,"trackName":"El arroyo","artistName":"Otra","duration":300,"syncedLyrics":"[00:02.00] uno"},{"id":4,"trackName":"x","instrumental":true}]""".toByteArray(), "application/json")
        val l = BuscadorDeLetras.buscar(" el arroyo ", 96_000, base)
        assertEquals(listOf(2L, 3L, 1L), l.map { it.id }); assertEquals("uno dos\ntres", l[0].plain); assertNull(l[2].synced)
        rutas["/api/search?q=x"] = R("<html>".toByteArray(), "text/html"); assertThrows(DescargaException::class.java) { BuscadorDeLetras.buscar("x", 0, base) }
    }
}
