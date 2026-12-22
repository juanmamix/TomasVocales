package com.juanmamix.tomasvocales.record

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.audio.AudioOut
import com.juanmamix.tomasvocales.audio.AudioRoute
import com.juanmamix.tomasvocales.audio.Bus
import com.juanmamix.tomasvocales.audio.Levels
import com.juanmamix.tomasvocales.audio.MixEngine
import com.juanmamix.tomasvocales.audio.MixTrack
import com.juanmamix.tomasvocales.audio.PitchReading
import com.juanmamix.tomasvocales.audio.PitchTracker
import com.juanmamix.tomasvocales.audio.PlaybackGuard
import com.juanmamix.tomasvocales.audio.Routes
import com.juanmamix.tomasvocales.audio.SongCache
import com.juanmamix.tomasvocales.audio.SongTracks
import com.juanmamix.tomasvocales.audio.StreamClock
import com.juanmamix.tomasvocales.audio.Synth
import com.juanmamix.tomasvocales.audio.TakeSync
import com.juanmamix.tomasvocales.audio.Timbre
import com.juanmamix.tomasvocales.audio.VocalRecorder
import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.GuidePreset
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.PendingTake
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Take
import com.juanmamix.tomasvocales.music.Tuning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Graba una toma: guía + cuenta previa por auriculares, cámara (CameraX, video sin audio) y micrófono.
 * El guardado corre en App.scope: nunca depende de la pantalla.
 *
 * Todos los métodos van en el hilo principal.
 */
