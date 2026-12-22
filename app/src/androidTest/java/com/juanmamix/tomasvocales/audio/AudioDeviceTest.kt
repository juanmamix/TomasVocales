package com.juanmamix.tomasvocales.audio

import android.graphics.SurfaceTexture
import android.util.Log
import android.view.Surface
import androidx.camera.core.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.GuidePreset
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Voice
import com.juanmamix.tomasvocales.record.RecPhase
import com.juanmamix.tomasvocales.record.RecordingController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Lo que solo se puede probar en un equipo: códecs, AudioTrack/AudioRecord y CameraX. Corto a propósito. */
@RunWith(AndroidJUnit4::class)
class AudioDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private fun log(s: String) { Log.i("AudioDeviceTest", s) }
    private fun main(f: () -> Unit) = inst.runOnMainSync(f)
    private fun waitFor(ms: Long, what: String, c: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!c()) { if (System.currentTimeMillis() > end) throw AssertionError("no llegó: $what"); Thread.sleep(20) }
    }

    @Test fun importa() {
        val dst = File(ctx.cacheDir, "imp.pcm")
        for (n in listOf("a.wav", "a24.wav", "a.mp3", "a.m4a", "a.ogg", "a.flac")) {
            val src = File(ctx.cacheDir, n)
            try { inst.context.assets.open(n).use { i -> src.outputStream().use { i.copyTo(it) } } } catch (e: java.io.IOException) { log("sin $n"); continue }
            val rate = AudioImport.nativeRate(src)
            val t0 = System.nanoTime()
            val f = AudioImport.toPcm(src, dst, 48000)
            assertEquals(f * 4, dst.length())
            val s = readMonoPcm(dst); var up = 0
            for (i in 48000 until 96000) if (s[2 * i] < 0 && s[2 * i + 2] >= 0) up++
            log("$n nativa=$rate frames=$f (${f / 48.0} ms) tono=$up Hz en ${(System.nanoTime() - t0) / 1e6} ms")
            assertTrue("$n $up", abs(up - 440) <= 2)
            assertTrue("$n $f", f in 140_000..150_500)
        }
    }

    @Test fun transporte() {
        val f = File(ctx.cacheDir, "t.pcm"); val n = 48000 * 20
        PcmWriter(f).use { w -> w.write(FloatArray(n) { (0.1 * sin(2 * PI * 440 * it / 48000)).toFloat() }, n) }
        val t = Transports.create(ctx, 48000, n.toLong(), listOf(MixTrack("src:a", f, 1, 0, Bus.GUIDE)))
        t.seek(48000); assertEquals(48000L, t.positionFrames())
        t.play()
        waitFor(8000, "avance") { t.positionFrames() > 60000 }
        var last = 0L; val t0 = System.nanoTime(); val p0 = t.positionFrames()
        repeat(100) { val p = t.positionFrames(); assertTrue(p >= last); last = p; Thread.sleep(10) }
        log("velocidad ${(t.positionFrames() - p0) / ((System.nanoTime() - t0) / 1e9)} frames/s")
        t.pause(); val p = t.positionFrames(); Thread.sleep(150); assertEquals(p, t.positionFrames())
        t.setLoop(480000, 504000); t.play()
        waitFor(8000, "bucle") { t.positionFrames() > 490000 }
        repeat(60) { val q = t.positionFrames(); assertTrue("$q", q in 480000..504000); Thread.sleep(20) }
        t.setLoop(null, null); t.seek(n - 24000L)
        waitFor(8000, "fin") { !t.state.value.playing }
        assertEquals(n.toLong(), t.positionFrames())
        t.release()
    }

    private class Owner : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }

    @Test fun graba_un_fragmento() {
        val sr = 48000
        val notes = listOf(60, 62, 64, 65, 67, 65, 64, 62).mapIndexed { i, m -> Note(i * 1000, i * 1000 + 1000, m, lyric = "la") }
        val song = App.repo.create(Song(SongRepository.newId("s"), title = "prueba", sampleRate = sr, lengthFrames = sr * 8L, createdAt = 0,
            score = Score(listOf(Part("p", "S", notes)), (0..16).map { Beat(it * 500, it % 4 == 0) }, 8000), voices = listOf(Voice("v", "Soprano", "S", 0, "p"))))
        val ex = Executors.newSingleThreadExecutor()
        lateinit var owner: Owner; lateinit var c: RecordingController
        main {
            owner = Owner(); owner.lifecycle.currentState = Lifecycle.State.RESUMED
            c = RecordingController(ctx, App.repo, song.id, "v")
            c.bindCamera(owner, Preview.SurfaceProvider { req ->
                val st = SurfaceTexture(false).apply { setDefaultBufferSize(req.resolution.width, req.resolution.height) }
                val s = Surface(st); req.provideSurface(s, ex) { s.release(); st.release() }
            })
        }
        waitFor(60_000, "cámara: ${c.state.value}") { c.state.value.cameraReady }
        main { c.start(sr * 2L, GuidePreset.MY_LINE, 4, metronome = true, endFrame = sr * 4L) }
        val seen = LinkedHashSet<String>()
        waitFor(240_000, "guardado") { c.state.value.let { seen += "${it.phase}/${it.countdown}"; it.phase == RecPhase.SAVED || it.phase == RecPhase.ERROR } }
        log("fases $seen error=${c.state.value.error}")
        val t = c.state.value.saved
        assertNotNull(c.state.value.error, t); t!!
        log("toma $t")
        assertEquals(sr * 2L, t.inFrame); assertEquals(sr * 4L + sr * 2 / 5, t.outFrame)
        assertEquals(t.vocalFrames * 2, App.repo.takeVocal(song.id, t.id).length())
        assertTrue("COUNT_IN/4" in seen && "COUNT_IN/1" in seen)
        // La voz tiene que cubrir el fragmento entero más la cola.
        assertTrue(t.audioOffsetFrames(sr) < sr * 2L && t.audioOffsetFrames(sr) + t.vocalFrames >= t.outFrame!!)
        assertTrue(!App.repo.pendingFile(song.id, t.id).exists())
        assertTrue(App.repo.get(song.id)!!.voice("v")!!.finalTakeId == t.id)
        // Segunda toma, detenida a mano y soltando la pantalla enseguida: se guarda igual.
        main { c.start(0, GuidePreset.MY_LINE, 0, metronome = false) }
        waitFor(120_000, "segunda") { c.state.value.phase == RecPhase.RECORDING && c.state.value.positionFrames > sr }
        main { c.release(); owner.lifecycle.currentState = Lifecycle.State.DESTROYED }
        waitFor(120_000, "segunda guardada") { App.repo.get(song.id)!!.voice("v")!!.takes.size == 2 }
        log("segunda ${App.repo.get(song.id)!!.voice("v")!!.takes.last()}")
        App.repo.deleteSong(song.id)
    }
}
