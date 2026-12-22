package com.juanmamix.tomasvocales.audio

import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.data.AudioSource
import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.GuidePreset
import com.juanmamix.tomasvocales.data.Settings
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.SourceRole
import com.juanmamix.tomasvocales.data.Take
import com.juanmamix.tomasvocales.data.Voice
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Arma las pistas de una canción. Bloqueante (puede sintetizar partes y transponer bases): llamar en Dispatchers.Default. */
object SongTracks {

    /**
     * ids: "voice:<voiceId>" (toma final), "part:<voiceId>" (sintetizador), "src:<sourceId>" (audio de guía), "click".
     *
     * Suena la canción lo más completa posible. De cada voz suena UNA cosa: su toma final; si no hay, su
     * pista de audio (role VOICE); si no hay, el sintetizador. Lo demás está igual, silenciado, para
     * poder prenderlo en vivo. Las bases suenan siempre.
     */
    fun full(repo: SongRepository, song: Song): List<MixTrack> = fullOf(repo, measured(repo, song))

    private fun fullOf(repo: SongRepository, song: Song): List<MixTrack> {
        val b = Builder(repo, song)
        for (v in song.voices) b.final(v)
        for (s in song.sources) b.source(s)
        for (v in song.voices) b.part(v)
        b.click(settings().clickVolume, muted = !settings().metronome)
        return b.build().also { sync(it, song, asExport = false) }
    }

    /**
     * Lleva a pistas ya creadas (con [full] o [forExport]) los ajustes actuales de la canción: volúmenes,
     * paneo, silencios, recorte y ajuste fino, sin reconstruir el Transport. Con [asExport] la guía queda
     * como va a salir en el video (song.mix.guideGain). Si cambió QUÉ toma es la final hay que rearmar.
     */
    fun sync(tracks: List<MixTrack>, song: Song, asExport: Boolean) {
        val bases = song.sources.any { it.role == SourceRole.BASE }
        val guide = if (asExport) song.mix.guideGain else 1f
        val n = norm(song)
        for (t in tracks) {
            val key = t.id.substringAfter(':')
            when (t.id.substringBefore(':')) {
                "voice" -> song.voice(key)?.let { v ->
                    t.gain = v.gain; t.pan = v.pan; t.muted = v.muted
                    val take = v.finalTake
                    if (take != null && t.file.name == "${take.id}.pcm") { t.baseGain = level(take, song) * n; place(t, song, take, trim = true) }
                }
                "src" -> song.sources.firstOrNull { it.id == key }?.let { s ->
                    val v = song.voice(s.voiceId)
                    t.gain = s.gain * guide
                    t.offsetFrames = s.offsetFrames
                    t.muted = if (s.role == SourceRole.BASE) guide <= 0f else asExport || v?.finalTake != null || v?.muted == true
                }
                "part" -> song.voice(key)?.let { v ->
                    val stem = song.sources.any { it.role == SourceRole.VOICE && it.voiceId == v.id }
                    t.gain = v.gain * guide
                    t.pan = v.pan
                    t.muted = v.muted || (if (asExport) bases || guide <= 0f else v.finalTake != null || stem)
                }
            }
        }
    }

    /** Lo mismo para una pista de [take]: aplica en vivo el recorte y el ajuste fino de la toma. */
    fun sync(track: MixTrack, song: Song, take: Take, applyTrim: Boolean) {
        track.baseGain = level(take, song)
        place(track, song, take, applyTrim)
    }

