package com.juanmamix.tomasvocales.net

import android.webkit.URLUtil
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipInputStream

class DescargaException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Trae un archivo de música que la persona eligió en una página. Solo por HTTPS y solo si es lo que dice ser. */
object Descarga {
    val PARTITURAS = setOf("mid", "midi", "kar", "xml", "musicxml", "mxl")
    val AUDIOS = setOf("mp3", "m4a", "wav", "ogg", "opus", "flac", "aac")
    private const val MAX = 200L * 1024 * 1024

    fun extension(url: String) = url.substringBefore('#').substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
    /** Links que el navegador interno trae directo en vez de abrir. */
    fun esMusica(url: String) = extension(url).let { it in PARTITURAS && it != "xml" || it in AUDIOS }

    fun traer(url: String, dir: File, agent: String? = null, cookie: String? = null, referer: String? = null, disposition: String? = null, max: Long = MAX): File {
        val c = try { abrir(url, agent, cookie, referer) } catch (e: IOException) { throw DescargaException("Sin conexión con esa página", e) }
        try {
            val code = c.responseCode
            if (code == 401 || code == 403) throw DescargaException("Esa página pide iniciar sesión para bajar el archivo. Probá abrirla en el navegador.")
            if (code !in 200..299) throw DescargaException("La página no entregó el archivo (error $code)")
            if (c.contentLengthLong > max) throw DescargaException("Ese archivo es demasiado grande")
            val name = limpio(URLUtil.guessFileName(c.url.toString(), c.getHeaderField("Content-Disposition") ?: disposition, c.contentType?.substringBefore(';')))
            dir.mkdirs()
            val part = File.createTempFile("bajada", null, dir)
            try {
                c.inputStream.use { i -> part.outputStream().use { o ->
                    val b = ByteArray(1 shl 16); var n = 0L
                    while (true) { val k = i.read(b); if (k < 0) break; n += k; if (n > max) throw DescargaException("Ese archivo es demasiado grande"); o.write(b, 0, k) }
                } }
                return reconocer(part, name, dir)
            } finally { part.delete() }
        } catch (e: IOException) { throw DescargaException("Se cortó la descarga. Probá de nuevo.", e) } finally { c.disconnect() }
    }

    private fun abrir(url: String, agent: String?, cookie: String?, referer: String?): HttpURLConnection {
        val u = URL(url); if (!url.startsWith("https://") && u.host != "127.0.0.1") throw DescargaException("Esa página no es segura (no usa https)")
        return (u.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 25_000
            agent?.let { setRequestProperty("User-Agent", it) }; cookie?.let { setRequestProperty("Cookie", it) }; referer?.let { setRequestProperty("Referer", it) }
        }
    }

    private fun limpio(n: String) = n.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^\\p{L}\\p{N} ._()'-]"), "_").takeLast(90).trimStart('.').ifBlank { "archivo" }

    /** El contenido manda sobre el nombre: muchas páginas entregan un MIDI llamado «download.bin», o una página de error. */
    internal fun reconocer(part: File, name: String, dir: File): File {
        val head = ByteArray(512); val n = part.inputStream().use { it.read(head) }.coerceAtLeast(0)
        val s = String(head, 0, n, Charsets.ISO_8859_1)
        val base = name.substringBeforeLast('.').ifBlank { "archivo" }; val ext = name.substringAfterLast('.', "").lowercase()
        fun como(e: String, bytes: File = part) = File(dir, "$base.$e").also { bytes.copyTo(it, overwrite = true) }
        return when {
            s.startsWith("MThd") || s.startsWith("RIFF") && "RMID" in s.take(16) -> como(if (ext == "kar") "kar" else "mid")
            s.startsWith("PK") -> desdeZip(part, base, dir)
            Regex("^\\W{0,4}(<!doctype html|<html)", RegexOption.IGNORE_CASE).containsMatchIn(s.trimStart()) -> throw DescargaException("La página mandó otra página en vez del archivo. A veces hay que iniciar sesión, o tocar otro botón de descarga.")
            "<score-partwise" in s || "<score-timewise" in s || "<?xml" in s && ext in setOf("xml", "musicxml") -> como("musicxml")
            ext in AUDIOS -> como(ext)
            s.startsWith("ID3") || n > 1 && head[0] == 0xFF.toByte() && head[1].toInt() and 0xE0 == 0xE0 -> como("mp3")
            s.startsWith("OggS") -> como("ogg"); s.startsWith("fLaC") -> como("flac"); s.startsWith("RIFF") -> como("wav"); "ftyp" in s.take(12) -> como("m4a")
            else -> throw DescargaException("Bajé «$name», pero no es un MIDI, una partitura ni un audio")
        }
    }

