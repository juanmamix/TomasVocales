package com.juanmamix.tomasvocales.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Pista de clicks para la prueba de aplauso: [countIn] clicks de cuenta (agudos) y después
 * [claps] clicks sobre los que hay que aplaudir.
 */
class ClickTrackSource(
    override val sampleRate: Int,
    bpm: Int = 100,
    val countIn: Int = 4,
    val claps: Int = 12,
) : PcmSource {
    val intervalFrames = (sampleRate * 60.0 / bpm).roundToLong()
    private val leadIn = sampleRate / 2L
    /** Frame de la pista donde empieza cada click. */
    val clickFrames: List<Long> = (0 until countIn + claps).map { leadIn + it * intervalFrames }
    val totalFrames = leadIn + (countIn + claps) * intervalFrames + sampleRate
    private var pos = 0L
    private val clickLen = sampleRate * 40 / 1000

    override fun read(dst: ShortArray, frames: Int): Int {
        val n = minOf(frames.toLong(), totalFrames - pos).toInt()
        if (n <= 0) return 0
        for (i in 0 until n) {
            val f = pos + i
            var v = 0f
            // Click más cercano anterior.
            val k = ((f - leadIn).toDouble() / intervalFrames).toLong()
            if (f >= leadIn && k < countIn + claps) {
                val d = f - (leadIn + k * intervalFrames)
                if (d < clickLen) {
                    val freq = if (k < countIn) 1760.0 else 1000.0
                    val t = d.toDouble() / sampleRate
                    v = (sin(2 * PI * freq * t) * exp(-t * 90.0) * 0.8).toFloat()
                }
            }
            val s = GuideDecoder.toShort(v)
            dst[i * 2] = s; dst[i * 2 + 1] = s
        }
        pos += n
        return n
    }
}

/** Detecta golpes (aplausos) en una grabación mono. Devuelve el frame de inicio de cada uno. */
object ClapDetector {
    fun detect(pcm: ShortArray, sampleRate: Int, minGapMs: Int = 250): List<Long> {
        val win = sampleRate / 200 // 5 ms
        val nWin = pcm.size / win
        if (nWin < 10) return emptyList()
        val env = IntArray(nWin) { w ->
            var m = 0
            for (i in w * win until (w + 1) * win) { val a = abs(pcm[i].toInt()); if (a > m) m = a }
            m
        }
        val sorted = env.sorted()
        val noise = sorted[nWin / 5]
        val peak = sorted[nWin - 1]
        val thr = maxOf(peak / 4, noise * 6, 1000)
        val onsets = mutableListOf<Long>()
        val minGap = sampleRate.toLong() * minGapMs / 1000
        var last = -minGap
        for (w in 0 until nWin) {
            if (env[w] < thr) continue
            // Primer sample que supera la mitad del umbral, mirando desde la ventana anterior.
            val from = maxOf(0, (w - 1) * win)
            var onset = (w * win).toLong()
            for (i in from until (w + 1) * win) {
                if (abs(pcm[i].toInt()) >= thr / 2) { onset = i.toLong(); break }
            }
            if (onset - last >= minGap) {
                onsets.add(onset)
                last = onset
            }
        }
        return onsets
    }
}

object LatencyEstimator {
    class Result(val latencyMs: Double, val spreadMs: Double, val samplesMs: List<Double>)

    /**
     * Para cada aplauso detectado calcula qué frame de la pista de clicks sonaba al capturarlo
     * y lo compara con el click más cercano. La mediana de esas diferencias es la latencia.
     */
    fun estimate(
        onsets: List<Long>,
        clicks: ClickTrackSource,
        recorder: VocalRecorder,
        player: PcmPlayer,
    ): Result? {
        val sr = clicks.sampleRate
        val diffs = mutableListOf<Double>()
        for (o in onsets) {
            val guideFrame = player.frameAt(recorder.captureNanos(o).toLong())
            val idx = clicks.clickFrames.indices.minByOrNull { abs(clicks.clickFrames[it] - guideFrame) } ?: continue
            if (idx < clicks.countIn) continue
            val d = guideFrame - clicks.clickFrames[idx]
            if (abs(d) < clicks.intervalFrames / 2.0) diffs.add(d * 1000.0 / sr)
        }
        if (diffs.size < 5) return null
        val med = median(diffs)
        val spread = median(diffs.map { abs(it - med) })
        return Result(med, spread, diffs)
    }

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }
}