    /** Lo que se oye al grabar la voz según el preset (sin la propia toma). */
    fun guideFor(repo: SongRepository, song: Song, voiceId: String, preset: GuidePreset, metronome: Boolean): List<MixTrack> {
        val b = Builder(repo, song)
        val me = song.voice(voiceId) ?: error("La voz ya no existe")
        val vol = settings().guideVolume
        val others = song.voices.filter { it.id != voiceId }
        val bases = song.sources.filter { it.role == SourceRole.BASE }

        fun mine(gain: Float): Boolean {
            if (song.partOf(me)?.notes?.isNotEmpty() == true) { b.part(me, gain * vol, pan = 0f); return true }
            val stems = song.sources.filter { it.role == SourceRole.VOICE && it.voiceId == voiceId }
            stems.forEach { b.source(it, gain * vol) }
            return stems.isNotEmpty()
        }
        fun bases(gain: Float) = bases.forEach { b.source(it, gain * vol) }
        /** Guía de otra voz: su parte sintetizada o su pista de audio. */
        fun guideOf(v: Voice, gain: Float) {
            if (song.partOf(v)?.notes?.isNotEmpty() == true) b.part(v, gain * vol)
            else song.sources.filter { it.role == SourceRole.VOICE && it.voiceId == v.id }.forEach { b.source(it, gain * vol) }
        }

        when (preset) {
            GuidePreset.MY_LINE -> if (!mine(1f)) bases(1f)
            GuidePreset.MY_LINE_AND_BASE -> {
                mine(1f)
                if (bases.isNotEmpty()) bases(0.7f) else others.forEach { guideOf(it, 0.3f) }
            }
            GuidePreset.RECORDED_CHOIR -> {
                val done = others.filter { it.finalTake != null }
                done.forEach { b.final(it, vol) }
                if (!mine(if (done.isEmpty()) 1f else 0.4f) && done.isEmpty()) bases(1f)
            }
            GuidePreset.EVERYTHING -> {
                mine(1f)
                bases(0.7f)
                others.forEach { if (it.finalTake != null) b.final(it, vol * 0.9f) else guideOf(it, 0.35f) }
            }
        }
        if (metronome) b.click(settings().clickVolume, muted = false)
        return b.build()
    }

    /** Pista de una toma puntual, id "take:<takeId>", con su recorte aplicado o no y nivelada por RMS si song.mix.autoLevel. */
    fun take(repo: SongRepository, song: Song, voiceId: String, takeId: String, applyTrim: Boolean): MixTrack {
        val t = withStats(repo, song, voiceId, song.voice(voiceId)?.take(takeId) ?: error("La toma ya no existe"))
        return takeTrack("take:$takeId", repo, song, t, applyTrim).also { it.baseGain = level(t, song) }
    }

    /** Solo lo que va al video: finales no silenciadas + guía con song.mix.guideGain (si > 0). */
    fun forExport(repo: SongRepository, song: Song): List<MixTrack> = exportOf(repo, measured(repo, song))

    private fun exportOf(repo: SongRepository, song: Song): List<MixTrack> {
        val b = Builder(repo, song)
        song.voices.filter { !it.muted }.forEach { b.final(it) }
        if (song.mix.guideGain > 0f) {
            val bases = song.sources.filter { it.role == SourceRole.BASE }
            if (bases.isNotEmpty()) bases.forEach { b.source(it) } else song.voices.filter { !it.muted }.forEach { b.part(it) }
        }
        return b.build().also { sync(it, song, asExport = true) }
    }

    // ---- Construcción ----

    private fun settings() = runCatching { App.prefs.value }.getOrDefault(Settings())

    /** Con más voces cada una va un poco más baja (suma de potencias), para que el total no trepe. */
    private fun norm(song: Song) =
        if (!song.mix.autoLevel) 1f else 1f / sqrt((song.voices.count { it.finalTake != null && !it.muted } * 0.5f).coerceAtLeast(1f))

    /** Lleva la voz a un RMS parejo ([TARGET_RMS] por canal, paneada al centro) sin que su pico pase de 0,9. */
    internal fun level(t: Take, song: Song): Float {
        if (!song.mix.autoLevel || t.rms <= 1e-5f) return 1f
        return (min(TARGET_RMS / t.rms, 0.9f / max(t.peak, 1e-4f)) * 1.41421356f).coerceIn(0.1f, 24f)
    }

