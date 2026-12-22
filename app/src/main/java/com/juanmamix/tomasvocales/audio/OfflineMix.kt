package com.juanmamix.tomasvocales.audio

import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

object OfflineMix {
    /**
     * Fuente estéreo para exportar el rango [from, to): normalizada a -1 dBFS con limitador, fades de 15 ms y reverb.
     *
     * Después de [to] sigue la cola de la reverb: el audio dura (to - from) + [tailFrames] y termina en
     * silencio. El video tiene que sostener el último cuadro ese rato.
     */
    fun forExport(repo: SongRepository, song: Song, from: Long, to: Long, progress: (Float) -> Unit = {}): PcmSource =
        source(SongTracks.forExport(repo, song), song.sampleRate, from, to, tailFrames(song), song.mix.reverb, song.mix.reverbSize, progress)

    /** Frames de cola de reverb que se agregan al final del export (0 si va seco). */
    fun tailFrames(song: Song): Long =
        if (song.mix.reverb <= 0f) 0 else (min(2.5f, Reverb.rt60(song.mix.reverbSize) * 0.7f) * song.sampleRate).toLong()

    internal fun source(tracks: List<MixTrack>, sr: Int, from: Long, to: Long, tail: Long, wet: Float, size: Float, progress: (Float) -> Unit = {}): PcmSource {
        fun engine(gain: Float, limit: Boolean) =
            MixEngine(sr, tracks, from, to, tail, wet, size, master = gain, limiter = limit, edgeFade = sr * 15 / 1000)

        // Primera pasada: pico y sonoridad reales de la mezcla (con reverb).
        val meter = Loudness(sr)
        var peak = 0f
        engine(1f, false).use { e ->
            val b = FloatArray(4096 * 2)
            val total = (to - from + tail).coerceAtLeast(1)
            var done = 0L
            while (true) {
                val n = e.render(b, 4096)
                if (n <= 0) break
                for (i in 0 until n * 2) { val a = abs(b[i]); if (a > peak) peak = a }
                meter.feed(b, n)
                done += n
                progress((done.toFloat() / total).coerceIn(0f, 1f))
            }
        }
        val e = engine(masterGain(peak, meter.lufs()), true)
        return object : PcmSource {
            override val sampleRate = sr
            private val total = to - from + tail
            private var pos = 0L
            private var f = FloatArray(0)
            override fun read(dst: ShortArray, frames: Int): Int {
                if (f.size < frames * 2) f = FloatArray(frames * 2)
                val n = e.render(f, frames)
                // La cola se apaga sola en el último medio segundo, por si la reverb es muy larga.
                val fade = min(tail, sr / 2L)
                for (i in 0 until n) {
                    val left = total - (pos + i)
                    val g = if (tail > 0 && left < fade) left.toFloat() / fade else 1f
                    dst[2 * i] = toShort(f[2 * i] * g); dst[2 * i + 1] = toShort(f[2 * i + 1] * g)
                }
                pos += n
                return n
            }
            override fun close() = e.close()
        }
    }

    /**
     * Siempre lleva el pico a -1 dBFS; si además la mezcla quedaría baja para un teléfono, empuja hasta
     * 5 dB más contra el limitador buscando -15 LUFS.
     */
    internal fun masterGain(peak: Float, lufs: Double): Float {
        if (peak < 1e-5f) return 1f
        val toPeak = Limiter.MINUS_1_DB / peak
        val toLoud = 10.0.pow((-15.0 - lufs) / 20).toFloat()
        return toLoud.coerceIn(toPeak, toPeak * 1.78f).coerceAtMost(40f)
    }
}

/** Sonoridad integrada BS.1770 (ventanas de 400 ms con las dos compuertas). */
internal class Loudness(sr: Int) {
    private val f = Array(2) { arrayOf(Biquad.kShelf(sr), Biquad.highPass(sr, 38.13547087602444, 0.5003270373238773)) }
    private val step = sr / 10
    private var acc = 0.0
    private var n = 0
    private val parts = ArrayList<Double>()

    fun feed(b: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            for (c in 0..1) { val v = f[c][1].process(f[c][0].process(b[2 * i + c])); acc += (v * v).toDouble() }
            if (++n == step) { parts += acc / step; acc = 0.0; n = 0 }
        }
    }

    fun lufs(): Double {
        val blocks = (0..parts.size - 4).map { (parts[it] + parts[it + 1] + parts[it + 2] + parts[it + 3]) / 4 }
        fun db(p: Double) = -0.691 + 10 * log10(max(p, 1e-12))
        val a = blocks.filter { db(it) > -70 }
        if (a.isEmpty()) return -70.0
        val rel = db(a.average()) - 10
        return db(a.filter { db(it) > rel }.average())
    }
}
