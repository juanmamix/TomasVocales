package com.juanmamix.tomasvocales.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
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
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.juanmamix.tomasvocales.R
import com.juanmamix.tomasvocales.audio.Headphones
import com.juanmamix.tomasvocales.audio.PcmFileSource
import com.juanmamix.tomasvocales.audio.PcmPlayer
import com.juanmamix.tomasvocales.audio.VocalRecorder
import com.juanmamix.tomasvocales.data.Prefs
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Take
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/**
 * Graba una toma: suena la guía por los auriculares mientras se graban la cámara frontal
 * (video sin audio, con CameraX) y el micrófono (AudioRecord, aparte, para tener
 * marcas de tiempo precisas). Al terminar se calcula dónde cae la toma respecto de la guía.
 */
class RecordActivity : AppCompatActivity() {

    private enum class State { IDLE, STARTING, RECORDING, STOPPING }

    private lateinit var repo: SongRepository
    private lateinit var prefs: Prefs
    private lateinit var song: Song
    private var replaceId: String? = null

    private lateinit var previewView: PreviewView
    private lateinit var recButton: FloatingActionButton
    private lateinit var status: TextView
    private lateinit var timeText: TextView
    private lateinit var takeLabel: TextView
    private lateinit var recDot: View
    private lateinit var progress: LinearProgressIndicator
    private lateinit var meter: LevelMeterView

    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var player: PcmPlayer? = null
    private var recorder: VocalRecorder? = null
    private var state = State.IDLE
    private var takeId = ""
    private var videoStartNanos = Long.MAX_VALUE
    private var discard = false
    private val ui = Handler(Looper.getMainLooper())

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) startCamera()
        else {
            Toast.makeText(this, "Hacen falta los permisos de cámara y micrófono", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_record)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        repo = SongRepository(this)
        prefs = Prefs(this)
        val id = intent.getStringExtra(EXTRA_SONG) ?: return finish()
        song = runCatching { repo.load(id) }.getOrElse { return finish() }
        replaceId = intent.getStringExtra(EXTRA_REPLACE)

        previewView = findViewById(R.id.preview)
        recButton = findViewById(R.id.recButton)
        status = findViewById(R.id.status)
        timeText = findViewById(R.id.time)
        takeLabel = findViewById(R.id.takeLabel)
        recDot = findViewById(R.id.recDot)
        progress = findViewById(R.id.progress)
        meter = findViewById(R.id.meter)

        findViewById<TextView>(R.id.songName).text = song.name
        val replacing = song.takes.firstOrNull { it.id == replaceId }
        takeLabel.text = if (replacing != null) "Regrabando toma ${replacing.number}" else "Toma ${song.nextTakeNumber()}"
        timeText.text = "0:00 / ${formatMs(song.durationMs)}"
        updateIdleStatus()

        recButton.setOnClickListener {
            when (state) {
                State.IDLE -> checkHeadphonesAndStart()
                State.RECORDING -> stopTake(discard = false)
                else -> {}
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (state == State.RECORDING || state == State.STARTING) confirmDiscard() else finish()
            }
        })

        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (needed.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) startCamera()
        else permissions.launch(needed)
    }

    private fun updateIdleStatus() {
        status.text = buildString {
            if (!Headphones.connected(this@RecordActivity)) append("⚠️ No detecto auriculares. ")
            if (!prefs.latencyCalibrated) append("Latencia sin calibrar. ")
            append("Tocá el botón para empezar: la guía arranca desde el principio.")
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val rec = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
                .build()
            val vc = VideoCapture.Builder(rec)
                .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
                .build()
            val selector = if (provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) CameraSelector.DEFAULT_FRONT_CAMERA
            else CameraSelector.DEFAULT_BACK_CAMERA
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, selector, preview, vc)
                videoCapture = vc
            } catch (e: Exception) {
                Toast.makeText(this, "No se pudo abrir la cámara: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun checkHeadphonesAndStart() {
        if (Headphones.connected(this)) { startTake(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle("Sin auriculares")
            .setMessage("La guía va a sonar por el parlante y se va a colar en el micrófono. ¿Grabar igual?")
            .setPositiveButton("Grabar igual") { _, _ -> startTake() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun startTake() {
        val vc = videoCapture ?: run {
            Toast.makeText(this, "La cámara todavía no está lista", Toast.LENGTH_SHORT).show(); return
        }
        state = State.STARTING
        discard = false
        takeId = repo.newTakeId()
        videoStartNanos = Long.MAX_VALUE
        status.text = "Preparando…"
        recButton.isEnabled = false
        val videoFile = repo.takeVideo(song, takeId)
        recording = vc.output
            .prepareRecording(this, FileOutputOptions.Builder(videoFile).build())
            .start(ContextCompat.getMainExecutor(this)) { e -> onVideoEvent(e) }
    }

    private fun onVideoEvent(e: VideoRecordEvent) {
        when (e) {
            is VideoRecordEvent.Start -> if (state == State.STARTING) startAudio()
            is VideoRecordEvent.Status -> {
                val d = e.recordingStats.recordedDurationNanos
                if (d > 0) videoStartNanos = minOf(videoStartNanos, System.nanoTime() - d)
            }
            is VideoRecordEvent.Finalize -> onVideoFinalized(e)
            else -> {}
        }
    }

    private fun startAudio() {
        try {
            val rec = VocalRecorder(this, song.sampleRate, repo.takeVocal(song, takeId))
            rec.listeners.add(VocalRecorder.PcmListener { s, n ->
                val p = LevelMeterView.peakOf(s, n)
                ui.post { meter.setPeak(p) }
            })
            rec.start()
            recorder = rec
            val pl = PcmPlayer(PcmFileSource(repo.guidePcm(song), song.sampleRate))
            pl.onEnd = { ui.post { if (state == State.RECORDING) stopTake(discard = false) } }
            player = pl
            pl.start()
        } catch (e: Exception) {
            Toast.makeText(this, "No se pudo grabar audio: ${e.message}", Toast.LENGTH_LONG).show()
            stopTake(discard = true)
            return
        }
        state = State.RECORDING
        recButton.isEnabled = true
        recButton.setImageResource(R.drawable.ic_stop)
        recDot.visibility = View.VISIBLE
        status.text = "Grabando. Tocá ■ para terminar (o esperá a que termine la guía)."
        ui.post(ticker)
    }

    private val ticker = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (state != State.RECORDING) return
            val pos = p.positionMs()
            timeText.text = "${formatMs(pos)} / ${formatMs(song.durationMs)}"
            progress.setProgressCompat((pos * 1000 / song.durationMs.coerceAtLeast(1)).toInt().coerceIn(0, 1000), false)
            recDot.alpha = if ((pos / 500) % 2 == 0L) 1f else 0.3f
            ui.postDelayed(this, 100)
        }
    }

    private var pendingTake: Take? = null

    private fun stopTake(discard: Boolean) {
        if (state == State.STOPPING || state == State.IDLE) return
        this.discard = discard
        state = State.STOPPING
        ui.removeCallbacks(ticker)
        recButton.isEnabled = false
        status.text = "Guardando…"
        val pl = player
        val rec = recorder
        // Calcular la ubicación de la toma antes de cortar (los relojes ya están registrados).
        if (!discard && pl != null && rec != null) {
            val sr = song.sampleRate
            val audioStart = pl.frameAt(rec.captureNanos(0).roundToLong()).roundToLong()
            val vStartNanos = if (videoStartNanos != Long.MAX_VALUE) videoStartNanos else rec.captureNanos(0).roundToLong()
            val videoStartMs = pl.frameAt(vStartNanos) * 1000.0 / sr
            pendingTake = Take(
                id = takeId,
                number = song.nextTakeNumber(),
                createdAt = System.currentTimeMillis(),
                audioStartFrame = audioStart,
                videoStartMs = videoStartMs,
                latencyMs = prefs.latencyMs,
            )
        }
        pl?.stop()
        val frames = rec?.stop() ?: 0L
        pendingTake?.vocalFrames = frames
        player = null
        recorder = null
        if (frames < song.sampleRate) this.discard = true // menos de 1 s: no vale la pena guardarla
        val r = recording
        recording = null
        if (r != null) r.stop() else onVideoFinalized(null)
    }

    private fun onVideoFinalized(e: VideoRecordEvent.Finalize?) {
        val failed = e != null && e.hasError() && e.error != VideoRecordEvent.Finalize.ERROR_NONE &&
            !repo.takeVideo(song, takeId).let { it.exists() && it.length() > 0 }
        val take = pendingTake
        pendingTake = null
        if (discard || failed || take == null) {
            repo.takeVideo(song, takeId).delete()
            repo.takeVocal(song, takeId).delete()
            if (failed && !discard) Toast.makeText(this, "Falló la grabación de video", Toast.LENGTH_LONG).show()
            resetIdle()
            if (isFinishing.not() && finishAfterStop) finish()
            return
        }
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val fresh = repo.load(song.id) // por si cambió algo mientras grabábamos
                repo.addTake(fresh, take, replaceId)
                song = fresh
            }
            Toast.makeText(this@RecordActivity, "Toma ${take.number} guardada", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private var finishAfterStop = false

    private fun resetIdle() {
        state = State.IDLE
        recButton.isEnabled = true
        recButton.setImageResource(R.drawable.ic_mic)
        recDot.visibility = View.GONE
        progress.setProgressCompat(0, false)
        meter.setPeak(0f)
        timeText.text = "0:00 / ${formatMs(song.durationMs)}"
        updateIdleStatus()
    }

    private fun confirmDiscard() {
        MaterialAlertDialogBuilder(this)
            .setTitle("¿Descartar esta toma?")
            .setPositiveButton("Descartar") { _, _ ->
                finishAfterStop = true
                stopTake(discard = true)
            }
            .setNeutralButton("Guardar") { _, _ -> stopTake(discard = false) }
            .setNegativeButton("Seguir grabando", null)
            .show()
    }

    override fun onStop() {
        super.onStop()
        // Si la app pasa a segundo plano mientras graba, se guarda lo grabado hasta ahí.
        if (state == State.RECORDING) stopTake(discard = false)
        else if (state == State.STARTING) stopTake(discard = true)
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        player?.stop()
        recorder?.stop()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SONG = "song"
        const val EXTRA_REPLACE = "replace"
    }
}
