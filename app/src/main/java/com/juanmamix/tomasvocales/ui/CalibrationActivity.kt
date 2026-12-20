package com.juanmamix.tomasvocales.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.slider.Slider
import com.juanmamix.tomasvocales.R
import com.juanmamix.tomasvocales.audio.ClapDetector
import com.juanmamix.tomasvocales.audio.ClickTrackSource
import com.juanmamix.tomasvocales.audio.Headphones
import com.juanmamix.tomasvocales.audio.LatencyEstimator
import com.juanmamix.tomasvocales.audio.PcmPlayer
import com.juanmamix.tomasvocales.audio.VocalRecorder
import com.juanmamix.tomasvocales.audio.readMonoPcm
import com.juanmamix.tomasvocales.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Prueba de aplauso: suena una pista de clicks por los auriculares, se aplaude con cada click
 * y se mide la diferencia entre el click y el aplauso tal como queda grabado.
 */
class CalibrationActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var state: TextView
    private lateinit var result: TextView
    private lateinit var start: Button
    private lateinit var meter: LevelMeterView
    private lateinit var latencyLabel: TextView
    private lateinit var latencySlider: Slider
    private lateinit var cameraLabel: TextView
    private lateinit var cameraSlider: Slider
    private val ui = Handler(Looper.getMainLooper())
    private var player: PcmPlayer? = null
    private var recorder: VocalRecorder? = null
    private var clicks: ClickTrackSource? = null
    private val sampleRate = 48000

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) runTest() else Toast.makeText(this, "Hace falta el permiso de micrófono", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_calibration)
        prefs = Prefs(this)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        toolbar.setNavigationIcon(R.drawable.ic_back)
        toolbar.setNavigationOnClickListener { finish() }
        state = findViewById(R.id.state)
        result = findViewById(R.id.result)
        start = findViewById(R.id.start)
        meter = findViewById(R.id.meter)
        latencyLabel = findViewById(R.id.latencyLabel)
        latencySlider = findViewById(R.id.latencySlider)
        cameraLabel = findViewById(R.id.cameraLabel)
        cameraSlider = findViewById(R.id.cameraSlider)

        setLatencySlider(prefs.latencyMs)
        cameraSlider.value = prefs.cameraDelayMs.toFloat().coerceIn(cameraSlider.valueFrom, cameraSlider.valueTo)
            .let { (it / 10).roundToInt() * 10f }
        updateLabels()
        latencySlider.addOnChangeListener { _, v, fromUser ->
            if (fromUser) { prefs.latencyMs = v.toDouble(); prefs.latencyCalibrated = true }
            updateLabels()
        }
        cameraSlider.addOnChangeListener { _, v, fromUser ->
            if (fromUser) prefs.cameraDelayMs = v.toDouble()
            updateLabels()
        }

        start.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) runTest()
            else micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
        if (!Headphones.connected(this)) state.text = "Conectá los auriculares"
    }

    private fun setLatencySlider(ms: Double) {
        latencySlider.value = ms.roundToInt().toFloat().coerceIn(latencySlider.valueFrom, latencySlider.valueTo)
    }

    private fun updateLabels() {
        latencyLabel.text = "Latencia: ${latencySlider.value.roundToInt()} ms" + if (prefs.latencyCalibrated) "" else " (sin calibrar)"
        cameraLabel.text = "Retardo de cámara: ${cameraSlider.value.roundToInt()} ms"
    }

    private fun runTest() {
        if (player != null) return
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        start.isEnabled = false
        result.text = ""
        val file = File(cacheDir, "calibracion.pcm")
        val ct = ClickTrackSource(sampleRate)
        clicks = ct
        try {
            val rec = VocalRecorder(this, sampleRate, file)
            rec.listeners.add(VocalRecorder.PcmListener { s, n ->
                val p = LevelMeterView.peakOf(s, n)
                ui.post { meter.setPeak(p) }
            })
            rec.start()
            recorder = rec
            val pl = PcmPlayer(ct)
            pl.onEnd = { ui.post { finishTest(file) } }
            player = pl
            pl.start()
            ui.post(ticker)
        } catch (e: Exception) {
            state.text = "Error: ${e.message}"
            cleanup()
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            val pl = player ?: return
            val ct = clicks ?: return
            val frame = pl.frameAt(System.nanoTime())
            val idx = ct.clickFrames.indexOfLast { it <= frame }
            state.text = when {
                idx < 0 -> "Escuchá…"
                idx < ct.countIn -> "${ct.countIn - idx}…"
                idx < ct.countIn + ct.claps -> "👏 ${idx - ct.countIn + 1} / ${ct.claps}"
                else -> "…"
            }
            ui.postDelayed(this, 30)
        }
    }

    private fun finishTest(file: File) {
        ui.removeCallbacks(ticker)
        val pl = player ?: return
        val rec = recorder ?: return
        val ct = clicks ?: return
        rec.stop()
        state.text = "Analizando…"
        lifecycleScope.launch {
            val est = withContext(Dispatchers.Default) {
                val pcm = readMonoPcm(file)
                val onsets = ClapDetector.detect(pcm, sampleRate)
                LatencyEstimator.estimate(onsets, ct, rec, pl)
            }
            file.delete()
            cleanup()
            if (est == null) {
                state.text = "No se escucharon bien los aplausos"
                result.text = "Probá de nuevo aplaudiendo más fuerte y cerca del micrófono, en un lugar silencioso."
            } else {
                prefs.latencyMs = est.latencyMs
                prefs.latencyCalibrated = true
                setLatencySlider(est.latencyMs)
                updateLabels()
                state.text = "✓ ${est.latencyMs.roundToInt()} ms"
                result.text = "Se detectaron ${est.samplesMs.size} aplausos. Variación ±${est.spreadMs.roundToInt()} ms." +
                    (if (est.spreadMs > 30) "\nLa variación es alta: conviene repetir la prueba." else "") +
                    "\nValores: " + est.samplesMs.joinToString(", ") { it.roundToInt().toString() }
            }
        }
    }

    private fun cleanup() {
        player?.stop(); player = null
        recorder?.stop(); recorder = null
        clicks = null
        start.isEnabled = true
        start.text = "Repetir prueba"
        meter.setPeak(0f)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onStop() {
        super.onStop()
        if (player != null) {
            ui.removeCallbacks(ticker)
            cleanup()
            state.text = "Prueba interrumpida"
        }
    }
}