    /** Las tomas viejas (o recuperadas) no traen pico ni RMS: se miden una vez y quedan guardadas. */
    private fun withStats(repo: SongRepository, song: Song, voiceId: String, t: Take): Take {
        if (t.rms > 0f) return t
        val f = repo.takeVocal(song.id, t.id)
        if (!f.exists()) return t
        val (peak, rms) = Levels.measure(f, song.sampleRate)
        runCatching { repo.updateTake(song.id, voiceId, t.id) { it.copy(peak = peak, rms = rms) } }
        return t.copy(peak = peak, rms = rms)
    }

    /** La canción con todas las tomas finales medidas (así [sync] puede nivelar sin tocar el disco). */
    private fun measured(repo: SongRepository, song: Song): Song =
        if (song.voices.all { (it.finalTake?.rms ?: 1f) > 0f }) song
        else song.copy(voices = song.voices.map { v ->
            val t = v.finalTake?.let { withStats(repo, song, v.id, it) } ?: return@map v
            v.copy(takes = v.takes.map { if (it.id == t.id) t else it })
        })

    private fun takeTrack(id: String, repo: SongRepository, song: Song, t: Take, trim: Boolean): MixTrack =
        MixTrack(id, repo.takeVocal(song.id, t.id), 1, 0, Bus.VOICE).also { place(it, song, t, trim) }

    /** Aun sin recorte, los bordes de la grabación llevan fundido para que no hagan click. */
    private fun place(track: MixTrack, song: Song, t: Take, trim: Boolean) {
        val sr = song.sampleRate
        val off = t.audioOffsetFrames(sr)
        val end = off + track.file.length() / 2
        track.offsetFrames = off
        track.inFrame = if (trim) t.effectiveIn(sr) else off
        track.outFrame = if (trim) minOf(song.lengthFrames, t.outFrame ?: Long.MAX_VALUE, end) else end
    }

    private class Builder(val repo: SongRepository, val song: Song) {
        private val jobs = ArrayList<() -> MixTrack?>()

        fun final(v: Voice, gain: Float = v.gain) {
            val t0 = v.finalTake ?: return
            jobs += {
                val t = withStats(repo, song, v.id, t0)
                if (!repo.takeVocal(song.id, t.id).exists()) null
                else takeTrack("voice:${v.id}", repo, song, t, true).also { it.gain = gain; it.pan = v.pan; it.baseGain = level(t, song) * norm(song) }
            }
        }

        fun source(s: AudioSource, gain: Float = 1f) {
            jobs += { MixTrack("src:${s.id}", sourceFile(repo, song, s), s.channels, s.offsetFrames, Bus.GUIDE, gain = gain * s.gain) }
        }

        fun part(v: Voice, gain: Float = 1f, pan: Float = v.pan) {
            val p = song.partOf(v)?.takeIf { it.notes.isNotEmpty() } ?: return
            val tr = song.transposeOf(v)
            jobs += {
                val f = SongCache.file(repo, song.id, Synth.cacheName(p, tr, song.sampleRate, song.lengthFrames, Timbre.CHOIR)) {
                    Synth.renderPart(p, tr, song.sampleRate, song.lengthFrames, Timbre.CHOIR, it)
                }
                MixTrack("part:${v.id}", f, 1, 0, Bus.GUIDE, gain = gain, pan = pan)
            }
        }

        fun click(gain: Float, muted: Boolean) {
            val beats = beatsOf(song)
            if (beats.isEmpty()) return
            jobs += {
                val f = SongCache.file(repo, song.id, "click_${Integer.toHexString(beats.hashCode())}_${song.sampleRate}_${song.lengthFrames}.pcm") {
                    Synth.renderClicks(beats, song.sampleRate, song.lengthFrames, it)
                }
                MixTrack("click", f, 1, 0, Bus.CLICK, gain = gain, muted = muted)
            }
        }

        /** Sintetizar es pura CPU: en paralelo, un hilo por núcleo (hasta 4). */
        fun build(): List<MixTrack> {
            if (jobs.size <= 1) return jobs.mapNotNull { it() }
            val pool = Executors.newFixedThreadPool(min(4, Runtime.getRuntime().availableProcessors()))
            try {
                return jobs.map { j -> pool.submit(Callable { j() }) }.mapNotNull {
                    try { it.get() } catch (e: ExecutionException) { throw e.cause ?: e }
                }
            } finally { pool.shutdownNow() }
        }
    }

