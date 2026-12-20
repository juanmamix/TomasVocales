package com.juanmamix.tomasvocales.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.juanmamix.tomasvocales.audio.GuideDecoder
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Guarda todo en la memoria interna de la app:
 *
 * songs/<id>/song.json      metadatos, tomas y mezcla
 * songs/<id>/guide_src      archivo original de la guía
 * songs/<id>/guide.pcm      guía decodificada (PCM 16 bit estéreo, little endian)
 * songs/<id>/takes/<t>.mp4  video de la toma (sin audio)
 * songs/<id>/takes/<t>.pcm  voz de la toma (PCM 16 bit mono)
 */
class SongRepository(context: Context) {

    private val app = context.applicationContext
    private val root = File(app.filesDir, "songs").apply { mkdirs() }

    fun songDir(id: String) = File(root, id)
    fun guidePcm(song: Song) = File(songDir(song.id), "guide.pcm")
    fun takesDir(song: Song) = File(songDir(song.id), "takes").apply { mkdirs() }
    fun takeVideo(song: Song, takeId: String) = File(takesDir(song), "$takeId.mp4")
    fun takeVocal(song: Song, takeId: String) = File(takesDir(song), "$takeId.pcm")

    fun listSongs(): List<Song> =
        (root.listFiles() ?: emptyArray())
            .mapNotNull { dir -> runCatching { load(dir.name) }.getOrNull() }
            .sortedByDescending { it.createdAt }

    fun load(id: String): Song {
        val f = File(songDir(id), "song.json")
        return Song.fromJson(JSONObject(f.readText()))
    }

    @Synchronized
    fun save(song: Song) {
        val dir = songDir(song.id).apply { mkdirs() }
        val tmp = File(dir, "song.json.tmp")
        tmp.writeText(song.toJson().toString(2))
        val dst = File(dir, "song.json")
        if (!tmp.renameTo(dst)) {
            dst.writeText(tmp.readText()); tmp.delete()
        }
    }

    /** Copia la guía elegida y la decodifica. Bloqueante: llamar fuera del hilo principal. */
    fun createSong(name: String, guide: Uri, onProgress: (Float) -> Unit): Song {
        val id = UUID.randomUUID().toString()
        val dir = songDir(id).apply { mkdirs() }
        try {
            val src = File(dir, "guide_src")
            app.contentResolver.openInputStream(guide).use { input ->
                requireNotNull(input) { "No se pudo abrir el archivo" }
                src.outputStream().use { input.copyTo(it) }
            }
            val pcm = File(dir, "guide.pcm")
            val r = GuideDecoder.decode(src, pcm, onProgress)
            val song = Song(
                id = id,
                name = name,
                guideName = displayName(guide) ?: "guía",
                sampleRate = r.sampleRate,
                guideFrames = r.frames,
                createdAt = System.currentTimeMillis(),
            )
            save(song)
            return song
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e
        }
    }

    fun deleteSong(song: Song) {
        songDir(song.id).deleteRecursively()
    }

    fun newTakeId(): String = "t" + System.currentTimeMillis().toString(36) + UUID.randomUUID().toString().take(4)

    fun deleteTake(song: Song, take: Take) {
        song.takes.removeAll { it.id == take.id }
        song.mix.takeGain.remove(take.id)
        song.mix.takeMuted.remove(take.id)
        save(song)
        takeVideo(song, take.id).delete()
        takeVocal(song, take.id).delete()
    }

    /**
     * Agrega una toma nueva o, si [replaces] no es null, reemplaza esa toma conservando su número.
     */
    fun addTake(song: Song, take: Take, replaces: String?) {
        if (replaces != null) {
            val idx = song.takes.indexOfFirst { it.id == replaces }
            if (idx >= 0) {
                val old = song.takes[idx]
                take.number = old.number
                song.mix.takeGain[old.id]?.let { song.mix.takeGain[take.id] = it }
                if (song.mix.takeMuted.remove(old.id)) song.mix.takeMuted.add(take.id)
                song.mix.takeGain.remove(old.id)
                song.takes[idx] = take
                save(song)
                takeVideo(song, old.id).delete()
                takeVocal(song, old.id).delete()
                return
            }
        }
        song.takes.add(take)
        song.takes.sortBy { it.number }
        save(song)
    }

    private fun displayName(uri: Uri): String? = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()
}
