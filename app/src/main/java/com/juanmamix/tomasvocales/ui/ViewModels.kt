package com.juanmamix.tomasvocales.ui

import androidx.lifecycle.viewModelScope
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.ai.AiModel
import com.juanmamix.tomasvocales.ai.AudioToMidi
import com.juanmamix.tomasvocales.ai.ModelStore
import com.juanmamix.tomasvocales.ai.StemSeparator
import com.juanmamix.tomasvocales.audio.MixTrack
import com.juanmamix.tomasvocales.audio.SongTracks
import com.juanmamix.tomasvocales.audio.Transport
import com.juanmamix.tomasvocales.audio.Waveform
import com.juanmamix.tomasvocales.data.AudioSource
import com.juanmamix.tomasvocales.data.Framing
import com.juanmamix.tomasvocales.data.GuidePreset
import com.juanmamix.tomasvocales.data.LyricLine
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Songs
import com.juanmamix.tomasvocales.data.SourceRole
import com.juanmamix.tomasvocales.data.Take
import com.juanmamix.tomasvocales.data.VideoLayout
import com.juanmamix.tomasvocales.data.Voice
import com.juanmamix.tomasvocales.jobs.JobHandle
import com.juanmamix.tomasvocales.jobs.JobKind
import com.juanmamix.tomasvocales.music.Lyrics
import com.juanmamix.tomasvocales.music.RangeFit
import com.juanmamix.tomasvocales.music.TimedLine
import com.juanmamix.tomasvocales.music.TimedSyllable
import com.juanmamix.tomasvocales.record.RecPhase
import com.juanmamix.tomasvocales.record.RecordingController
import com.juanmamix.tomasvocales.video.Exporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lo que cambia el sonido de una voz, sin volumen ni paneo. */
private fun voiceKey(v: Voice) = listOf(v.id, v.partId, v.octaveShift, v.finalTake?.let { takeKey(it) })
private fun takeKey(t: Take) = listOf(t.id, t.nudgeMs, t.inFrame, t.outFrame, t.latencyMs)
private fun soundKey(s: Song) = listOf(s.sources, s.score, s.transpose, s.voices.map(::voiceKey), s.mix.autoLevel, s.bpm)

/** Renglones de letra para una voz (o para la canción): de las notas, o del LRC si no hay sílabas. */
fun linesFor(s: Song, v: Voice?): List<TimedLine> {
    val score = s.score
    val fromNotes = if (score != null) Lyrics.lines(score, v?.let { s.partOf(it) } ?: score.parts.firstOrNull { p -> p.notes.any { it.lyric != null } }) else emptyList()
    if (fromNotes.isNotEmpty()) return fromNotes
    val timed = s.lyrics.filter { it.startMs != null && it.text.isNotBlank() }
    return timed.mapIndexed { i, l ->
        val a = l.startMs!!; val b = (timed.getOrNull(i + 1)?.startMs ?: (a + 5000)).coerceAtMost(a + 12_000)
        TimedLine(a, b, listOf(TimedSyllable(l.text, a, b)))
    }
}

/** Pone una letra: con tiempos (LRC) queda por renglón; sin tiempos se reparte en sílabas sobre las notas. */
fun withLyrics(s: Song, text: String): Song {
    val score = s.score; val used = s.voices.mapNotNull { it.partId }.toSet()
    return when {
        // Las sílabas de las notas tienen prioridad al mostrar: si se eligió la letra con tiempos, se sacan.
        Regex("\\[\\d+:\\d+").containsMatchIn(text) -> s.copy(lyrics = Lyrics.parseLrc(text), score = score?.copy(parts = score.parts.map { p -> if (p.id in used) p.copy(notes = p.notes.map { it.copy(lyric = null) }) else p }))
        score == null || s.voices.none { s.partOf(it) != null } -> s.copy(lyrics = text.lines().filter { it.isNotBlank() }.map { LyricLine(it.trim()) })
        else -> s.copy(score = score.copy(parts = score.parts.map { if (it.id in used) Lyrics.attach(it, text) else it }))
    }
}