    /** Pulsos de la partitura, o una grilla de 4/4 si solo hay un BPM a mano. */
    internal fun beatsOf(song: Song): List<Beat> {
        song.score?.beats?.takeIf { it.isNotEmpty() }?.let { return it }
        val bpm = song.bpm?.takeIf { it in 20..400 } ?: return emptyList()
        val step = 60000.0 / bpm
        return (0 until (song.durationMs / step).toInt() + 1).map { Beat((it * step).toInt(), it % 4 == 0) }
    }

    /** Pista de audio en el tono de la canción: si está transpuesta, una copia cacheada. */
    internal fun sourceFile(repo: SongRepository, song: Song, s: AudioSource): File {
        val f = repo.file(song.id, s.file)
        if (song.transpose == 0 || !f.exists()) return f
        val name = "shift_${s.id}_${song.transpose}_${java.lang.Long.toHexString(f.length() * 31 + f.lastModified())}.pcm"
        return SongCache.file(repo, song.id, name) { AudioImport.pitchShift(f, s.channels, song.sampleRate, song.transpose, it) }
    }

    private const val TARGET_RMS = 0.085f
}

/** Derivados en repo.cacheDir: se escriben aparte y se renombran, así nunca queda uno a medias. */
internal object SongCache {
    private const val MAX_BYTES = 500L * 1024 * 1024
    private val locks = ConcurrentHashMap<String, Any>()

    fun file(repo: SongRepository, songId: String, name: String, make: (File) -> Unit): File {
        val f = File(repo.cacheDir(songId), name)
        synchronized(locks.getOrPut(f.path) { Any() }) {
            if (f.exists()) { f.setLastModified(System.currentTimeMillis()); return f }
            val tmp = File(f.path + ".tmp")
            try {
                make(tmp)
                check(tmp.renameTo(f)) { "No se pudo guardar el audio de la guía. ¿Queda espacio?" }
            } finally { tmp.delete() }
        }
        prune(repo.cacheDir(songId), f)
        return f
    }

    /** Borra lo más viejo si se pasa del límite; nunca lo usado en los últimos 15 minutos. */
    private fun prune(dir: File, keep: File) {
        val all = dir.listFiles { x -> listOf("synth_", "shift_", "click_", "nota_").any { x.name.startsWith(it) } && x.name.endsWith(".pcm") } ?: return
        var total = all.sumOf { it.length() }
        val old = System.currentTimeMillis() - 15 * 60_000
        for (x in all.sortedBy { it.lastModified() }) {
            if (total <= MAX_BYTES) return
            if (x == keep || x.lastModified() > old) continue
            total -= x.length()
            x.delete()
        }
    }
}

internal object Levels {
    /**
     * Pico y RMS de una voz. El RMS solo cuenta los tramos donde se canta (ventanas de 50 ms a menos de
     * 22 dB de las más fuertes): los silencios de la partitura no hacen creer que la toma es más baja.
     */
    fun measure(file: File, sampleRate: Int): Pair<Float, Float> {
        val win = sampleRate / 20
        val e = ArrayList<Float>()
        var peak = 0f
        PcmReader(file, 1).use { r ->
            val b = FloatArray(win)
            var p = 0L
            while (p < r.frames) {
                r.read(p, win, b)
                var s = 0f
                for (v in b) { s += v * v; val a = kotlin.math.abs(v); if (a > peak) peak = a }
                e += s / win
                p += win
            }
        }
        if (e.isEmpty()) return 0f to 0f
        val top = e.sorted()[(e.size * 0.95f).toInt().coerceAtMost(e.size - 1)]
        val sung = e.filter { it >= top * 0.0063f }
        return peak to max(1e-5f, sqrt(sung.average().toFloat()))
    }
}
