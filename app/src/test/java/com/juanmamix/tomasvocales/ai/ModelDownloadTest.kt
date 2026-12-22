package com.juanmamix.tomasvocales.ai

import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.random.Random

class ModelDownloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val data = Random(3).nextBytes(600_000)
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val asked = CopyOnWriteArrayList<Long>()
    @Volatile private var cutAfter = Int.MAX_VALUE
    @Volatile private var ranges = true
    @Volatile private var status = 0
    private val url = "http://127.0.0.1:${server.localPort}/m"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { s ->
                    val head = generateSequence(s.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
                    val from = head.firstOrNull { it.startsWith("Range: bytes=") }?.substringAfter('=')?.trimEnd('-')?.toLong() ?: 0
                    asked += from
                    val at = if (ranges) from.toInt() else 0
                    val code = if (status != 0) status else if (at > 0) 206 else 200
                    val out = s.getOutputStream()
                    out.write("HTTP/1.1 $code X\r\nContent-Length: ${data.size - at}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(data, at, minOf(cutAfter, data.size - at))
                    out.flush()
                }
            }
        }
    }

    @After fun close() = server.close()
    private fun dl(sha: String = sha256(data), u: String = url) = ModelDownload(u, data.size.toLong(), sha, retryMs = 1)
    private fun dest() = File(tmp.newFolder(), "models/m.onnx")

    @Test fun siSeCortaSigueDondeQuedo() {
        cutAfter = 250_000
        val d = dest()
        dl().ensure(d, job())
        assertArrayEquals(data, d.readBytes())
        assertEquals(0L, asked[0]); assertTrue(asked[1] > 0)
        assertFalse(File(d.path + ".part").exists())
        dl().ensure(d, job()); assertTrue(dl().isReady(d))
    }

    @Test fun servidorSinRangos() {
        ranges = false
        val d = dest(); d.parentFile!!.mkdirs(); File(d.path + ".part").writeBytes(ByteArray(1000))
        dl().ensure(d, job())
        assertArrayEquals(data, d.readBytes())
    }

    @Test fun huellaEquivocada() {
        val d = dest()
        val e = runCatching { dl("00").ensure(d, job()) }.exceptionOrNull()
        assertTrue("$e", e is AiException && "dañada" in e.message!!)
        assertFalse(d.exists() || File(d.path + ".part").exists())
    }

    @Test fun sinConexionYNoEncontrado() {
        server.close()
        assertTrue(runCatching { dl().ensure(dest(), job()) }.exceptionOrNull()!!.message!!.startsWith("Sin conexión"))
    }

    @Test fun error404() {
        status = 404
        val e = runCatching { dl().ensure(dest(), job()) }.exceptionOrNull()
        assertTrue("$e", "404" in e!!.message!!); assertEquals(1, asked.size)
    }

    /** Con la URL verdadera; solo si se pide (TOMAS_IA_RED=1), porque baja 30 MB. */
    @Test fun descargaReal() {
        assumeTrue(System.getenv("TOMAS_IA_RED") == "1")
        val d = dest(); var on = true
        assertTrue(runCatching { ModelStore.separation.ensure(d, job({ on }) { f, _ -> if (f > .3f) on = false }) }.isFailure)
        val half = File(d.path + ".part").length()
        println("IA descarga real: cortada en $half, sigue")
        val seen = ArrayList<Float>()
        ModelStore.separation.ensure(d, job { f, _ -> seen += f })
        assertTrue("reanudó", half > 5_000_000 && seen.first() > .15f)
        assertTrue(ModelStore.separation.isReady(d))
    }

    @Test fun cancelarGuardaLoBajado() {
        val d = dest(); var on = true
        val e = runCatching { dl().ensure(d, job({ on }) { f, _ -> if (f > .4f) on = false }) }.exceptionOrNull()
        assertTrue("$e", e is CancellationException)
        assertTrue(File(d.path + ".part").length() > 200_000)
        dl().ensure(d, job()); assertArrayEquals(data, d.readBytes())
    }
}