class SongVM(id: String) : PlayerViewModel(id) {
    val muted = MutableStateFlow(emptySet<String>())
    private data class Extra(val fit: com.juanmamix.tomasvocales.music.FitSuggestion?, val inRange: Map<String, Float>, val lines: List<TimedLine>)
    private val extra: StateFlow<Extra> = combine(song.filterNotNull(), App.prefs.settings.map { it.range }) { s, r ->
        val parts = s.voices.mapNotNull { s.partOf(it) }.distinctBy { it.id }
        Extra(
            if (r != null && parts.isNotEmpty()) RangeFit.suggest(parts, r) else null,
            if (r != null) s.voices.mapNotNull { v -> s.partOf(v)?.let { v.id to RangeFit.inRange(it, s.transposeOf(v), r) } }.toMap() else emptyMap(),
            linesFor(s, null),
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, Extra(null, emptyMap(), emptyList()))

    private val job = App.jobs.jobs.map { l -> l.lastOrNull { it.songId == id && it.kind != JobKind.EXPORT && it.status !is com.juanmamix.tomasvocales.jobs.JobStatus.Done } }
    val ui: StateFlow<SongUi?> = combine(combine(song, playing, preparing, ::Triple), extra, muted, job, App.prefs.settings) { (s, p, w), e, m, j, st ->
        s?.let { SongUi(it, p, w, st.range, e.fit, e.inRange, e.lines, j, m) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init { begin(); viewModelScope.launch { muted.collectLatest { val t = transport.value; val s = song.value; if (t != null && s != null) live(t, s) } } }

    override fun key(s: Song) = soundKey(s)
    override fun tracks(s: Song): List<MixTrack> = SongTracks.full(repo, s)
    override fun live(t: Transport, s: Song) {
        SongTracks.sync(t.tracks, s, asExport = false)
        for (tr in t.tracks) if (voiceOf(tr, s)?.id in muted.value) tr.muted = true
    }

    fun toggle(v: String) = muted.update { if (v in it) it - v else it + v }
    fun applyFit() { extra.value.fit?.let { f -> update { Songs.applyFit(it, f) } } }
    fun addVoice(name: String, initial: String) = update { s ->
        val ini = if (s.voices.none { it.initial == initial }) initial else Songs.initial(name, s.voices.map { it.initial }.toSet())
        s.copy(voices = s.voices + Voice(SongRepository.newId("v"), name, ini, Songs.freeColor(s)))
    }
    fun duplicateVoice(id: String) = update { s ->
        val v = s.voice(id) ?: return@update s
        val n = v.copy(id = SongRepository.newId("v"), name = "${v.name} 2", initial = Songs.initial("${v.name} 2", s.voices.map { it.initial }.toSet()), colorIndex = Songs.freeColor(s), takes = emptyList(), finalTakeId = null, pan = -v.pan)
        s.copy(voices = s.voices.flatMap { if (it.id == id) listOf(it, n) else listOf(it) })
    }
    fun removeVoice(id: String) {
        val takes = song.value?.voice(id)?.takes.orEmpty()
        update { s -> s.copy(voices = s.voices.filter { it.id != id }, sources = s.sources.map { if (it.voiceId == id) it.copy(role = SourceRole.BASE, voiceId = null) else it }) }
        viewModelScope.launch(Dispatchers.IO) { takes.forEach { repo.deleteTakeFiles(songId, it.id) } }
    }
    fun move(id: String, by: Int) = update { s ->
        val i = s.voices.indexOfFirst { it.id == id }; val j = i + by
        if (i < 0 || j !in s.voices.indices) s else s.copy(voices = s.voices.toMutableList().apply { add(j, removeAt(i)) })
    }
    fun pasteLyrics(text: String) = viewModelScope.launch(Dispatchers.Default) { update { withLyrics(it, text) } }

    fun separate() = Work.separate(songId)
    fun transcribe(voiceId: String) = Work.transcribe(songId, voiceId)
}

fun voiceOf(t: MixTrack, s: Song): Voice? = when (t.id.substringBefore(':')) {
    "voice", "part" -> s.voice(t.id.substringAfter(':'))
    "src" -> s.sources.firstOrNull { it.id == t.id.substringAfter(':') }?.voiceId?.let { s.voice(it) }
    else -> null
}

/** Trabajos largos con modelos: sobreviven a la pantalla. */
object Work {
    private val repo get() = App.repo

    private fun part(h: JobHandle, a: Float, b: Float) = JobHandle({ f, l -> h.progress(a + (b - a) * f, l) }, { runCatching { h.checkActive() }.isSuccess })

    fun separate(songId: String) = App.jobs.launch("sep:$songId", JobKind.SEPARATE, songId, "Separando la voz") { h ->
        val s = repo.get(songId) ?: error("La canción ya no existe")
        val src = s.sources.firstOrNull { it.role == SourceRole.BASE && it.channels == 2 } ?: error("No hay un audio para separar")
        val free = App.context.filesDir.usableSpace
        val need = src.frames * 4 * 2 + 100_000_000
        check(free > need) { "Falta espacio: necesito ${peso(need)} libres" }
        val first = !ModelStore.isReady(App.context, AiModel.SEPARATION)
        if (first) ModelStore.ensure(App.context, AiModel.SEPARATION, part(h, 0f, .1f))
        val tmp = java.io.File(repo.cacheDir(songId), "sep").apply { deleteRecursively(); mkdirs() }
        try {
            val r = StemSeparator.separate(App.context, repo.file(songId, src.file), s.sampleRate, tmp, part(h, if (first) .1f else 0f, .85f))
            h.progress(.86f, "Escribiendo la melodía")
            val notes = runCatching { AudioToMidi.transcribe(App.context, r.vocals, 2, s.sampleRate, true, part(h, .86f, .98f)) }
                .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; android.util.Log.w("Work", "Sin melodía", it); emptyList() }
            val k = SongRepository.newId()
            val vf = "voz-$k.pcm"; val bf = "base-$k.pcm"
            check(r.vocals.renameTo(repo.file(songId, vf)) && r.instrumental.renameTo(repo.file(songId, bf))) { "No pude guardar las pistas separadas" }
            val voiceId = SongRepository.newId("v"); val partId = SongRepository.newId("p")
            repo.update(songId) { c ->
                val offset = src.offsetFrames
                val shift = (offset * 1000 / c.sampleRate).toInt()
                val melody = notes.map { it.copy(startMs = it.startMs + shift, endMs = it.endMs + shift) }
                val score = if (melody.isEmpty()) c.score else Songs.merge(c.score, Score(listOf(Part(partId, "Melodía", melody)), emptyList(), melody.last().endMs))
                val v = Voice(voiceId, "Melodía", Songs.initial("Melodía", c.voices.map { it.initial }.toSet()), Songs.freeColor(c), partId.takeIf { melody.isNotEmpty() })
                val sources = c.sources.filter { it.id != src.id } +
                    AudioSource(SongRepository.newId("s"), "Base · ${src.name}", bf, 2, r.frames, SourceRole.BASE, null, offset, src.gain) +
                    AudioSource(SongRepository.newId("s"), "Voz · ${src.name}", vf, 2, r.frames, SourceRole.VOICE, voiceId, offset, src.gain)
                Songs.extend(c.copy(voices = c.voices + v), sources, score)
            }
            // La mezcla original se reconstruye sumando las dos pistas: no hace falta guardarla.
            repo.file(songId, src.file).delete()
        } finally { tmp.deleteRecursively() }
        null
    }

    fun transcribe(songId: String, voiceId: String) = App.jobs.launch("mel:$voiceId", JobKind.TRANSCRIBE, songId, "Escribiendo la melodía") { h ->
        val s = repo.get(songId) ?: error("La canción ya no existe")
        val src = s.sources.firstOrNull { it.voiceId == voiceId } ?: error("Esa voz no tiene audio")
        val notes = AudioToMidi.transcribe(App.context, repo.file(songId, src.file), src.channels, s.sampleRate, true, h)
        check(notes.isNotEmpty()) { "No encontré una melodía clara en ese audio" }
        val shift = (src.offsetFrames * 1000 / s.sampleRate).toInt(); val partId = SongRepository.newId("p")
        repo.update(songId) { c ->
            val p = Part(partId, c.voice(voiceId)?.name ?: "Melodía", notes.map { it.copy(startMs = it.startMs + shift, endMs = it.endMs + shift) })
            Songs.extend(c.copy(voices = c.voices.map { if (it.id == voiceId) it.copy(partId = partId) else it }), score = Songs.merge(c.score, Score(listOf(p), emptyList(), p.notes.last().endMs)))
        }
        null
    }
}

class RecordVM(id: String, val voiceId: String, val fromMs: Long) : SongViewModel(id) {
    val ctl = RecordingController(App.context, repo, id, voiceId)
    val start = MutableStateFlow(if (fromMs > 0) fromMs else song.value?.focus?.inMs ?: 0)
    val lines = MutableStateFlow(emptyList<TimedLine>())
    /** La estela de la voz. La escribe el hilo principal y la lee el dibujo. */
    val trail = ArrayList<PitchPoint>(4096)
    /** Ensayando: las vueltas se repiten hasta que la persona corta o se pone a grabar. */
    val rehearsing = MutableStateFlow(false)
    /** En el ensayo se arranca oyendo la propia línea, sola; con [backing] se suma el resto. */
    val backing = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            ctl.state.map { it.phase to it.lap }.distinctUntilChanged().collectLatest { (p, _) ->
                if (!rehearsing.value) return@collectLatest
                if (p == RecPhase.ERROR) rehearsing.value = false
                // Un respiro entre vueltas, para llegar a leer cómo salió.
                if (p == RecPhase.IDLE) { delay(900); lap(start.value) }
            }
        }
        viewModelScope.launch { val s = song.value; if (s != null) lines.value = withContext(Dispatchers.Default) { linesFor(s, s.voice(voiceId)) } }
        viewModelScope.launch {
            ctl.state.collect { r ->
                val s = song.value ?: return@collect
                val p = r.pitch
                // La lectura describe la ventana que acaba de pasar, no este instante.
                if ((r.phase == RecPhase.RECORDING || r.phase == RecPhase.REHEARSING) && p != null) { val ms = (ctl.positionFrames() * 1000 / s.sampleRate - 40).toInt(); if (trail.isEmpty() || ms > trail.last().ms) trail += PitchPoint(ms, p.midi) }
            }
        }
    }

