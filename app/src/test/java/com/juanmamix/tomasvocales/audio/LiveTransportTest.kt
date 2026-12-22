package com.juanmamix.tomasvocales.audio

import android.app.Application
import android.media.AudioFormat
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioTrack
import java.io.File

/** Transporte en vivo con una salida simulada que consume a tiempo real y, a pedido, se traba. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LiveTransportTest {
    @Volatile private var stallMs = 0L
    private val pace = object : ShadowAudioTrack.OnAudioDataWrittenListener {
        private var t0 = 0L; private var n = 0L; private var who: ShadowAudioTrack? = null
        override fun onAudioDataWritten(s: ShadowAudioTrack, d: ByteArray, f: AudioFormat) {
            if (who !== s) { who = s; t0 = System.nanoTime(); n = 0 }
            n += d.size / 4
            while ((System.nanoTime() - t0) * SR / 1e9 < n) Thread.sleep(1)
            if (stallMs > 0) Thread.sleep(stallMs)
        }
    }
    @Before fun setUp() = ShadowAudioTrack.addAudioDataListener(pace)
    @After fun tearDown() = ShadowAudioTrack.removeAudioDataListener(pace)

    private fun waitFor(ms: Long, what: String, c: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!c()) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(3); if (System.currentTimeMillis() > end) throw AssertionError("no llegó: $what") }
    }

    @Test fun `posicion monotona, pausa, bucle que no se pasa aunque la salida se trabe, y fin`() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val f = File(ctx.cacheDir, "t.pcm"); val n = SR * 12
        PcmWriter(f).use { w -> w.write(FloatArray(n) { 0.1f }, n) }
        val t = Transports.create(ctx, SR, n.toLong(), listOf(MixTrack("src:a", f, 1, 0, Bus.GUIDE)))
        t.seek(48000); assertEquals(48000L, t.positionFrames())
        t.play(); waitFor(8000, "avance") { t.positionFrames() > 60000 }
        var last = 0L
        repeat(100) { val p = t.positionFrames(); assertTrue("$last $p", p >= last); last = p; Thread.sleep(5) }
        t.pause(); val p = t.positionFrames(); Thread.sleep(100); assertEquals(p, t.positionFrames())

        t.setLoop(240000, 264000); t.play()
        waitFor(8000, "bucle") { t.positionFrames() in 250000..264000 }
        var lo = Long.MAX_VALUE; var hi = 0L; var wraps = 0; last = 0
        for (stall in longArrayOf(0, 25)) { // 25 ms por bloque de 10: la salida no llega
            stallMs = stall
            repeat(300) { val q = t.positionFrames(); lo = minOf(lo, q); hi = maxOf(hi, q); if (q < last) wraps++; last = q; Thread.sleep(5) }
        }
        stallMs = 0
        println("bucle 240000..264000: visto $lo..$hi, vueltas $wraps")
        assertTrue("$lo..$hi", lo >= 240000 && hi <= 264000); assertTrue(wraps >= 2)
        t.setLoop(null, null); t.seek(n - 24000L)
        waitFor(8000, "fin") { !t.state.value.playing }
        assertEquals(n.toLong(), t.positionFrames())
        t.release()
    }
}