class RecordingController(private val context: Context, private val repo: SongRepository, val songId: String, val voiceId: String) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = ContextCompat.getMainExecutor(app)
    private val _state = MutableStateFlow(RecState())
    val state: StateFlow<RecState> get() = _state

    private var provider: ProcessCameraProvider? = null
    private var capture: VideoCapture<Recorder>? = null
    private var preview: Preview? = null
    /** La cámara no se puede usar: se graba solo la voz, avisando. */
    private var cameraFailed = false
    private var released = false
    private var run: Run? = null
    /** Lo último que se está cerrando: el micrófono tiene que quedar libre antes de volver a abrirlo. */
    private var closing: Job? = null

    /** Todo lo de UNA toma. Los campos se tocan en el hilo principal salvo que se aclare. */
    private inner class Run(val song: Song, val startFrame: Long, val endFrame: Long?, val count: CountIn, val rehearse: Boolean = false) {
        val id = SongRepository.newId("t")
        val sr = song.sampleRate
        /** Frame de la canción en el que arranca el stream de salida (antes de la cuenta). */
        val zero = count.leadFrame(sr)
        val until = endFrame ?: song.lengthFrames
        val route = AudioRoute.current(app)
        val latencyMs = Routes.latencyOrDefault(route)
        val shownLatency = Routes.displayLatencyMs(route) * sr / 1000
        val warnings = LinkedHashSet<String>()
        val vocal: File = repo.takeVocal(songId, id)
        val video: File = repo.takeVideo(songId, id)
        val closing = AtomicBoolean(false)

        var job: Job? = null
        var engine: MixEngine? = null
        var out: AudioOut? = null
        var rec: VocalRecorder? = null
        var recording: Recording? = null
        val videoStarted = CompletableDeferred<Boolean>()
        val videoDone = CompletableDeferred<VideoRecordEvent.Finalize>()
        var videoStartNanos = Long.MAX_VALUE
        var pendingUpdated = false

        // Los escribe el hilo del micrófono.
        @Volatile var level = 0f
        @Volatile var pitch: PitchReading? = null
        @Volatile var clipped = 0
        val curveFrame = ArrayList<Long>()
        val curveMidi = ArrayList<Float>()

        /** Lo que está saliendo por el auricular según el sistema, sin descontar latencia calibrada. */
        fun rawPosition(): Double {
            val o = out ?: return zero.toDouble()
            val e = engine ?: return zero.toDouble()
            return e.songFrameAt(o.livePosition(), clamp = false)
        }
        fun heardPosition(): Long = max(zero, (rawPosition() - shownLatency).toLong())
        val guard = PlaybackGuard(app, exclusive = true) { reason ->
            interrupted(this, if (reason == PlaybackGuard.Reason.NOISY) TakeWarnings.HEADPHONES_UNPLUGGED else TakeWarnings.FOCUS_LOST)
        }
    }

    init {
        scope.launch {
            AudioRoute.flow(app).collect { r ->
                _state.update { it.copy(route = r, calibrated = Routes.calibrated(r) != null) }
                val x = run
                if (x != null && r.key != x.route.key) interrupted(x, TakeWarnings.ROUTE_CHANGED)
            }
        }
        // Sintetizar la guía tarda: adelantarla mientras la persona se acomoda.
        scope.launch(Dispatchers.Default) {
            runCatching { repo.get(songId)?.let { s -> s.voice(voiceId)?.let { v -> SongTracks.guideFor(repo, s, voiceId, v.guidePreset, metronome = false) } } }
        }
    }

    // ---- Cámara ----

    fun bindCamera(owner: LifecycleOwner, surface: Preview.SurfaceProvider) {
        if (released) return
        if (app.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            _state.update { it.copy(cameraReady = false, error = "Falta el permiso de cámara. Activalo en los ajustes de la app.") }
            return
        }
        cameraFailed = false
        val future = ProcessCameraProvider.getInstance(app)
        future.addListener({
            if (released) return@addListener
            try {
                val p = future.get()
                provider = p
                val pv = Preview.Builder().build().also { it.surfaceProvider = surface }
                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
                    .build()
                val vc = VideoCapture.Builder(recorder).setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).build()
                val selector = if (p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                p.unbindAll()
                val cam = p.bindToLifecycle(owner, selector, pv, vc)
                capture = vc
                preview = pv
                cam.cameraInfo.cameraState.observe(owner) { s ->
                    if (capture !== vc) return@observe
                    val msg = when (s.error?.code) {
                        null -> null
                        CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE -> "Otra app está usando la cámara"
                        CameraState.ERROR_CAMERA_DISABLED, CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> "El teléfono tiene la cámara bloqueada"
                        else -> "Falló la cámara"
                    }
                    _state.update { it.copy(cameraReady = s.type == CameraState.Type.OPEN, error = msg ?: it.error?.takeIf { e -> !e.contains("cámara") }) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "cámara", e)
                cameraFailed = true
                capture = null
                _state.update { it.copy(cameraReady = false, error = "No se pudo abrir la cámara. Podés grabar igual: se guarda solo la voz.") }
            }
        }, main)
    }

    // ---- Grabar ----

    /**
     * Arranca desde [startFrame] (con cuenta previa antes) hasta que se llame a stop() o termine la canción.
     * Con [endFrame] graba solo ese fragmento: la guía se apaga ahí, el micrófono sigue ~1 s más y la
     * toma se guarda sola, recortada a [startFrame, endFrame + 0,4 s].
     */
    fun start(startFrame: Long, preset: GuidePreset, countInBeats: Int, metronome: Boolean, endFrame: Long? = null) = begin(startFrame, preset, countInBeats, metronome, endFrame, false)

    /**
     * Lo mismo que [start] pero sin grabar: ni cámara, ni archivos, ni toma. Suena una vuelta, se ve la
     * afinación en vivo y al final deja el resultado en [RecState.lap] y vuelve a IDLE.
     */
    fun rehearse(startFrame: Long, preset: GuidePreset, countInBeats: Int, metronome: Boolean, endFrame: Long? = null) = begin(startFrame, preset, countInBeats, metronome, endFrame, true)

    private fun begin(startFrame: Long, preset: GuidePreset, countInBeats: Int, metronome: Boolean, endFrame: Long?, rehearse: Boolean) {
        if (released || run != null || _state.value.phase == RecPhase.SAVING) return
        fun refuse(msg: String) = _state.update { it.copy(phase = RecPhase.ERROR, error = msg, saved = null) }
        val song = repo.get(songId) ?: return refuse("La canción ya no existe")
        if (!VocalRecorder.hasPermission(app)) return refuse(VocalRecorder.MSG_NO_MIC)
        if (!rehearse && !cameraFailed && app.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            return refuse("Falta el permiso de cámara. Activalo en los ajustes de la app.")
        if (!rehearse && !cameraFailed && capture == null) return refuse("La cámara todavía no está lista. Probá de nuevo en un segundo.")
        if (!rehearse && repo.takesDir(songId).usableSpace < MIN_FREE) return refuse("Queda muy poco espacio en el teléfono (hacen falta al menos 300 MB). Liberá espacio y volvé a intentar.")
        val sr = song.sampleRate
        val from = startFrame.coerceIn(0, song.lengthFrames)
        val end = endFrame?.coerceAtMost(song.lengthFrames)?.takeIf { it < song.lengthFrames }
        if ((end ?: song.lengthFrames) - from < sr / 2) return refuse("El fragmento es demasiado corto")

        val beats = SongTracks.beatsOf(song)
        val r = Run(song, from, end, CountIn.of(from, sr, beats, countInBeats.coerceIn(0, 16)), rehearse)
        run = r
        _state.update {
            it.copy(phase = RecPhase.PREPARING, countdown = 0, positionFrames = from, level = 0f, pitch = null, saved = null, error = null,
                route = r.route, calibrated = Routes.calibrated(r.route) != null)
        }
        r.job = scope.launch {
            try { prepare(r, preset, metronome); follow(r) }
            catch (e: CancellationException) { throw e }
            catch (e: Throwable) { Log.e(TAG, "grabando", e); abort(r, e.message ?: "No se pudo grabar") }
        }
    }

    private suspend fun prepare(r: Run, preset: GuidePreset, metronome: Boolean) {
        val tracks = withContext(Dispatchers.Default) { guide(r, preset, metronome) }
        closing?.join()
        check(r.guard.acquire()) { "Otra app está usando el audio (¿una llamada?). Cerrala y volvé a intentar." }
        val vc = if (r.rehearse) null else capture
        if (vc != null) {
            r.recording = vc.output.prepareRecording(app, FileOutputOptions.Builder(r.video).build()).start(main) { e -> onVideo(r, e) }
            check(withTimeoutOrNull(6000) { r.videoStarted.await() } == true) { "La cámara no arrancó. Cerrá otras apps que la usen y volvé a intentar." }
        } else r.warnings += TakeWarnings.NO_VIDEO

        if (Routes.calibrated(r.route) == null) r.warnings += TakeWarnings.NOT_CALIBRATED
        if (!r.route.isHeadphones) r.warnings += TakeWarnings.NO_HEADPHONES

        val rec = VocalRecorder(app, r.sr, if (r.rehearse) null else r.vocal)
        val tracker = PitchTracker(r.sr)
        rec.listeners.add { s, n, first ->
            val pk = VocalRecorder.peak(s, n)
            if (pk > 0.985f) r.clipped++
            r.level = max(pk, r.level * 0.82f)
            val p = tracker.feed(s, n)
            r.pitch = p
            if (p != null) synchronized(r.curveFrame) { r.curveFrame += first + n - tracker.delayFrames; r.curveMidi += p.midi }
        }
        rec.onFailure = { e -> main.execute { interrupted(r, if (e is IOException) TakeWarnings.DISK_FULL else TakeWarnings.MIC_FAILED) } }
        r.rec = rec
        withContext(Dispatchers.IO) {
            rec.start()
            // Desde acá, si la app muere, la voz se recupera al volver a abrirla.
            if (!r.rehearse) repo.writePending(songId, PendingTake(voiceId, pendingTake(r, r.zero, r.zero * 1000.0 / r.sr)))
        }
        check(r.recording == null || !r.videoDone.isCompleted) { "La cámara se detuvo. Volvé a intentar." }
        val engine = MixEngine(r.sr, tracks, r.zero, r.until, tailFrames = r.sr * 4L, endFade = if (r.endFrame != null) r.sr * 80 / 1000 else 0)
        r.engine = engine
        r.out = AudioOut(
            r.sr, render = engine::render, onClose = engine::close,
            onEnd = { ok, e -> if (e != null) Log.e(TAG, "salida", e); main.execute { if (ok) finish(r, tail = false) else interrupted(r, TakeWarnings.AUDIO_FAILED) } },
        ).start()
        _state.update { it.copy(phase = if (r.rehearse) RecPhase.REHEARSING else if (r.count.beatsMs.isEmpty()) RecPhase.RECORDING else RecPhase.COUNT_IN, countdown = r.count.beatsMs.size, positionFrames = r.zero) }
    }

    /** Guía según el preset + clicks de la cuenta previa + la nota de entrada si no se la va a oír antes. */
    private fun guide(r: Run, preset: GuidePreset, metronome: Boolean): List<MixTrack> {
        val song = r.song
        val tracks = SongTracks.guideFor(repo, song, voiceId, preset, metronome).toMutableList()
        val beats = r.count.beatsMs
        if (beats.isEmpty()) return tracks
        // El metrónomo de la canción empieza cuando termina la cuenta, si no sonarían los dos.
        tracks.firstOrNull { it.id == "click" }?.inFrame = r.startFrame
        val prefs = App.prefs.value
        val rel = beats.mapIndexed { i, b -> Beat((b - r.count.leadMs).toInt(), i == 0) }
        val len = r.startFrame - r.zero
        val clicks = SongCache.file(repo, songId, "click_c${Integer.toHexString(rel.hashCode())}_${r.sr}_$len.pcm") { Synth.renderClicks(rel, r.sr, len, it) }
        tracks += MixTrack("cuenta", clicks, 1, r.zero, Bus.CLICK, gain = max(prefs.clickVolume, 0.35f))

        val voice = song.voice(voiceId) ?: return tracks
        val notes = song.partOf(voice)?.notes.orEmpty()
        val start = r.count.startMs
        val heard = notes.any { it.endMs > beats.first() && it.startMs < start - 50 }
        val first = notes.firstOrNull { it.startMs >= start - 50 && it.startMs < start + 8000 }
        if (!heard && first != null) {
            val ms = min(1600.0, (start - beats.first()) * 0.6).toInt()
            val part = Part("nota", "", listOf(Note(0, ms, first.pitch, 80, "ah")))
            val total = r.sr * (ms + 500L) / 1000
            val tr = song.transposeOf(voice)
            val f = SongCache.file(repo, songId, Synth.cacheName(part, tr, r.sr, total, Timbre.CHOIR)) { Synth.renderPart(part, tr, r.sr, total, Timbre.CHOIR, it) }
            tracks += MixTrack("nota", f, 1, r.zero + ((beats.first() - r.count.leadMs) * r.sr / 1000).toLong(), Bus.GUIDE, gain = 0.8f * prefs.guideVolume)
        }
        return tracks
    }

    /** Publica el estado ~30 veces por segundo y decide cuándo termina. */
    private suspend fun follow(r: Run) {
        // La cola: lo último que se oyó todavía tiene que cantarse, viajar por el Bluetooth y apagarse.
        val stopAt = r.until + (r.latencyMs + if (r.endFrame != null) 1000 else 600) * r.sr / 1000
        val seen = longArrayOf(Long.MIN_VALUE, Long.MIN_VALUE)
        val since = longArrayOf(0, 0)
        while (run === r && !r.closing.get()) {
            // Si el sistema de audio se cuelga nadie avisa: si el micrófono o la guía no avanzan por 4 s
            // se corta y se guarda lo que haya.
            val now = System.nanoTime()
            val progress = longArrayOf(r.rec?.framesRead ?: 0, r.rawPosition().toLong())
            for (i in 0..1) if (progress[i] != seen[i]) { seen[i] = progress[i]; since[i] = now }
            else if (now - since[i] > 4_000_000_000L) { interrupted(r, if (i == 0) TakeWarnings.MIC_FAILED else TakeWarnings.AUDIO_FAILED); return }
            // Un segundo sin micrófono ya es un hueco en la toma, aunque la canción termine antes de cortar.
            if (r.rec != null && now - since[0] > 1_000_000_000L) r.warnings += TakeWarnings.MIC_FAILED
            val pos = r.heardPosition()
            val counting = pos < r.startFrame && r.count.beatsMs.isNotEmpty()
            _state.update {
                it.copy(phase = if (r.rehearse) RecPhase.REHEARSING else if (counting) RecPhase.COUNT_IN else RecPhase.RECORDING, countdown = if (counting) r.count.remaining(pos * 1000.0 / r.sr) else 0,
                    positionFrames = pos, level = r.level, pitch = r.pitch)
            }
            if (!r.rehearse && !r.pendingUpdated && (r.rec?.framesRead ?: 0) > r.sr * 4L) {
                // Ya hay marcas de sobra: dejar la toma pendiente con su ubicación real.
                r.pendingUpdated = true
                val play = r.out?.clock?.line(); val rec = r.rec
                if (play != null && rec != null) {
                    val t = pendingTake(r, TakeSync.audioStartFrame(play, rec.line(), r.zero, 0), 0.0)
                    withContext(Dispatchers.IO) { runCatching { repo.writePending(songId, PendingTake(voiceId, t)) } }
                }
            }
            if (r.rawPosition() >= stopAt) { finish(r, tail = false); return }
            delay(33)
        }
    }

    private fun pendingTake(r: Run, audioStart: Long, videoStartMs: Double) = Take(
        id = r.id, number = 0, createdAt = System.currentTimeMillis(), audioStartFrame = audioStart, videoStartMs = videoStartMs, latencyMs = r.latencyMs,
        hasVideo = false, inFrame = trimIn(r), outFrame = trimOut(r), transpose = r.song.voice(voiceId)?.let { r.song.transposeOf(it) } ?: 0,
        route = r.route.label, warnings = listOf(TakeWarnings.NO_VIDEO),
    )

    private fun trimIn(r: Run) = r.startFrame.takeIf { it > 0 || r.endFrame != null }
    private fun trimOut(r: Run) = r.endFrame?.let { min(r.song.lengthFrames, it + r.sr * 2L / 5) }

    private fun onVideo(r: Run, e: VideoRecordEvent) {
        when (e) {
            is VideoRecordEvent.Start -> r.videoStarted.complete(true)
            is VideoRecordEvent.Status -> {
                // Cada aviso llega un poco tarde; el que da el arranque más temprano es el más fiel.
                val d = e.recordingStats.recordedDurationNanos
                if (d > 0) r.videoStartNanos = min(r.videoStartNanos, System.nanoTime() - d)
            }
            is VideoRecordEvent.Finalize -> {
                r.videoStarted.complete(false)
                r.videoDone.complete(e)
                if (run === r && !r.closing.get() && r.out != null) {
                    Log.w(TAG, "el video terminó solo: ${e.error}", e.cause)
                    interrupted(r, if (e.error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE) TakeWarnings.DISK_FULL else TakeWarnings.SHORT_VIDEO)
                }
            }
            else -> {}
        }
    }

    /** Algo externo cortó la toma: si ya se estaba cantando se guarda con el aviso; en la cuenta previa se cancela. */
    private fun interrupted(r: Run, warning: String) {
        if (run !== r || r.closing.get()) return
        if (_state.value.phase == RecPhase.RECORDING) {
            r.warnings += warning
            finish(r, tail = false)
        } else abort(r, when (warning) {
            TakeWarnings.ROUTE_CHANGED -> "Cambió la salida de audio. Volvé a empezar."
            TakeWarnings.HEADPHONES_UNPLUGGED -> "Se desconectaron los auriculares."
            TakeWarnings.FOCUS_LOST -> "Otra app tomó el audio. Volvé a empezar."
            TakeWarnings.DISK_FULL -> "Se llenó el almacenamiento del teléfono."
            TakeWarnings.MIC_FAILED -> "Falló el micrófono. ¿Lo está usando otra app?"
            TakeWarnings.SHORT_VIDEO -> "La cámara se detuvo. Volvé a intentar."
            else -> "Falló la salida de audio. Volvé a intentar."
        })
    }

    /** Posición de la canción que se está oyendo ahora (puede ser negativa/anterior a startFrame en la cuenta). */
    fun positionFrames(): Long = run?.heardPosition() ?: _state.value.positionFrames

    /** Termina y guarda. Durante la preparación o la cuenta previa, cancela (no hay nada que guardar). */
    fun stop() {
        val r = run ?: return
        if (_state.value.phase == RecPhase.RECORDING || _state.value.phase == RecPhase.REHEARSING) finish(r, tail = true) else discard()
    }

    /** Corta sin guardar. Si ya está guardando o guardada no hace nada (para eso está la papelera). */
    fun discard() { run?.let { abort(it, null) } }

    private fun abort(r: Run, message: String?) {
        if (!r.closing.compareAndSet(false, true)) return
        if (run === r) run = null
        r.out?.stop()
        r.guard.release()
        _state.update { it.copy(phase = if (message == null) RecPhase.IDLE else RecPhase.ERROR, error = message, countdown = 0, level = 0f, pitch = null, positionFrames = r.startFrame) }
        closing = App.scope.launch(NonCancellable) {
            // Puede estar abriendo el micrófono en este instante: esperar a que suelte antes de cerrarlo.
            r.job?.cancelAndJoin()
            r.out?.stop()
            r.recording?.stop()
            r.guard.release()
            withContext(Dispatchers.IO) { r.rec?.stop() }
            if (r.recording != null) withTimeoutOrNull(8000) { r.videoDone.await() }
            if (!r.rehearse) withContext(Dispatchers.IO) { repo.deleteTakeFiles(songId, r.id) }
        }
    }

    /** Cierra la vuelta de ensayo y cuenta cómo salió. No toca el disco. */
    private fun endLap(r: Run) {
        // El cálculo va antes de cerrar: necesita los relojes de la salida y del micrófono.
        val tuning = runCatching { lapTuning(r) }.onFailure { Log.w(TAG, "vuelta sin medir", it) }.getOrNull()
        run = null
        closing = App.scope.launch(NonCancellable) {
            r.job?.cancelAndJoin()
            r.out?.stop()
            withContext(Dispatchers.IO) { r.rec?.stop() }
        }
        // El foco se suelta con demora: si no, entre vuelta y vuelta vuelve a sonar la música de otra app.
        App.scope.launch(NonCancellable) { delay(3000); r.guard.release() }
        _state.update { it.copy(phase = RecPhase.IDLE, countdown = 0, level = 0f, pitch = null, positionFrames = r.startFrame, error = null, lap = Lap((it.lap?.number ?: 0) + 1, tuning)) }
    }

    private fun lapTuning(r: Run): Int? {
        // Al aire, el micrófono escucha la guía y se pondría un 100 a sí misma.
        if (!r.route.isHeadphones) return null
        val out = r.out ?: return null; val rec = r.rec ?: return null; val sr = r.sr
        val now = System.nanoTime()
        val play = out.clock.line() ?: StreamClock.Line(now, out.clock.live(now), sr / 1e9, 0)
        val take = pendingTake(r, TakeSync.audioStartFrame(play, rec.line(), r.zero, rec.framesRead), 0.0)
        val from = (r.startFrame * 1000 / sr).toInt(); val to = (min(r.until, r.heardPosition()) * 1000 / sr).toInt()
        val curve = curve(r, take, from, to)
        val part = r.song.voice(voiceId)?.let { r.song.partOf(it) } ?: return null
        return if (to - from < 1500 || !sung(curve)) null else Tuning.score(part, take.transpose, curve, from, to)
    }

    /** Lo cantado, en tiempos de la canción. */
    private fun curve(r: Run, take: Take, fromMs: Int, toMs: Int): List<Pair<Int, Float>> {
        val off = take.audioOffsetFrames(r.sr)
        return synchronized(r.curveFrame) { r.curveFrame.indices.map { ((off + r.curveFrame[it]) * 1000 / r.sr).toInt() to r.curveMidi[it] } }.filter { it.first in fromMs..toMs }
    }
    /** Sin voz no hay afinación que medir: un «0 %» sería mentira. */
    private fun sung(curve: List<Pair<Int, Float>>) = curve.count { it.second.isFinite() && it.second > 0f } >= 20

    private fun finish(r: Run, tail: Boolean) {
        if (!r.closing.compareAndSet(false, true)) return
        if (r.rehearse) { endLap(r); return }
        _state.update { it.copy(phase = RecPhase.SAVING, countdown = 0, level = 0f, pitch = null) }
        // De acá en más nada depende de la pantalla.
        App.scope.launch(NonCancellable) {
            val result = runCatching {
                if (tail) delay(r.latencyMs.coerceIn(0.0, 400.0).toLong())
                save(r)
            }
            result.exceptionOrNull()?.let { Log.e(TAG, "guardando", it) }
            runCatching { r.guard.release() }
            if (run === r) run = null
            _state.update { s ->
                result.fold(
                    { t -> if (t != null) s.copy(phase = RecPhase.SAVED, saved = t, error = null) else s.copy(phase = RecPhase.ERROR, error = "La toma quedó demasiado corta y no se guardó.") },
                    { e -> s.copy(phase = RecPhase.ERROR, error = "No se pudo guardar la toma: ${e.message ?: e}. La voz quedó en el teléfono y se recupera al volver a abrir la app.") },
                )
            }
        }
    }

    private suspend fun save(r: Run): Take? {
        val rec = checkNotNull(r.rec)
        val out = checkNotNull(r.out)
        val now = System.nanoTime()
        val coarse = StreamClock.Line(now, out.clock.live(now), r.sr / 1e9, 0)
        val frames = withContext(Dispatchers.IO) { rec.stop() }
        out.stop()
        r.recording?.stop()
        val finalized = if (r.recording != null) withTimeoutOrNull(12_000) { r.videoDone.await() } else null
        return withContext(Dispatchers.IO) {
            val sr = r.sr
            val vocalFrames = min(frames, r.vocal.length() / 2)
            if (!out.clock.hasTimestamps || !rec.clock.hasTimestamps) r.warnings += TakeWarnings.NO_TIMESTAMPS
            val play = out.clock.line() ?: coarse
            val recLine = rec.line()
            val audioStart = TakeSync.audioStartFrame(play, recLine, r.zero, vocalFrames)
            if (kotlin.math.abs(TakeSync.driftMs(play, recLine, vocalFrames, sr)) > 20) r.warnings += TakeWarnings.CLOCK_DRIFT

            var take = pendingTake(r, audioStart, 0.0).copy(vocalFrames = vocalFrames)
            val a = max(r.startFrame, take.audioOffsetFrames(sr))
            if (take.audioOffsetFrames(sr) + vocalFrames - a < sr / 2) { repo.deleteTakeFiles(songId, r.id); return@withContext null }

            val videoMs = if (r.recording != null) videoDurationMs(r.video) else 0
            val hasVideo = videoMs > 500
            r.warnings -= listOf(TakeWarnings.SHORT_VIDEO, TakeWarnings.NO_VIDEO).toSet()
            if (!hasVideo) { r.warnings += TakeWarnings.NO_VIDEO; r.video.delete() }
            else if (finalized == null || (finalized.hasError() && videoMs < vocalFrames * 1000 / sr - 1500)) r.warnings += TakeWarnings.SHORT_VIDEO
            val vNanos = if (r.videoStartNanos != Long.MAX_VALUE) r.videoStartNanos else recLine.nanosAt(0.0).toLong()

            val (peak, rms) = Levels.measure(r.vocal, sr)
            if (out.underruns > 0) r.warnings += TakeWarnings.UNDERRUN
            if (peak < SILENT_PEAK) r.warnings += TakeWarnings.SILENT
            if (r.clipped > 5) r.warnings += TakeWarnings.CLIPPED

            val curve = curve(r, take, (r.startFrame * 1000 / sr).toInt(), ((take.outFrame ?: r.song.lengthFrames) * 1000 / sr).toInt())
            runCatching { PitchCurve.write(PitchCurve.file(repo.takesDir(songId), r.id), curve) }
            val part = r.song.voice(voiceId)?.let { r.song.partOf(it) }
            val tuning = if (part == null || !sung(curve)) null else runCatching {
                Tuning.score(part, take.transpose, curve, (a * 1000 / sr).toInt(), (take.effectiveOut(sr, r.song.lengthFrames) * 1000 / sr).toInt())
            }.getOrNull()

            take = take.copy(
                videoStartMs = TakeSync.videoStartMs(play, r.zero, vNanos, sr), hasVideo = hasVideo, peak = peak, rms = rms, tuning = tuning,
                warnings = r.warnings.toList(),
            )
            Log.i(TAG, "toma ${r.id}: audioStart=$audioStart videoStart=${"%.1f".format(take.videoStartMs)} ms voz=$vocalFrames video=$videoMs ms marcas=${play.samples}/${recLine.samples} avisos=${take.warnings}")
            repo.addTake(songId, voiceId, take)
        }
    }

    /** Duración del video si el archivo se puede leer de verdad; 0 si está dañado. */
    private fun videoDurationMs(f: File): Long {
        if (!f.exists() || f.length() < 1000) return 0
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(f.absolutePath)
            val t = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: return 0
            ex.selectTrack(t)
            if (ex.sampleTime < 0) 0 else ex.getTrackFormat(t).getLong(MediaFormat.KEY_DURATION) / 1000
        } catch (e: Exception) { 0 } finally { ex.release() }
    }

    /** Suelta la cámara. Si se estaba grabando, la toma se guarda igual. */
    fun release() {
        if (released) return
        val r = run
        if (r?.rehearse == true) discard() else stop()
        released = true
        val p = provider
        // Solo lo propio: otra pantalla puede haber abierto ya la cámara para otra voz.
        val mine = listOfNotNull(preview, capture).toTypedArray()
        capture = null
        preview = null
        // Cerrar la cámara recién cuando el video terminó de escribirse.
        App.scope.launch {
            if (r?.recording != null) withTimeoutOrNull(12_000) { r.videoDone.await() }
            runCatching { p?.unbind(*mine) }
        }
        scope.cancel()
    }

    private companion object {
        const val TAG = "Grabacion"
        const val MIN_FREE = 300L * 1024 * 1024
        /** -40 dBFS: ni una voz suave queda por debajo. */
        const val SILENT_PEAK = .01f
    }
}