    fun ms(): Long {
        val s = song.value ?: return 0
        val live = ctl.state.value.phase.let { it == RecPhase.RECORDING || it == RecPhase.COUNT_IN || it == RecPhase.SAVING || it == RecPhase.SAVED || it == RecPhase.REHEARSING }
        return if (live) ctl.positionFrames() * 1000 / s.sampleRate else start.value
    }

    fun record() {
        val s = song.value ?: return; val v = s.voice(voiceId) ?: return; val st = App.prefs.value
        if (rehearsing.value || ctl.state.value.phase == RecPhase.REHEARSING) { rehearsing.value = false; ctl.discard() }
        trail.clear()
        ctl.start(start.value * s.sampleRate / 1000, v.guidePreset, st.countInBeats, st.metronome, s.focus?.outMs?.takeIf { it > start.value }?.let(s::msToFrame))
    }
    fun rehearse(on: Boolean) {
        if (on == rehearsing.value) return
        rehearsing.value = on
        if (on) lap(start.value) else ctl.stop()
    }
    fun backing(on: Boolean) { backing.value = on; if (rehearsing.value) jump(ms()) }
    /** Seguir ensayando desde otro lado. La vuelta siguiente vuelve al principio del tramo. */
    fun jump(ms: Long) { if (!rehearsing.value) return; rehearsing.value = false; ctl.discard(); rehearsing.value = true; lap(ms) }
    private fun lap(fromMs: Long) {
        val s = song.value ?: return; val st = App.prefs.value
        trail.clear()
        val end = s.focus?.outMs?.takeIf { it > start.value }
        val from = if (fromMs > (end ?: s.durationMs) - 1500) start.value else fromMs
        ctl.rehearse(from * s.sampleRate / 1000, if (backing.value) GuidePreset.MY_LINE_AND_BASE else GuidePreset.MY_LINE, if (from == start.value) 2 else 0, st.metronome, end?.let(s::msToFrame))
    }
    fun preset(p: GuidePreset) { repo.updateVoice(songId, voiceId) { it.copy(guidePreset = p) } }
    fun makeFinal() { ctl.state.value.saved?.let { t -> repo.updateVoice(songId, voiceId) { it.copy(finalTakeId = t.id) } } }
    override fun onCleared() = ctl.release()
}

