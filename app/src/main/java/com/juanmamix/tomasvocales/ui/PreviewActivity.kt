package com.juanmamix.tomasvocales.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.juanmamix.tomasvocales.R
import com.juanmamix.tomasvocales.audio.PcmPlayer
import com.juanmamix.tomasvocales.audio.SongMix
import com.juanmamix.tomasvocales.data.Prefs
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Take
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Reproduce una toma (video + voz sobre la guía) o, sin toma, la mezcla de todas.
 * Es una vista previa: el video se sincroniza aproximadamente; el export es el exacto.
 */
class PreviewActivity : AppCompatActivity() {

    private lateinit var repo: SongRepository
    private lateinit var song: Song
    private var take: Take? = null
    private lateinit var video: VideoView
    private lateinit var label: TextView
    private lateinit var time: TextView
    private lateinit var progress: LinearProgressIndicator
    private var player: PcmPlayer? = null
    private var videoOffsetMs = 0.0
    private var videoStarted = false
    private var videoReady = false
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_preview)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        repo = SongRepository(this)
        val id = intent.getStringExtra(EXTRA_SONG) ?: return finish()
        song = runCatching { repo.load(id) }.getOrElse { return finish() }
        take = intent.getStringExtra(EXTRA_TAKE)?.let { t -> song.takes.firstOrNull { it.id == t } }

        video = findViewById(R.id.video)
        label = findViewById(R.id.label)
        time = findViewById(R.id.time)
        progress = findViewById(R.id.progress)
        findViewById<View>(android.R.id.content).setOnClickListener { finish() }

        val t = take
        label.text = if (t != null) "${song.name} · Toma ${t.number}" else "${song.name} · todas las tomas"
        time.text = "Preparando…"
        if (t != null) {
            videoOffsetMs = t.videoOffsetMs(Prefs(this).cameraDelayMs)
            video.setVideoPath(repo.takeVideo(song, t.id).absolutePath)
            video.setOnPreparedListener { mp -> mp.setVolume(0f, 0f); videoReady = true }
        } else {
            video.visibility = View.GONE
        }

        lifecycleScope.launch {
            val takes = if (t != null) listOf(t) else song.takes
            val source = withContext(Dispatchers.IO) {
                val voices = SongMix.voices(repo, song, takes)
                SongMix.source(repo, song, voices)
            }
            if (isFinishing) { source.close(); return@launch }
            val pl = PcmPlayer(source)
            pl.onEnd = { ui.post { finish() } }
            player = pl
            pl.start()
            ui.post(ticker)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            val pl = player ?: return
            val pos = pl.positionMs()
            time.text = "${formatMs(pos)} / ${formatMs(song.durationMs)}   (tocá para salir)"
            progress.setProgressCompat((pos * 1000 / song.durationMs.coerceAtLeast(1)).toInt().coerceIn(0, 1000), false)
            if (take != null && videoReady && !videoStarted) {
                val target = pos - videoOffsetMs
                if (target >= 0) {
                    video.seekTo(target.toInt())
                    video.start()
                    videoStarted = true
                }
            }
            ui.postDelayed(this, 30)
        }
    }

    override fun onStop() {
        super.onStop()
        finish()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        player?.stop()
        player = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SONG = "song"
        const val EXTRA_TAKE = "take"
    }
}
