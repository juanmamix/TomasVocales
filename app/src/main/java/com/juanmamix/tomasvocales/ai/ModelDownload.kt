package com.juanmamix.tomasvocales.ai

import com.juanmamix.tomasvocales.jobs.JobHandle
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Error para mostrar tal cual. */
internal open class AiException(message: String, cause: Throwable? = null) : IOException(message, cause)
internal class NoSpaceException(cause: Throwable? = null) : AiException("No alcanza el espacio en el teléfono", cause)

/** Traduce el "disco lleno" del sistema. */
internal inline fun <T> noSpaceAware(block: () -> T): T = try {
    block()
} catch (e: IOException) {
    throw if (e.message?.contains("ENOSPC") == true || e.message?.contains("No space", true) == true) NoSpaceException(e) else e
}

/** Descarga de un archivo conocido (largo y SHA-256), que sigue donde quedó y solo aparece en su lugar si está sano. */
internal class ModelDownload(private val url: String, private val size: Long, private val sha256: String, private val retryMs: Long = 1500) {
    fun isReady(dest: File) = dest.length() == size

    fun ensure(dest: File, job: JobHandle): File {
        if (isReady(dest)) return dest
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        if (part.length() > size) part.delete()
        if (dest.parentFile!!.usableSpace < size - part.length() + 5_000_000) throw NoSpaceException()

        var failures = 0
        while (part.length() < size) {
            val before = part.length()
            try {
                fetch(part, job)
            } catch (e: AiException) {
                throw e
            } catch (e: IOException) {
                // Si avanzó algo, la conexión funciona: se vuelve a contar desde cero.
                failures = if (part.length() > before) 1 else failures + 1
                if (failures >= 3) throw AiException("Sin conexión. Lo descargado se guarda: al reintentar sigue desde ahí.", e)
                job.checkActive()
                Thread.sleep(retryMs * failures)
            }
        }
        job.progress(1f, "Verificando el modelo…")
        if (hash(part, job) != sha256) {
            part.delete()
            throw AiException("La descarga llegó dañada. Probá de nuevo.")
        }
        dest.delete()
        if (!part.renameTo(dest)) throw AiException("No se pudo guardar el modelo")
        return dest
    }

    private fun fetch(part: File, job: JobHandle) {
        val from = part.length()
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 20_000
            c.setRequestProperty("Accept-Encoding", "identity")
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            val append = when (val code = c.responseCode) {
                200 -> false // el servidor ignoró el pedido parcial: de cero
                206 -> true
                416 -> { part.delete(); throw IOException("Rango inválido") }
                in 500..599, 408, 429 -> throw IOException("El servidor respondió $code")
                else -> throw AiException("El modelo no está disponible para descargar (error $code)")
            }
            FileOutputStream(part, append).use { out ->
                c.inputStream.use { input ->
                    val buf = ByteArray(1 shl 16)
                    var done = if (append) from else 0L
                    while (true) {
                        val mb = done / 1e6
                        job.progress(done.toFloat() / size, "Descargando el modelo · %.0f de %.0f MB".format(mb, size / 1e6))
                        val n = input.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > size) { out.close(); part.delete(); throw AiException("La descarga no es el archivo esperado") }
                        noSpaceAware { out.write(buf, 0, n) }
                    }
                }
            }
            if (part.length() < size) throw IOException("Se cortó la descarga")
        } finally {
            c.disconnect()
        }
    }

    private fun hash(f: File, job: JobHandle): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s ->
            val b = ByteArray(1 shl 16)
            while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n); job.checkActive() }
        }
        return md.digest().toHex()
    }
}