class TakesVM(id: String, val voiceId: String) : PlayerViewModel(id) {
    data class Local(val a: String? = null, val b: String? = null, val side: Int = 0, val guide: Boolean = true, val loop: Boolean = false, val dragIn: Long? = null, val dragOut: Long? = null)
    val local = MutableStateFlow(Local())
    private val peaks = MutableStateFlow<Pair<String?, FloatArray>>(null to FloatArray(0))

    val ui: StateFlow<TakesUi?> = combine(song, local, playing, peaks) { s, l, p, w ->
        val v = s?.voice(voiceId) ?: return@combine null
        val a = v.activeTakes.firstOrNull { it.id == l.a }; val b = v.activeTakes.firstOrNull { it.id == l.b }
        val t = if (l.side == 0) a else b ?: a
        val i = t?.effectiveIn(s.sampleRate) ?: 0; val o = t?.effectiveOut(s.sampleRate, s.lengthFrames) ?: 0
        TakesUi(s, v, a, b, l.side, p, l.guide, l.loop, if (w.first == t?.id) w.second else FloatArray(0), l.dragIn ?: s.frameToMs(i), l.dragOut ?: s.frameToMs(o), Songs.takesInFocus(s, v))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        song.value?.voice(voiceId)?.let { v ->
            // La final en A; en B, la última grabada que no sea esa.
            val l = Songs.takesInFocus(song.value!!, v); val a = v.finalTake ?: l.lastOrNull(); local.value = Local(a?.id, l.lastOrNull { it.id != a?.id }?.id)
        }
        begin()
        viewModelScope.launch { local.collectLatest { refresh() } }
        viewModelScope.launch {
            combine(song.filterNotNull(), local) { s, l -> Triple(s, l, active(s, l)) }.collectLatest { (s, _, t) ->
                val k = t ?: return@collectLatest
                if (peaks.value.first == k.id && k.nudgeMs == lastNudge) return@collectLatest
                lastNudge = k.nudgeMs
                val off = k.audioOffsetFrames(s.sampleRate)
                peaks.value = k.id to withContext(Dispatchers.IO) { Waveform.peaks(repo.takeVocal(songId, k.id), 1, -off, s.lengthFrames - off, 4000) }
            }
        }
    }
    private var lastNudge = 0.0
    private fun active(s: Song, l: Local) = s.voice(voiceId)?.activeTakes?.let { v -> v.firstOrNull { it.id == (if (l.side == 0) l.a else l.b ?: l.a) } }

