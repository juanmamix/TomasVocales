package com.juanmamix.tomasvocales.video

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.juanmamix.tomasvocales.audio.PcmSource
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.jobs.JobHandle
import com.juanmamix.tomasvocales.music.TimedLine
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Un export de la grilla, de principio a fin: mezcla → AAC, video compuesto → H.264, MP4 en
 * Películas/TomasVocales. Si hay más tomas que decodificadores disponibles, compone de a tandas en
 * archivos intermedios (un lienzo con las celdas de la tanda ya en su lugar y tamaño finales).
 */
internal class GridExport(
    private val context: Context,
    private val repo: SongRepository,
    private val song: Song,
    private val cameraDelayMs: Double,
    private val job: JobHandle,
    private val audio: (Long, Long, (Float) -> Unit) -> PcmSource,
    private val lyrics: List<TimedLine>? = null,
    /** Lo que [audio] agrega después del tramo (cola de reverb). */
    tail: Long = 0,
    /** Decodificadores simultáneos de videos originales, de mejor a peor caso. */
    private val ladder: List<Float> = listOf(4f, 2f, 1f),
) {
    /** Video de una voz, o de varias ya compuestas. */
    private class Src(val file: File, val voices: List<String>, val offsetUs: Long, val weight: Float, val onCanvas: Boolean)

    private val sr = song.sampleRate
    private val voices = GridLayouts.voicesInVideo(song)
    private val from = GridLayouts.range(song).first
    private val to = GridLayouts.range(song).second
    private val clock = ExportClock(from, to, tail, sr)
    private val frames = clock.frames
    /** Desde qué cuadro dejó de poder leerse el video de cada voz. */
    private val brokenAt = HashMap<String, Int>()

    fun run(): Uri {
        check(voices.isNotEmpty()) { "Elegí al menos una toma final para exportar" }
        check(to > from) { "El tramo elegido para exportar está vacío" }
        job.progress(0f, "Preparando…")

        val infos = voices.mapNotNull { v -> VideoInfo.probe(repo.takeVideo(song.id, v.finalTake!!.id))?.let { v.id to it } }.toMap()
        for (v in voices) if (v.id !in infos) brokenAt[v.id] = 0

        val spec = chooseSpec()
        val scenes = SceneBuilder(song, spec.width, spec.height, brokenAt.keys.toSet(),
            if (!song.layout.showLyrics) emptyList() else lyrics ?: SceneBuilder.lyricsOf(song))
        checkSpace(spec, infos.size)

        val tmp = newTempDir()
        try {
            job.progress(0.01f, "Mezclando el audio…")
            val source = audio(from, to) { job.progress(0.01f + 0.08f * it.coerceIn(0f, 1f), "Mezclando el audio…") }
            val aac = AacEncoder.encode(source, clock.audioFrames) { job.progress(0.09f + 0.05f * it, "Codificando el audio…") }
            return intoGallery { fd -> video(fd, spec, scenes, infos, aac, tmp) }
        } finally {
            tmp.deleteRecursively()
            active.remove(tmp.name)
        }
    }

    // ---- Video ----

    /** Prueba con varios decodificadores a la vez; si el teléfono no puede, con menos. */
    private fun video(fd: java.io.FileDescriptor, spec: EncoderSpec, scenes: SceneBuilder, infos: Map<String, VideoInfo>, aac: EncodedTrack, tmp: File) {
        for ((i, budget) in ladder.withIndex()) {
            try {
                Os.ftruncate(fd, 0); Os.lseek(fd, 0, OsConstants.SEEK_SET)
                tmp.listFiles()?.forEach { it.delete() }
                compose(fd, spec, scenes, infos, aac, tmp, budget)
                return
            } catch (e: Exception) {
                val few = e is DecoderTrouble || e is MediaCodec.CodecException
                if (!few || i == ladder.size - 1) throw e
                Log.w(TAG, "Con $budget decodificadores no se pudo; se reintenta con menos", e)
            }
        }
    }

    private fun compose(fd: java.io.FileDescriptor, spec: EncoderSpec, scenes: SceneBuilder, infos: Map<String, VideoInfo>, aac: EncodedTrack, tmp: File, budget: Float) {
        var sources = voices.filter { it.id in infos }.map { original(it.id, infos.getValue(it.id), scenes) }
        val rounds = ArrayList<List<List<Src>>>()
        // Planear todas las tandas antes de empezar, para que el avance sea parejo.
        // Cada tanda junta solo lo necesario: cuantas menos voces se recompriman, mejor.
        fun batches(list: List<Src>): List<List<Src>> {
            var total = list.sumOf { it.weight.toDouble() }
            val out = ArrayList<List<Src>>()
            var i = 0
            while (i < list.size) {
                val g = arrayListOf(list[i++])
                if (total > budget + 0.01) {
                    var sum = g[0].weight.toDouble()
                    while (i < list.size && (g.size < 2 || total - sum + 1 > budget + 0.01 && sum + list[i].weight <= budget + 0.01)) {
                        sum += list[i].weight
                        g.add(list[i++])
                    }
                    if (g.size > 1) total += 1 - sum
                }
                out.add(g)
            }
            return out
        }
        var plan = sources
        while (plan.size > 2 && plan.sumOf { it.weight.toDouble() } > budget + 0.01) {
            val b = batches(plan)
            if (b.size == plan.size) break
            rounds.add(b)
            plan = b.map { g -> if (g.size == 1) g[0] else Src(File(tmp, "x"), g.flatMap { it.voices }, 0, 1f, true) }
        }
        val passes = rounds.sumOf { r -> r.count { it.size > 1 } } + 1
        var pass = 0
        fun report(i: Int, label: String) {
            job.checkActive()
            if (i % 5 == 0) job.progress(0.14f + 0.86f * (pass + i / frames.toFloat()) / passes, label)
        }
        for (r in rounds.indices) {
            sources = batches(sources).map { group ->
                if (group.size == 1) return@map group[0]
                val ids = group.flatMap { it.voices }
                val out = File(tmp, "tanda-${pass}.mp4")
                val names = ids.mapNotNull { song.voice(it)?.name }.joinToString(", ")
                val s = spec.copy(bitrate = batchBitrate(spec, ids.size), internal = true)
                Mp4Writer(out).use { w ->
                    encodeVideo(context, s, w, frames, { report(it, "Preparando $names…") }) { scope ->
                        val look = open(scope, group, budget);
                        { i ->
                            val scene = scenes.at(songFrame(i))
                            scope.compositor.drawRaw(scene.cells.filter { it.voiceId in ids }, look(scene, i))
                        }
                    }
                }
                pass++
                Src(out, ids, 0, 1f, true)
            }
        }
        Mp4Writer(fd, aac).use { w ->
            encodeVideo(context, spec, w, frames, { report(it, "Armando el video…") }) { scope ->
                scope.compositor.setSong(song, scenes.lyrics)
                val look = open(scope, sources, budget);
                { i ->
                    val scene = scenes.at(songFrame(i))
                    scope.compositor.draw(scene, clock.fade(i), look(scene, i))
                }
            }
        }
    }

    /** Abre las fuentes; lo devuelto adelanta las que se ven en la escena y da el cuadro de cada voz. */
    private fun open(scope: PassScope, list: List<Src>, budget: Float): (Scene, Int) -> (String) -> VideoFrame? {
        val opened = list.mapIndexed { i, s -> s to scope.own(SafeSource(s.file, scope, software = budget <= 1f && i > 0, onCanvas = s.onCanvas, canRetry = budget > ladder.last())) }
        return { scene, i ->
            val visible = scene.cells.filter { it.plate < 1f && i < (brokenAt[it.voiceId] ?: Int.MAX_VALUE) }.map { it.voiceId }
            val frame = HashMap<String, VideoFrame>()
            for ((s, src) in opened) {
                val here = s.voices.filter { it in visible }
                if (here.isEmpty()) continue
                src.advanceTo(if (s.onCanvas) frameTimeUs(i) else songFrame(i) * 1_000_000L / sr + frameTimeUs(0) - s.offsetUs)
                if (src.dead) {
                    // Un intermedio lo hicimos nosotros: si no se lee es un problema del teléfono, no de la toma.
                    if (s.onCanvas) throw DecoderTrouble("No se pudo leer un video intermedio", null, true)
                    for (v in s.voices) brokenAt[v] = minOf(brokenAt[v] ?: i, i)
                } else if (src.hasImage) for (v in here) frame[v] = src
            }
            frame::get
        }
    }

    private fun songFrame(i: Int) = clock.songFrame(i)

    /** El video de la toma; si la celda es chica y ya hay copia liviana con resolución de sobra, esa. */
    private fun original(voiceId: String, info: VideoInfo, scenes: SceneBuilder): Src {
        val take = song.voice(voiceId)!!.finalTake!!
        val offset = (take.videoOffsetMs(cameraDelayMs) * 1000).toLong()
        val proxy = Proxies.existing(repo, song.id, take.id)?.let { f -> VideoInfo.probe(f)?.let { f to it } }
        if (proxy != null) {
            val (w, h) = proxy.second.let { it.displayWidth to it.displayHeight }
            val enough = (0 until frames step 5).all { i ->
                val c = scenes.at(songFrame(i)).cells.firstOrNull { it.voiceId == voiceId } ?: return@all true
                val k = Crop.of(w / h.toFloat(), c.width / c.height.toFloat(), c.framing)
                (k.r - k.l) * w >= c.width * 0.97f
            }
            if (enough) return Src(proxy.first, listOf(voiceId), offset, 1 / 3f, false)
        }
        return Src(repo.takeVideo(song.id, take.id), listOf(voiceId), offset, 1f, false)
    }

    // ---- Tamaño y espacio ----

    private fun chooseSpec(): EncoderSpec {
        val q = song.layout.quality
        val sizes = (listOf(q) + listOf(1080, 720, 540, 360).filter { it < q }).map { GridLayouts.canvasSize(song.layout.aspect, it) }
        return EncoderSpec.choose(sizes) { w, h -> (w.toLong() * h * FPS * 0.19).toInt().coerceIn(2_500_000, 20_000_000) }
    }

    /** Alta calidad para lo que ocupa la tanda: se vuelve a comprimir después. */
    private fun batchBitrate(spec: EncoderSpec, voicesInBatch: Int) =
        (spec.width.toLong() * spec.height * FPS * 0.6 * (voicesInBatch / voices.size.toDouble()).coerceIn(0.25, 1.0)).toInt().coerceIn(3_000_000, 40_000_000)

    private fun checkSpace(spec: EncoderSpec, videos: Int) {
        val secs = frames / FPS.toDouble() + 1
        val final = (spec.bitrate + 200_000) / 8.0 * secs * 1.1
        val temp = if (videos <= ladder.first()) 0.0 else spec.width.toDouble() * spec.height * FPS * 0.6 / 8 * secs * 1.1
        val need = final + temp + 30e6
        val free = minOf(freeBytes(context.cacheDir), Environment.getExternalStorageDirectory()?.let { freeBytes(it) } ?: Long.MAX_VALUE)
        check(free >= need) { "No alcanza el espacio. Liberá ${((need - free) / 1e6).toLong() + 1} MB" }
    }

    private fun freeBytes(dir: File): Long = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    private fun newTempDir(): File {
        val root = File(context.cacheDir, "export").apply { mkdirs() }
        // Restos de un export que murió con la app.
        root.listFiles()?.filter { it.name !in active }?.forEach { it.deleteRecursively() }
        val name = UUID.randomUUID().toString()
        active.add(name)
        return File(root, name).apply { mkdirs() }
    }

    // ---- Galería ----

    private fun intoGallery(write: (java.io.FileDescriptor) -> Unit): Uri {
        val cr = context.contentResolver
        val base = song.title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").trim().take(60).ifBlank { "Coro" }
        val name = "$base ${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(Date())}.mp4"
        val uri = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/TomasVocales")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }) ?: error("No se pudo crear el video en la galería")
        try {
            (cr.openFileDescriptor(uri, "rw") ?: error("No se pudo abrir el video en la galería")).use { pfd ->
                write(pfd.fileDescriptor)
                Os.fsync(pfd.fileDescriptor)
            }
            job.checkActive()
            check(cr.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) > 0) { "No se pudo guardar el video en la galería" }
            job.progress(1f, "Listo")
            return uri
        } catch (e: Throwable) {
            runCatching { cr.delete(uri, null, null) }
            throw e
        }
    }

    private companion object {
        const val TAG = "GridExport"
        val active: MutableSet<String> = Collections.synchronizedSet(HashSet())
    }
}
