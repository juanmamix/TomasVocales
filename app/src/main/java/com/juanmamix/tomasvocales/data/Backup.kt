package com.juanmamix.tomasvocales.data

import kotlinx.serialization.encodeToString
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Copia de seguridad de una canción: un ZIP (.coro) con su song.json, las guías y las tomas. Sin caché. */
object Backup {
    private val name = Regex("(song\\.json|[A-Za-z0-9_.-]+|takes/[A-Za-z0-9_.-]+)")

    fun write(repo: SongRepository, songId: String, out: OutputStream, progress: (Float) -> Unit = {}) {
        val song = repo.get(songId) ?: error("La canción ya no existe")
        val dir = repo.dir(songId)
        val takes = song.voices.flatMap { it.activeTakes }.map { it.id }.toSet()
        val files = song.sources.map { File(dir, it.file) } +
            repo.takesDir(songId).listFiles().orEmpty().filter { f -> takes.any { f.name.startsWith("$it.") } }
        val total = files.sumOf { it.length() }.coerceAtLeast(1)
        var done = 0L
        ZipOutputStream(out.buffered(1 shl 16)).use { z ->
            z.setLevel(Deflater.BEST_SPEED)
            z.putNextEntry(ZipEntry("song.json"))
            z.write(SongRepository.json.encodeToString(song.copy(voices = song.voices.map { it.copy(takes = it.activeTakes) })).toByteArray())
            z.closeEntry()
            val buf = ByteArray(1 shl 16)
            for (f in files) {
                if (!f.exists()) continue
                z.putNextEntry(ZipEntry(f.relativeTo(dir).path))
                f.inputStream().use { i ->
                    while (true) { val n = i.read(buf); if (n < 0) break; z.write(buf, 0, n); done += n; progress(done.toFloat() / total) }
                }
                z.closeEntry()
            }
        }
    }

    /** Crea una canción NUEVA con lo que trae la copia; nunca pisa la que ya esté en el teléfono. */
    fun read(repo: SongRepository, input: InputStream, progress: (Long) -> Unit = {}): Song {
        val id = SongRepository.newId()
        val dir = repo.dir(id)
        var song: Song? = null
        try {
            ZipInputStream(input.buffered(1 shl 16)).use { z ->
                val buf = ByteArray(1 shl 16)
                var done = 0L
                while (true) {
                    val e = z.nextEntry ?: break
                    // Solo los nombres que escribe write(): nada de rutas hacia afuera de la carpeta.
                    if (e.isDirectory || !name.matches(e.name) || ".." in e.name) continue
                    if (e.name == "song.json") { song = SongRepository.json.decodeFromString<Song>(z.readBytes().decodeToString()); continue }
                    val f = File(dir, e.name); f.parentFile!!.mkdirs()
                    f.outputStream().use { o -> while (true) { val n = z.read(buf); if (n < 0) break; o.write(buf, 0, n); done += n; progress(done) } }
                }
            }
            val s = checkNotNull(song) { "Ese archivo no es una copia de Tomas Vocales" }
            return repo.create(s.copy(id = id, createdAt = System.currentTimeMillis()))
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw if (e is IllegalStateException || e is java.io.IOException) e else IllegalStateException("La copia está dañada", e)
        }
    }
}
