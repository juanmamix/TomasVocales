package com.juanmamix.tomasvocales.ui

import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.audio.AudioImport
import com.juanmamix.tomasvocales.audio.Bus
import com.juanmamix.tomasvocales.audio.MixTrack
import com.juanmamix.tomasvocales.audio.Synth
import com.juanmamix.tomasvocales.audio.Timbre
import com.juanmamix.tomasvocales.audio.Transport
import com.juanmamix.tomasvocales.audio.Transports
import com.juanmamix.tomasvocales.data.AudioSource
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Songs
import com.juanmamix.tomasvocales.data.SourceRole
import com.juanmamix.tomasvocales.data.Voice
import com.juanmamix.tomasvocales.music.Catalog
import com.juanmamix.tomasvocales.music.ImportedTrack
import com.juanmamix.tomasvocales.music.RangeFit
import com.juanmamix.tomasvocales.music.ScoreImport
import com.juanmamix.tomasvocales.music.VoiceSplit
import com.juanmamix.tomasvocales.net.Descarga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Todo lo que entra: partituras, audio y repertorio. Vive con la actividad: se comparte entre pantallas. */
class ImportViewModel : ViewModel() {
    private val repo = App.repo
    private val ctx = App.context
    private val tmp = File(ctx.cacheDir, "importar").apply { mkdirs() }