    // Recorte y desfase se aplican en vivo: cambiar de toma o mover una manija no corta el sonido.
    override fun key(s: Song) = listOf(soundKey(others(s)), s.voice(voiceId)?.activeTakes?.map { it.id })
    private fun others(s: Song) = s.copy(voices = s.voices.filter { it.id != voiceId }, sources = s.sources.filter { it.voiceId != voiceId })
    override fun tracks(s: Song) = SongTracks.full(repo, others(s)) + (s.voice(voiceId)?.activeTakes.orEmpty().map { SongTracks.take(repo, s, voiceId, it.id, true) })
    override fun live(t: Transport, s: Song) {
        val l = local.value; val on = active(s, l)
        SongTracks.sync(t.tracks, others(s), asExport = false)
        for (tr in t.tracks) {
            val take = s.voice(voiceId)?.take(tr.id.substringAfter(':').takeIf { tr.id.startsWith("take:") })
            if (take == null) { if (!l.guide) tr.muted = true; continue }
            SongTracks.sync(tr, s, take, applyTrim = true)
            tr.muted = take.id != on?.id
            if (take.id == on?.id) { l.dragIn?.let { tr.inFrame = s.msToFrame(it) }; l.dragOut?.let { tr.outFrame = s.msToFrame(it) } }
        }
        if (l.loop && on != null) t.setLoop(on.effectiveIn(s.sampleRate), on.effectiveOut(s.sampleRate, s.lengthFrames)) else t.setLoop(s.layout.rangeInFrame, s.layout.rangeOutFrame)
    }
    private fun refresh() { val t = transport.value; val s = song.value; if (t != null && s != null) live(t, s) }

