package com.juanmamix.tomasvocales.record

import android.Manifest
import android.app.Application
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.audio.SR
import com.juanmamix.tomasvocales.audio.toShort
import com.juanmamix.tomasvocales.data.Beat
import com.juanmamix.tomasvocales.data.GuidePreset
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.data.Part
import com.juanmamix.tomasvocales.data.Score
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.Voice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin

/** El recorrido completo sin cámara, con micrófono y salida simulados. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
class RecordingFlowTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    @Volatile private var dead = false
    @Volatile private var hung = false

    /** Micrófono falso en tiempo real que canta un La3. */
    // Una sola fuente por toma: el proveedor se consulta en cada lectura y reiniciaría la fase.
    private fun mic() = ShadowAudioRecord.setSource(
        object : ShadowAudioRecord.AudioRecordSource {
            val pos = AtomicLong(); val t0 by lazy { System.nanoTime() }
            override fun readInShortArray(d: ShortArray, off: Int, n: Int, blocking: Boolean): Int {
                while (hung) Thread.sleep(5)
                if (dead) return AudioRecord.ERROR_DEAD_OBJECT
                while ((System.nanoTime() - t0) * SR / 1e9 < pos.get() + n) Thread.sleep(1)
                for (i in 0 until n) d[off + i] = toShort((0.2 * sin(2 * PI * 220 * (pos.get() + i) / SR)).toFloat())
                pos.addAndGet(n.toLong()); return n
            }
        }
    )
    /** El AudioTrack simulado acepta todo al instante; el de verdad va al ritmo de la música. */
    private val pace = object : ShadowAudioTrack.OnAudioDataWrittenListener {
        private var t0 = 0L; private var n = 0L; private var who: ShadowAudioTrack? = null
        override fun onAudioDataWritten(s: ShadowAudioTrack, d: ByteArray, f: AudioFormat) {
            if (who !== s) { who = s; t0 = System.nanoTime(); n = 0 }
            n += d.size / 4
            while ((System.nanoTime() - t0) * SR / 1e9 < n) Thread.sleep(1)
        }
    }
    @Before fun setUp() { ShadowLog.stream = System.out; ShadowAudioTrack.addAudioDataListener(pace) }
    @After fun tearDown() = ShadowAudioTrack.removeAudioDataListener(pace)
    private fun song(): Song = App.repo.create(Song("s${System.nanoTime()}", title = "x", lengthFrames = SR * 4L, createdAt = 0,
        score = Score(listOf(Part("p", "S", listOf(Note(0, 4000, 57, lyric = "la")))), (0..8).map { Beat(it * 500, it % 4 == 0) }, 4000), voices = listOf(Voice("v", "S", "S", 0, "p"))))
    private fun controller(s: Song) = RecordingController(app, App.repo, s.id, "v").also { c ->
        RecordingController::class.java.getDeclaredField("cameraFailed").apply { isAccessible = true }.setBoolean(c, true)
    }
    private fun pump(ms: Long, what: String, c: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!c()) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10)); Thread.sleep(5); if (System.currentTimeMillis() > end) throw AssertionError("no llegó: $what") }
    }

    @Test fun `fragmento sin camara - se guarda solo, recortado y con avisos`() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO); mic()
        val s = song(); val c = controller(s); val seen = LinkedHashSet<RecPhase>()
        c.start(SR.toLong(), GuidePreset.MY_LINE, 2, metronome = true, endFrame = SR * 2L)
        pump(30000, "guardada ${c.state.value}") { seen += c.state.value.phase; c.state.value.phase.let { it == RecPhase.SAVED || it == RecPhase.ERROR } }
        val t = c.state.value.saved
        println("fases $seen error ${c.state.value.error}\ntoma $t")
        assertNotNull(c.state.value.error, t); t!!
        assertEquals(SR.toLong(), t.inFrame); assertEquals(SR * 2L + SR * 2 / 5, t.outFrame)
        assertFalse(t.hasVideo); assertTrue(TakeWarnings.NO_VIDEO in t.warnings); assertTrue(TakeWarnings.NO_HEADPHONES in t.warnings)
        assertEquals(0.2f, t.peak, 0.01f); assertEquals(0.141f, t.rms, 0.01f)
        assertEquals(t.id, App.repo.get(s.id)!!.voice("v")!!.finalTakeId)
        assertFalse(App.repo.pendingFile(s.id, t.id).exists())
        val curve = PitchCurve.read(PitchCurve.file(App.repo.takesDir(s.id), t.id))
        println("curva ${curve.size} puntos, ${curve.firstOrNull()} .. ${curve.lastOrNull()}")
        assertTrue(curve.size > 20 && curve.all { kotlin.math.abs(it.second - 57f) < 0.05f && it.first in 1000..2400 })
    }

    @Test fun `el microfono muere en plena toma y la pantalla ya no esta - igual se guarda`() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO); mic()
        val s = song(); val c = controller(s)
        c.start(0, GuidePreset.MY_LINE, 0, metronome = false)
        var pend = false
        val t0 = System.currentTimeMillis()
        pump(30000, "grabando") { pend = pend || App.repo.takesDir(s.id).list()!!.any { it.endsWith(".pending.json") }; c.state.value.phase == RecPhase.RECORDING && System.currentTimeMillis() - t0 > 2500 || c.state.value.phase == RecPhase.SAVED }
        assertTrue(pend)
        dead = true
        c.release()
        pump(20000, "guardada") { App.repo.get(s.id)!!.voice("v")!!.takes.isNotEmpty() }
        println("con falla: ${App.repo.get(s.id)!!.voice("v")!!.takes}")
    }

    private fun recordThen(what: String, fail: () -> Unit) {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO); mic()
        val s = song(); val c = controller(s)
        c.start(0, GuidePreset.MY_LINE, 0, metronome = false)
        val t0 = System.currentTimeMillis()
        pump(30000, "grabando") { c.state.value.phase == RecPhase.RECORDING && System.currentTimeMillis() - t0 > 1500 }
        fail()
        pump(20000, "guardada tras $what") { c.state.value.phase.let { it == RecPhase.SAVED || it == RecPhase.ERROR } }
        hung = false
        val t = c.state.value.saved
        println("$what: ${c.state.value.error} ${t?.vocalFrames} ${t?.warnings}")
        assertNotNull(c.state.value.error, t)
        assertTrue(TakeWarnings.MIC_FAILED in t!!.warnings); assertTrue(t.vocalFrames > SR / 2)
    }
    @Test fun `el microfono da error - se guarda lo cantado con aviso`() = recordThen("error") { dead = true }
    @Test fun `el microfono se cuelga sin avisar - se corta y se guarda`() = recordThen("cuelgue") { hung = true }

    @Test fun `sin permiso, sin espacio de fragmento y descartar en la cuenta`() {
        val s = song(); val c = controller(s)
        c.start(0, GuidePreset.MY_LINE, 4, false)
        assertEquals(RecPhase.ERROR, c.state.value.phase); assertTrue(c.state.value.error!!.contains("micrófono"))
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO); mic()
        c.start(1000, GuidePreset.MY_LINE, 4, false, endFrame = 2000); assertEquals(RecPhase.ERROR, c.state.value.phase)
        c.start(0, GuidePreset.MY_LINE, 4, false); assertEquals(RecPhase.PREPARING, c.state.value.phase)
        c.stop(); assertEquals(RecPhase.IDLE, c.state.value.phase)
        pump(10000, "limpio") { App.repo.takesDir(s.id).list()!!.isEmpty() }
        assertTrue(App.repo.get(s.id)!!.voice("v")!!.takes.isEmpty())
    }

    private fun auriculares() {
        val d = org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder().setType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES).build()
        shadowOf(app.getSystemService(android.media.AudioManager::class.java)).setOutputDevices(listOf(d))
    }

    @Test fun `ensayo con auriculares - mide la vuelta y no deja rastro en el disco`() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO); mic(); auriculares()
        val s = song(); val c = controller(s); val seen = LinkedHashSet<RecPhase>(); var oyo = false
        c.rehearse(0, GuidePreset.MY_LINE, 0, metronome = false, endFrame = SR * 3L)
        pump(30000, "vuelta ${c.state.value}") { val st = c.state.value; seen += st.phase; if (st.phase == RecPhase.REHEARSING && st.pitch != null) oyo = true; st.lap != null || st.phase == RecPhase.ERROR }
        println("fases $seen vuelta ${c.state.value.lap} error ${c.state.value.error}")
        assertEquals(1, c.state.value.lap?.number); assertEquals(RecPhase.IDLE, c.state.value.phase); assertTrue(oyo)
        assertTrue("canta justo la nota: ${c.state.value.lap}", c.state.value.lap!!.tuning!! >= 90)
        assertFalse(RecPhase.RECORDING in seen || RecPhase.SAVING in seen)
        assertTrue(App.repo.get(s.id)!!.voice("v")!!.takes.isEmpty()); assertTrue(App.repo.takesDir(s.id).list()!!.isEmpty())
    }

    @Test fun `del ensayo a la toma sin parar antes, y otra vuelta despues`() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO); mic()
        val s = song(); val c = controller(s)
        c.rehearse(0, GuidePreset.MY_LINE, 0, metronome = false)
        pump(20000, "ensayando") { c.state.value.phase == RecPhase.REHEARSING && c.state.value.level > .1f }
        c.discard(); assertEquals(RecPhase.IDLE, c.state.value.phase)
        c.start(0, GuidePreset.MY_LINE, 0, metronome = false, endFrame = SR * 2L)
        pump(30000, "guardada ${c.state.value}") { c.state.value.phase.let { it == RecPhase.SAVED || it == RecPhase.ERROR } }
        assertNotNull(c.state.value.error, c.state.value.saved)
        c.rehearse(0, GuidePreset.MY_LINE, 0, metronome = false)
        pump(20000, "ensayando de nuevo") { c.state.value.phase == RecPhase.REHEARSING && c.state.value.level > .1f }
        c.stop()
        // Por el parlante el micrófono escucha la guía: no se inventa un puntaje.
        assertNotNull(c.state.value.lap); assertEquals(null, c.state.value.lap!!.tuning)
        c.release(); assertEquals(1, App.repo.get(s.id)!!.voice("v")!!.takes.size)
    }
}