    val busy = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)
    val title = MutableStateFlow("")
    val tracks = MutableStateFlow<List<TrackChoice>>(emptyList())
    val listening = MutableStateFlow<String?>(null)
    /** Canción a la que se suman las pistas, o null si se crea una. */
    var target: String? = null; private set
    private var score: Score? = null
    private var parts = emptyMap<String, Part>()
    private var uris = emptyMap<String, Uri>()
    /** Canción recién creada con un audio entero: falta decidir si se separa. */
    val whole = MutableStateFlow<Song?>(null)
    private var work: Job? = null

    /** Nombre elegido antes de traer el archivo (de la lista de famosas). */
    private var wanted: Famous? = null
    fun want(f: Famous) { reset(null); wanted = f }

    fun reset(songId: String?) { wanted = null; target = songId; error.value = null; busy.value = null; tracks.value = emptyList(); score = null; whole.value = null; title.value = songId?.let { repo.get(it)?.title } ?: "" }

    private fun run(label: String, block: suspend () -> Unit) {
        if (work?.isActive == true) return
        error.value = null; busy.value = label
        work = viewModelScope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                android.util.Log.e("Importar", "Falló", e); error.value = (e as? OutOfMemoryError)?.let { "Ese archivo es demasiado grande" } ?: e.message ?: "No pude abrir ese archivo"
            } finally { busy.value = null }
        }
    }

    private fun nameOf(u: Uri): String = runCatching { ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: u.lastPathSegment?.substringAfterLast('/') ?: "archivo"
    private fun clean(n: String) = n.substringBeforeLast('.').replace('_', ' ').trim().ifBlank { "Canción" }
    private fun copy(u: Uri, max: Long = Long.MAX_VALUE): File {
        val f = File.createTempFile("entrada", null, tmp.apply { mkdirs() })
        try {
            (ctx.contentResolver.openInputStream(u) ?: error("No pude abrir el archivo")).use { i -> f.outputStream().use { o ->
                val b = ByteArray(1 shl 16); var n = 0L
                while (true) { val k = i.read(b); if (k < 0) break; n += k; check(n <= max) { "Ese archivo es demasiado grande" }; o.write(b, 0, k) }
            } }
            return f
        } catch (e: Throwable) { f.delete(); throw e }
    }

    fun looksLikeScore(u: Uri): Boolean = nameOf(u).substringAfterLast('.', "").lowercase() in setOf("mid", "midi", "kar", "xml", "musicxml", "mxl") || ctx.contentResolver.getType(u)?.contains("mid") == true

    /** Lo que la persona eligió bajar en el navegador interno. Una partitura va a elegir voces; un audio, a decidir qué es. */
    fun fromWeb(url: String, agent: String?, cookie: String?, referer: String?, disposition: String?, score: () -> Unit, audio: () -> Unit) = run("Bajando el archivo…") {
        val f = withContext(Dispatchers.IO) { Descarga.traer(url, File(tmp, "web").apply { mkdirs() }, agent, cookie, referer, disposition) }
        val u = Uri.fromFile(f)
        if (f.extension in Descarga.PARTITURAS) readScore(u, score) else openStems(listOf(u), audio)
    }

    // ---- MIDI y MusicXML ----

    fun openScore(u: Uri, ready: () -> Unit) = run("Leyendo la partitura…") { readScore(u, ready) }

    private suspend fun readScore(u: Uri, ready: () -> Unit) {
        val (name, imp) = withContext(Dispatchers.IO) {
            val f = copy(u, 40_000_000); try { nameOf(u).let { it to ScoreImport.parse(f.readBytes(), it) } } finally { f.delete() }
        }
        check(imp.tracks.isNotEmpty()) { "Ese archivo no tiene notas" }
        // Los id de las partes tienen que ser únicos dentro de la canción a la que se suman.
        val pre = if (target != null) SongRepository.newId("i") else ""
        val list = imp.tracks.map { it.copy(part = it.part.copy(id = pre + it.part.id)) }
        score = imp.score.copy(parts = list.map { it.part }); parts = list.associate { it.part.id to it.part }
        if (target == null) title.value = wanted?.title ?: imp.title?.ifBlank { null } ?: clean(name)
        val any = list.any { it.likelyVocal }
        val taken = target?.let { repo.get(it)?.voices?.map { v -> v.initial } }.orEmpty().toMutableSet()
        var c = target?.let { repo.get(it)?.voices?.size } ?: 0
        tracks.value = list.map { t -> choice(t, if (any) t.likelyVocal else true, imp.score.endMs.toLong(), taken, c++) }
        ready()
    }

    private fun choice(t: ImportedTrack, on: Boolean, len: Long, taken: MutableSet<String>, color: Int): TrackChoice {
        val ini = if (t.suggestedInitial.isNotBlank() && t.suggestedInitial !in taken) t.suggestedInitial else Songs.initial(t.suggestedName, taken)
        taken += ini
        return TrackChoice(t.part.id, t.suggestedName, ini, color % 10, on, t.part.notes, len, "${nota(t.low)} a ${nota(t.high)}" + if (t.hasLyrics) " · con letra" else "", t.polyphony)
    }

    fun change(t: TrackChoice) = tracks.update { l -> l.map { if (it.key == t.key) t else it } }

    fun split(key: String, n: Int) {
        val p = parts[key] ?: return; val old = tracks.value.first { it.key == key }
        stopListening()
        val out = VoiceSplit.split(p, n.coerceAtMost(6))
        parts = parts - key + out.associateBy { it.id }
        score = score?.let { s -> s.copy(parts = s.parts.flatMap { if (it.id == key) out else listOf(it) }) }
        tracks.update { l ->
            val taken = l.filter { it.key != key }.map { it.initial }.toMutableSet()
            var color = l.size
            l.flatMap { t -> if (t.key != key) listOf(t) else out.mapIndexed { i, q ->
                val ini = Songs.initial("${old.name} ${i + 1}", taken); taken += ini
                TrackChoice(q.id, "${old.name} ${i + 1}", ini, if (i == 0) old.colorIndex else color++ % 10, true, q.notes, old.lengthMs, if (q.notes.isEmpty()) "" else "${nota(q.notes.minOf { it.pitch })} a ${nota(q.notes.maxOf { it.pitch })}")
            } }
        }
    }

    // ---- Audio ----

    fun openStems(list: List<Uri>, ready: () -> Unit) {
        if (list.isEmpty()) return
        error.value = null
        uris = list.associateBy { SongRepository.newId("a") }
        val taken = target?.let { repo.get(it)?.voices?.map { v -> v.initial } }.orEmpty().toMutableSet()
        var c = target?.let { repo.get(it)?.voices?.size } ?: 0
        tracks.value = uris.map { (k, u) ->
            val n = clean(nameOf(u)); val base = Regex("inst|base|karaoke|backing|banda|bater|drum|bass|piano|guit|band|minus", RegexOption.IGNORE_CASE).containsMatchIn(n)
            val ini = Songs.initial(n, taken); taken += ini
            TrackChoice(k, n, ini, c++ % 10, true, detail = "Audio", base = base, isAudio = true)
        }
        ready()
    }

    /** Un audio entero: queda como base y después se elige si se separa. */
    fun openWhole(u: Uri, name: String? = null, opened: () -> Unit = {}) = run("Leyendo el audio…") {
        opened()
        val n = name ?: wanted?.title ?: clean(nameOf(u))
        val id = target ?: SongRepository.newId()
        val s = withContext(Dispatchers.IO) {
            val f = copy(u)
            try {
                val rate = repo.get(id)?.sampleRate ?: AudioImport.nativeRate(f)
                repo.dir(id).mkdirs()
                val src = decode(f, id, n, rate) { busy.value = "Leyendo el audio… ${(it * 100).toInt()} %" }
                if (target != null) repo.update(id) { Songs.extend(it, it.sources + src) }
                else repo.create(Song(id, title = n, sampleRate = rate, lengthFrames = src.frames, createdAt = System.currentTimeMillis(), sources = listOf(src)))
            } catch (e: Throwable) { if (target == null) repo.dir(id).deleteRecursively(); throw e } finally { f.delete() }
        }
        whole.value = s
    }

    private fun decode(f: File, id: String, name: String, rate: Int, progress: (Float) -> Unit): AudioSource {
        val k = SongRepository.newId("s")
        val frames = AudioImport.toPcm(f, repo.file(id, "$k.pcm"), rate, progress)
        check(frames > rate / 2) { "«$name» no tiene sonido, o el formato no se puede leer" }
        return AudioSource(k, name, "$k.pcm", 2, frames)
    }

    // ---- Crear o sumar ----

    fun done(ready: (String) -> Unit) {
        stopListening()
        val chosen = tracks.value.filter { it.on }
        val range = App.prefs.value.range
        run("Preparando las voces…") {
            val id = target ?: SongRepository.newId()
            val fresh = target == null
            val s = withContext(Dispatchers.IO) {
                try {
                    if (chosen.any { it.isAudio }) {
                        repo.dir(id).mkdirs()
                        var rate = repo.get(id)?.sampleRate
                        val src = ArrayList<AudioSource>(); val voices = ArrayList<Voice>()
                        chosen.forEachIndexed { i, t ->
                            val f = copy(uris.getValue(t.key))
                            try {
                                val r = rate ?: AudioImport.nativeRate(f).also { rate = it }
                                val a = decode(f, id, t.name, r) { p -> busy.value = "Leyendo ${t.name}… ${(p * 100).toInt()} % (${i + 1} de ${chosen.size})" }
                                if (t.base) src += a
                                else { val v = Voice(SongRepository.newId("v"), t.name, t.initial, t.colorIndex); voices += v; src += a.copy(role = SourceRole.VOICE, voiceId = v.id) }
                            } finally { f.delete() }
                        }
                        if (fresh) repo.create(Songs.extend(Song(id, title = title.value.trim(), sampleRate = rate!!, lengthFrames = 0, createdAt = System.currentTimeMillis(), voices = Songs.spread(voices)), src))
                        else repo.update(id) { Songs.extend(it.copy(voices = it.voices + voices), it.sources + src) }
                    } else {
                        val sc = score!!
                        // Las partes sin elegir se quedan afuera: no suenan ni se ven.
                        val keep = Score(sc.parts.filter { p -> chosen.any { it.key == p.id } }, sc.beats, sc.endMs)
                        val voices = chosen.map { Voice(SongRepository.newId("v"), it.name.trim().ifBlank { "Voz" }, it.initial, it.colorIndex, it.key) }
                        if (fresh) repo.create(fit(build(id, title.value.trim(), keep, voices), range))
                        else repo.update(id) { Songs.extend(it.copy(voices = it.voices + voices), score = Songs.merge(it.score, keep)) }
                    }
                } catch (e: Throwable) { if (fresh) repo.deleteSong(id); throw e }
            }
            ready(s.id)
        }
    }

    private fun build(id: String, title: String, sc: Score, voices: List<Voice>) =
        Songs.extend(Song(id, title = title, subtitle = wanted?.artist.orEmpty(), lengthFrames = 0, createdAt = System.currentTimeMillis(), voices = Songs.spread(voices)), emptyList(), sc)

    /** Si ya mediste tu rango, la canción nace en tu tono. Se ve arriba («Tono +2») y se cambia ahí. */
    private fun fit(s: Song, r: com.juanmamix.tomasvocales.data.VocalRange?): Song {
        val p = s.score?.parts?.filter { it.notes.isNotEmpty() }.orEmpty()
        return if (r == null || p.isEmpty() || s.sources.isNotEmpty()) s else Songs.applyFit(s, RangeFit.suggest(p, r))
    }

    fun useCatalog(id: String, ready: (String) -> Unit) {
        stopListening()
        run("Abriendo…") {
            val s = withContext(Dispatchers.Default) {
                val e = Catalog.entries().first { it.id == id }; val sc = Catalog.score(id)
                val taken = mutableSetOf<String>()
                val voices = sc.parts.mapIndexed { i, p ->
                    val n = e.voices.getOrNull(i) ?: p.name; val ini = Songs.initial(n, taken).also { taken += it }
                    Voice(SongRepository.newId("v"), n, ini, i % 10, p.id)
                }
                repo.create(fit(build(SongRepository.newId(), e.title, sc, voices).copy(subtitle = e.composer, catalogId = id), App.prefs.value.range))
            }
            ready(s.id)
        }
    }

    fun blank(): String = repo.create(Songs.extend(Song(SongRepository.newId(), title = "Canción nueva", lengthFrames = 0, createdAt = System.currentTimeMillis()))).id

    // ---- Escuchar antes de elegir ----

    private var transport: Transport? = null
    private var player: MediaPlayer? = null
    private var listen: Job? = null

    fun listen(key: String) {
        val was = listening.value; stopListening()
        if (was == key) return
        listening.value = key
        val uri = uris[key]
        if (uri != null && tracks.value.any { it.key == key && it.isAudio }) {
            runCatching { player = MediaPlayer().apply { setDataSource(ctx, uri); setOnPreparedListener { it.start() }; setOnCompletionListener { stopListening() }; prepareAsync() } }.onFailure { stopListening() }
            return
        }
        val p = parts[key] ?: return
        synth(listOf(p), p.notes.firstOrNull()?.startMs ?: 0)
    }

    fun listenCatalog(id: String) {
        val was = listening.value; stopListening()
        if (was == id) return
        listening.value = id
        synth(null, 0) { Catalog.score(id).parts }
    }

    private fun synth(ps: List<Part>?, fromMs: Int, load: () -> List<Part> = { ps!! }) {
        listen = viewModelScope.launch {
            try {
                val rate = 48000; var len = 0L
                val list = withContext(Dispatchers.Default) {
                    val l = load(); len = ((l.maxOf { p -> p.notes.maxOfOrNull { it.endMs } ?: 0 }) + 1200L) * rate / 1000
                    val pan = if (l.size > 1) Songs.spread(l.map { Voice(it.id, "", "", 0) }) else null
                    l.mapIndexed { i, p -> val f = File(tmp, "oir-$i.pcm"); Synth.renderPart(p, 0, rate, len, Timbre.CHOIR, f); MixTrack("oir:$i", f, 1, 0, Bus.GUIDE, if (l.size > 1) .6f else .9f, pan?.get(i)?.pan ?: 0f) }
                }
                val t = Transports.create(ctx, rate, len, list, .25f, .6f); transport = t
                t.seek(fromMs * rate / 1000L); t.play()
                var started = false
                t.state.collect { if (it.playing) started = true else if (started) stopListening() }
            } catch (e: CancellationException) { throw e } catch (e: Throwable) { android.util.Log.e("Importar", "No suena", e); error.value = "No pude reproducirla"; stopListening() }
        }
    }

    fun stopListening() {
        transport?.release(); transport = null
        runCatching { player?.release() }; player = null
        listening.value = null
        listen?.cancel(); listen = null
    }

    override fun onCleared() { stopListening(); tmp.deleteRecursively() }
}
