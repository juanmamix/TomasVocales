package com.juanmamix.tomasvocales.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID

/** Toma en curso: se escribe apenas arranca la grabación, para poder recuperarla si la app se cierra. */
@Serializable
data class PendingTake(val voiceId: String, val take: Take)

/** Lo que hay en la biblioteca: una canción legible o una carpeta dañada (nunca se oculta). */
sealed interface LibraryItem {
    val id: String
    data class Ok(val song: Song) : LibraryItem { override val id get() = song.id }
    data class Broken(override val id: String, val reason: String) : LibraryItem
}

/**
 * Única puerta a los datos (hay UNA instancia, en App). Archivos por canción:
 *
 *   songs/<id>/song.json, song.json.bak
 *   songs/<id>/<source.file>        PCM 16 bit LE de cada guía
 *   songs/<id>/takes/<take>.mp4     video sin audio
 *   songs/<id>/takes/<take>.pcm     voz mono 16 bit LE a song.sampleRate
 *   songs/<id>/takes/<take>.pending.json   mientras se graba
 *   songs/<id>/cache/               derivados regenerables (sintetizador, proxies, miniaturas)
 */
class SongRepository(filesDir: File) {

    private val root = File(filesDir, "songs").apply { mkdirs() }
    private val lock = Any()
    private val _items = MutableStateFlow<List<LibraryItem>>(emptyList())
    val items: StateFlow<List<LibraryItem>> = _items

    /** Lee todo del disco (bloqueante). Migra v1 y recupera tomas interrumpidas. */
    fun loadAll() = synchronized(lock) {
        _items.value = (root.listFiles() ?: emptyArray()).filter { it.isDirectory }.map { dir ->
            runCatching { LibraryItem.Ok(recoverPending(readSong(dir))) as LibraryItem }
                .getOrElse { LibraryItem.Broken(dir.name, it.message ?: it.toString()) }
        }.sortedByDescending { (it as? LibraryItem.Ok)?.song?.createdAt ?: Long.MAX_VALUE }
    }

    fun get(id: String): Song? = (_items.value.firstOrNull { it.id == id } as? LibraryItem.Ok)?.song
    fun flow(id: String): Flow<Song?> =
        _items.map { l -> (l.firstOrNull { it.id == id } as? LibraryItem.Ok)?.song }.distinctUntilChanged()

    fun create(song: Song): Song = synchronized(lock) {
        write(song)
        _items.value = listOf(LibraryItem.Ok(song)) + _items.value.filter { it.id != song.id }
        song
    }

    /** Cambio atómico: lee la versión vigente, la transforma, la persiste y la publica. */
    fun update(id: String, change: (Song) -> Song): Song = synchronized(lock) {
        val cur = get(id) ?: error("La canción ya no existe")
        val next = change(cur)
        if (next != cur) {
            write(next)
            _items.value = _items.value.map { if (it.id == id) LibraryItem.Ok(next) else it }
        }
        next
    }

    fun updateVoice(songId: String, voiceId: String, change: (Voice) -> Voice) =
        update(songId) { s -> s.copy(voices = s.voices.map { if (it.id == voiceId) change(it) else it }) }

    fun updateTake(songId: String, voiceId: String, takeId: String, change: (Take) -> Take) =
        updateVoice(songId, voiceId) { v -> v.copy(takes = v.takes.map { if (it.id == takeId) change(it) else it }) }

    fun deleteSong(id: String) = synchronized(lock) {
        dir(id).deleteRecursively()
        _items.value = _items.value.filter { it.id != id }
    }

    // ---- Tomas ----

    /** Suma una toma. Nunca reemplaza a otra; si es la primera de la voz queda como final. */
    fun addTake(songId: String, voiceId: String, take: Take): Take {
        var saved = take
        updateVoice(songId, voiceId) { v ->
            saved = take.copy(number = (v.takes.maxOfOrNull { it.number } ?: 0) + 1)
            v.copy(takes = v.takes.filter { it.id != take.id } + saved, finalTakeId = v.finalTake?.id ?: saved.id)
        }
        pendingFile(songId, take.id).delete()
        return saved
    }

    fun trashTake(songId: String, voiceId: String, takeId: String) = update(songId) { s ->
        s.copy(
            voices = s.voices.map { v ->
                if (v.id != voiceId) v
                else v.copy(
                    takes = v.takes.map { if (it.id == takeId) it.copy(deletedAt = System.currentTimeMillis()) else it },
                    finalTakeId = v.finalTakeId.takeIf { it != takeId },
                )
            },
            stash = s.stash.mapValues { (_, m) -> m.filterValues { it != takeId } },
        )
    }

    fun restoreTake(songId: String, voiceId: String, takeId: String) =
        updateTake(songId, voiceId, takeId) { it.copy(deletedAt = null) }

    /** Borra definitivamente lo que lleva más de [days] días en la papelera (0 = todo). */
    fun purgeTrash(days: Int = 30, now: Long = System.currentTimeMillis()) {
        val limit = now - days * 86_400_000L
        for (item in _items.value) {
            val s = (item as? LibraryItem.Ok)?.song ?: continue
            for (v in s.voices) {
                val gone = v.takes.filter { t -> t.deletedAt != null && t.deletedAt <= limit }
                if (gone.isEmpty()) continue
                updateVoice(s.id, v.id) { x -> x.copy(takes = x.takes.filter { t -> gone.none { it.id == t.id } }) }
                gone.forEach { deleteTakeFiles(s.id, it.id) }
            }
        }
    }