    /** Un .mxl es un zip; otras páginas entregan el MIDI adentro de uno. */
    private fun desdeZip(z: File, base: String, dir: File): File {
        ZipInputStream(z.inputStream()).use { i ->
            while (true) {
                val e = i.nextEntry ?: break; val ext = e.name.substringAfterLast('.', "").lowercase()
                if (e.name == "META-INF/container.xml") return File(dir, "$base.mxl").also { z.copyTo(it, overwrite = true) }
                if (!e.isDirectory && !e.name.startsWith("__MACOSX") && ext in setOf("mid", "midi", "kar", "musicxml", "mxl")) {
                    val out = File(dir, limpio(e.name))
                    out.outputStream().use { o -> val b = ByteArray(1 shl 14); var n = 0L; while (true) { val k = i.read(b); if (k < 0) break; n += k; if (n > 40_000_000) throw DescargaException("Ese archivo es demasiado grande"); o.write(b, 0, k) } }
                    return out
                }
            }
        }
        throw DescargaException("Ese .zip no trae ningún MIDI ni partitura")
    }

    internal fun texto(url: String, agent: String): String {
        val c = try { abrir(url, agent, null, null) } catch (e: IOException) { throw DescargaException("Sin conexión", e) }
        try {
            if (c.responseCode !in 200..299) throw DescargaException("El buscador de letras no responde (error ${c.responseCode}). Probá en un rato.")
            return c.inputStream.use { i -> val o = java.io.ByteArrayOutputStream(); val b = ByteArray(1 shl 14); while (true) { val k = i.read(b); if (k < 0) break; o.write(b, 0, k); if (o.size() > 8_000_000) throw DescargaException("Respuesta demasiado grande") }; o.toString("UTF-8") }
        } catch (e: IOException) { throw DescargaException("No pude conectarme al buscador de letras. Fijate si tenés internet.", e) } finally { c.disconnect() }
    }
}

/** LRCLIB: letras que sube la gente, muchas con el tiempo de cada renglón. No pide cuenta. Solo se le manda lo que se busca. */
object BuscadorDeLetras {
    @Serializable
    data class Letra(val id: Long = 0, val trackName: String? = null, val artistName: String? = null, val albumName: String? = null, val duration: Double? = null, val instrumental: Boolean = false, val plainLyrics: String? = null, val syncedLyrics: String? = null) {
        val synced get() = syncedLyrics?.takeIf { it.isNotBlank() }
        val plain get() = plainLyrics?.takeIf { it.isNotBlank() } ?: synced?.lines()?.joinToString("\n") { it.replace(Regex("\\[[^]]*]|<\\d+:[^>]*>"), "").trim() }
    }

    private const val AGENT = "vocal-practice-app/1.0 (Android)"
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    fun buscar(q: String, songMs: Long = 0, base: String = "https://lrclib.net"): List<Letra> =
        ordenar(leer(Descarga.texto("$base/api/search?q=" + URLEncoder.encode(q.trim(), "UTF-8"), AGENT)), songMs)

    internal fun leer(t: String): List<Letra> = try { json.decodeFromString<List<Letra>>(t) } catch (e: IllegalArgumentException) { throw DescargaException("El buscador de letras contestó algo que no entiendo", e) }

    /** Primero las que tienen tiempos; entre esas, las que duran parecido a la canción. Sin repetidas. */
    internal fun ordenar(l: List<Letra>, songMs: Long) = l.filter { !it.instrumental && it.plain != null }
        .distinctBy { listOf(it.trackName?.lowercase(), it.artistName?.lowercase(), it.duration?.toInt(), it.synced != null) }
        .sortedWith(compareBy({ it.synced == null }, { if (songMs > 0) kotlin.math.abs((it.duration ?: 1e4) * 1000 - songMs) else 0.0 })).take(20)
}