    fun side(i: Int) = local.update { it.copy(side = i, dragIn = null, dragOut = null) }
    /** Tocar una toma de la lista la pone en el lado activo, salvo que ya esté en uno. */
    fun assign(id: String) = local.update { l -> when (id) { l.a -> l.copy(side = 0); l.b -> l.copy(side = 1); else -> if (l.side == 0 && l.b == null) l.copy(b = id, side = 1) else if (l.side == 0) l.copy(a = id) else l.copy(b = id) } }
    fun guide(on: Boolean) = local.update { it.copy(guide = on) }
    fun loop(on: Boolean) = local.update { it.copy(loop = on) }
    private fun take(f: (Song, Take) -> Take) { val s = song.value ?: return; val t = active(s, local.value) ?: return; runCatching { repo.updateTake(songId, voiceId, t.id) { f(s, it) } } }
    fun trim(a: Long, b: Long, commit: Boolean) {
        if (!commit) { local.update { it.copy(dragIn = a, dragOut = b) }; return }
        take { s, t -> t.copy(inFrame = s.msToFrame(a), outFrame = s.msToFrame(b)) }
        local.update { it.copy(dragIn = null, dragOut = null) }
    }
    fun markIn() { val u = ui.value ?: return; val m = ms(); trim(m.coerceIn(0, (u.outMs - 200).coerceAtLeast(0)), u.outMs, true) }
    fun markOut() { val u = ui.value ?: return; val m = ms(); trim(u.inMs, m.coerceIn(u.inMs + 200, maxOf(u.song.durationMs, u.inMs + 200)), true) }
    fun resetTrim() = take { _, t -> t.copy(inFrame = null, outFrame = null) }
    fun nudge(by: Double) = take { _, t -> t.copy(nudgeMs = (t.nudgeMs + by).coerceIn(-500.0, 500.0)) }
    /** Primer y último momento por encima del ruido, con un poco de aire para la respiración. */
    fun autoTrim() {
        val s = song.value ?: return; val w = peaks.value.second; if (w.isEmpty()) return
        val on = w.filter { it > 0 }.sorted(); if (on.isEmpty()) return
        val th = maxOf(on[on.size / 5] * 3, on.last() * .08f).coerceAtMost(on.last() * .5f)
        val a = w.indexOfFirst { it > th }; val b = w.indexOfLast { it > th }
        if (a < 0) return
        val ms = s.durationMs.toDouble() / w.size
        trim(((a * ms) - 350).toLong().coerceAtLeast(0), ((b * ms) + 500).toLong().coerceAtMost(s.durationMs), true)
    }
    fun makeFinal() { val s = song.value ?: return; val t = active(s, local.value) ?: return; repo.updateVoice(songId, voiceId) { it.copy(finalTakeId = t.id) } }
    fun trash(id: String) {
        repo.trashTake(songId, voiceId, id)
        val left = song.value?.voice(voiceId)?.activeTakes.orEmpty().filter { it.id != id }
        local.update { l -> val a = if (l.a == id) l.b ?: left.firstOrNull()?.id else l.a; l.copy(a = a, b = if (l.b == id || l.b == a) left.firstOrNull { it.id != a }?.id else l.b, side = 0) }
    }
}