    fun deleteTakeFiles(songId: String, takeId: String) {
        takesDir(songId).listFiles()?.filter { it.name.startsWith("$takeId.") }?.forEach { it.delete() }
        cacheDir(songId).listFiles()?.filter { it.name.contains(takeId) }?.forEach { it.delete() }
    }

    // ---- Archivos ----

    fun dir(songId: String) = File(root, songId)
    fun file(songId: String, name: String) = File(dir(songId), name)
    fun takesDir(songId: String) = File(dir(songId), "takes").apply { mkdirs() }
    fun cacheDir(songId: String) = File(dir(songId), "cache").apply { mkdirs() }
    fun takeVideo(songId: String, takeId: String) = File(takesDir(songId), "$takeId.mp4")
    fun takeVocal(songId: String, takeId: String) = File(takesDir(songId), "$takeId.pcm")
    fun pendingFile(songId: String, takeId: String) = File(takesDir(songId), "$takeId.pending.json")

    fun writePending(songId: String, p: PendingTake) = pendingFile(songId, p.take.id).writeText(json.encodeToString(p))

    fun sizeBytes(songId: String): Long = dir(songId).walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    // ---- Persistencia ----

    private fun write(song: Song) {
        val d = dir(song.id).apply { mkdirs() }
        val f = File(d, "song.json")
        val tmp = File(d, "song.json.tmp")
        tmp.outputStream().use { it.write(json.encodeToString(song).toByteArray()); it.fd.sync() }
        if (f.exists()) f.copyTo(File(d, "song.json.bak"), overwrite = true)
        check(tmp.renameTo(f)) { "No se pudo guardar la canción" }
    }

    private fun readSong(d: File): Song {
        val main = runCatching { parse(d, File(d, "song.json").readText()) }
        return main.getOrElse { e ->
            val bak = File(d, "song.json.bak")
            if (bak.exists()) parse(d, bak.readText()) else throw e
        }
    }

    private fun parse(d: File, text: String): Song {
        val o = json.parseToJsonElement(text).jsonObject
        val version = o["version"]?.jsonPrimitive?.content?.toIntOrNull() ?: 1
        if (version >= 2) return json.decodeFromString(text)
        val migrated = migrateV1(o)
        File(d, "song.v1.json").writeText(text)
        write(migrated)
        return migrated
    }

    /** v1: una guía y tomas sueltas. Cada toma pasa a ser una voz con esa toma como final. */
    private fun migrateV1(o: JsonObject): Song {
        fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content
        val sr = o.s("sampleRate")?.toInt() ?: 48000
        val frames = o.s("guideFrames")?.toLong() ?: 0
        val voices = o["takes"]?.jsonArray.orEmpty().mapIndexed { i, e ->
            val t = e.jsonObject
            val id = t.s("id")!!
            Voice(
                id = "v$i", name = "Voz ${t.s("number") ?: (i + 1)}", initial = "${i + 1}", colorIndex = i % 10,
                takes = listOf(
                    Take(
                        id = id, number = 1, createdAt = t.s("createdAt")?.toLong() ?: 0,
                        audioStartFrame = t.s("audioStartFrame")?.toLong() ?: 0,
                        videoStartMs = t.s("videoStartMs")?.toDouble() ?: 0.0,
                        latencyMs = t.s("latencyMs")?.toDouble() ?: 0.0,
                        nudgeMs = t.s("nudgeMs")?.toDouble() ?: 0.0,
                        vocalFrames = t.s("vocalFrames")?.toLong() ?: 0,
                    )
                ),
                finalTakeId = id,
            )
        }
        return Song(
            id = o.s("id")!!, title = o.s("name") ?: "Canción", sampleRate = sr, lengthFrames = frames,
            createdAt = o.s("createdAt")?.toLong() ?: 0,
            sources = listOf(AudioSource("guia", o.s("guideName") ?: "Guía", "guide.pcm", 2, frames)),
            voices = voices, mix = MixSettings(guideGain = 0.7f, reverb = 0f),
        )
    }

    /** Si la app murió grabando, la voz (PCM crudo) sigue en disco: se convierte en una toma normal. */
    private fun recoverPending(song: Song): Song {
        var s = song
        takesDir(song.id).listFiles { f -> f.name.endsWith(".pending.json") }?.forEach { f ->
            val p = runCatching { json.decodeFromString<PendingTake>(f.readText()) }.getOrNull()
            val vocal = p?.let { takeVocal(song.id, it.take.id) }
            val voice = p?.let { s.voice(it.voiceId) }
            if (p != null && voice != null && voice.take(p.take.id) == null && vocal!!.length() > song.sampleRate * 2L) {
                val t = p.take.copy(
                    number = (voice.takes.maxOfOrNull { it.number } ?: 0) + 1,
                    vocalFrames = vocal.length() / 2,
                    warnings = p.take.warnings + "recuperada",
                )
                s = s.copy(voices = s.voices.map { if (it.id == voice.id) it.copy(takes = it.takes + t) else it })
            } else if (p != null && voice?.take(p.take.id) == null) {
                deleteTakeFiles(song.id, p.take.id)
            }
            f.delete()
        }
        if (s != song) write(s)
        return s
    }

    companion object {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        fun newId(prefix: String = "") = prefix + UUID.randomUUID().toString().replace("-", "").take(12)
    }
}