class MixVM(id: String) : PlayerViewModel(id) {
    val solo = MutableStateFlow<String?>(null)
    val ui: StateFlow<MixUi?> = combine(song, playing, solo) { s, p, o -> s?.let { MixUi(it, p, emptyMap(), o) } }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    init { begin(); viewModelScope.launch { solo.collectLatest { val t = transport.value; val s = song.value; if (t != null && s != null) live(t, s) } } }

    override fun key(s: Song) = soundKey(s)
    override fun reverb(s: Song) = s.mix.reverb to s.mix.reverbSize
    /** Todas las pistas del video a volumen de referencia; el volumen real se pone en [live]. */
    override fun tracks(s: Song): List<MixTrack> = SongTracks.forExport(repo, s.copy(voices = s.voices.map { it.copy(muted = false) }, mix = s.mix.copy(guideGain = 1f)))
    override fun live(t: Transport, s: Song) {
        SongTracks.sync(t.tracks, s, asExport = true)
        val only = solo.value
        if (only != null) for (tr in t.tracks) tr.muted = tr.id != "voice:$only"
        t.setReverb(s.mix.reverb, s.mix.reverbSize)
    }
    fun levels(): Map<String, Float> = transport.value?.tracks.orEmpty().filter { it.id.startsWith("voice:") }.associate { it.id.substringAfter(':') to it.level }

    fun voice(id: String, f: (Voice) -> Voice) = update { s -> s.copy(voices = s.voices.map { if (it.id == id) f(it) else it }) }
    fun spread() = update { s -> val p = Songs.spread(s.videoOrder()).associate { it.id to it.pan }; s.copy(voices = s.voices.map { it.copy(pan = p[it.id] ?: it.pan) }) }
}

class VideoVM(id: String) : PlayerViewModel(id) {
    private val jobId = "exp:$id"
    val ui: StateFlow<VideoUi?> = combine(song, playing, App.jobs.jobs.map { l -> l.firstOrNull { it.id == jobId } }) { s, p, j -> s?.let { VideoUi(it, p, j) } }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    init { begin() }
    override fun key(s: Song) = listOf(soundKey(s), s.mix, s.voices.map { listOf(it.gain, it.pan, it.muted) })
    override fun reverb(s: Song) = s.mix.reverb to s.mix.reverbSize
    override fun tracks(s: Song) = SongTracks.forExport(repo, s)
    fun layout(f: (VideoLayout) -> VideoLayout) = update { it.copy(layout = f(it.layout)) }
    fun swap(a: String, b: String) = update { s ->
        val o = s.videoOrder().map { it.id }.toMutableList(); val i = o.indexOf(a); val j = o.indexOf(b)
        if (i < 0 || j < 0) s else { o[i] = b; o[j] = a; s.copy(layout = s.layout.copy(order = o)) }
    }
    fun framing(voice: String, f: Framing) = update { s -> s.copy(voices = s.voices.map { v -> if (v.id == voice) v.copy(takes = v.takes.map { if (it.id == v.finalTakeId) it.copy(framing = f) else it }) else v }) }
    fun export() {
        pause(); val title = song.value?.title ?: return
        App.jobs.launch(jobId, JobKind.EXPORT, songId, "Video de $title") { h -> Exporter.export(App.context, App.repo, songId, App.prefs.value.cameraDelayMs, h).toString() }
    }
    fun cancel() = App.jobs.cancel(jobId)
    fun dismiss() = App.jobs.dismiss(jobId)
}

class PartsVM(id: String) : PlayerViewModel(id) {
    private val sel = MutableStateFlow<Pair<Long, Long>?>(null)
    private val ideas = MutableStateFlow<List<com.juanmamix.tomasvocales.music.FragmentIdea>?>(null)
    private val density = MutableStateFlow(FloatArray(0))
    private var raw = FloatArray(0)

    val ui: StateFlow<PartsUi?> = combine(song, sel, ideas, density, playing) { s, r, i, d, p ->
        if (s == null || r == null) null else {
            val (a, b) = r
            val inside = if (raw.isEmpty()) emptyList() else raw.slice((a / 50).toInt().coerceIn(raw.indices)..(b / 50).toInt().coerceIn(raw.indices))
            PartsUi(s, a, b, i, d, p, s.voices.count { v -> s.partOf(v)?.notes?.any { it.endMs > a && it.startMs < b } == true }, inside.maxOrNull()?.toInt() ?: 0)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            val s = song.value ?: return@launch
            val f = s.focus
            val parts = s.voices.mapNotNull { s.partOf(it) }
            val found = withContext(Dispatchers.Default) {
                if (parts.isNotEmpty()) { raw = com.juanmamix.tomasvocales.music.Fragments.density(parts, s.durationMs.toInt()); val m = raw.max().coerceAtLeast(1f); density.value = FloatArray(raw.size) { raw[it] / m } }
                else s.sources.firstOrNull()?.let { src -> density.value = Waveform.peaks(repo.file(songId, src.file), src.channels, -src.offsetFrames, s.lengthFrames - src.offsetFrames, 2000) }
                com.juanmamix.tomasvocales.music.Fragments.suggest(parts, s.score?.beats.orEmpty())
            }
            ideas.value = found
            if (sel.value == null) sel.value = if (f != null) f.inMs to f.outMs else found.firstOrNull()?.let { it.startMs.toLong() to it.endMs.toLong() } ?: (0L to minOf(30_000L, s.durationMs))
        }
        begin()
        viewModelScope.launch { sel.collectLatest { val t = transport.value; val s = song.value; if (t != null && s != null) live(t, s) } }
    }
    override fun key(s: Song) = soundKey(s)
    override fun tracks(s: Song) = SongTracks.full(repo, s)
    override fun live(t: Transport, s: Song) { sel.value?.let { (a, b) -> t.setLoop(s.msToFrame(a), minOf(s.msToFrame(b), s.lengthFrames)) } }

    /** Al soltar una coma, se acomoda a la nota más cercana (hasta un cuarto de segundo). */
    fun range(a: Long, b: Long, commit: Boolean) {
        if (!commit) { sel.value = a to b; return }
        val notes = song.value?.let { s -> s.voices.mapNotNull { s.partOf(it) }.flatMap { it.notes } }.orEmpty()
        val i = notes.minByOrNull { kotlin.math.abs(it.startMs - a) }?.startMs?.toLong()?.takeIf { kotlin.math.abs(it - a) < 250 } ?: a
        val o = notes.minByOrNull { kotlin.math.abs(it.endMs - b) }?.endMs?.toLong()?.takeIf { kotlin.math.abs(it - b) < 250 } ?: b
        sel.value = if (o - i >= 1000) i to o else a to maxOf(b, a + 1000)
    }
    fun idea(i: com.juanmamix.tomasvocales.music.FragmentIdea) { sel.value = i.startMs.toLong() to i.endMs.toLong(); seek(i.startMs.toLong()); if (!playing.value) playPause() }
    fun focus(id: String?) = update { Songs.focus(it, id) }
    fun remove(id: String) = update { Songs.removeFragment(it, id) }
    fun use() {
        val (a, b) = sel.value ?: return
        update { s ->
            val name = com.juanmamix.tomasvocales.music.Fragments.title(s.voices.mapNotNull { s.partOf(it) }, a.toInt(), b.toInt())
            // Todo de punta a punta es la canción entera, no un tramo.
            if (a <= 100 && b >= s.durationMs - 100) Songs.focus(s, null) else Songs.addFragment(s, name.ifBlank { "Desde ${reloj(a)}" }, a, b)
        }
    }
}
