package com.juanmamix.tomasvocales.audio

import java.io.Closeable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** true si la pista pasa por la reverb: las voces y el sintetizador (nunca las bases ni el metrónomo). */
internal val MixTrack.reverberates get() = bus == Bus.VOICE || (bus == Bus.GUIDE && id.startsWith("part:"))

/**
 * Mezcla pura (sin Android): la usan la reproducción en vivo, la guía al grabar y el export.
 * Rinde estéreo float desde [startFrame] (puede ser negativo) hasta [endFrame] más [tailFrames] de
 * cola de reverb. El limitador tiene anticipación, pero su demora se compensa acá adentro: el primer
 * frame que entrega [render] es exactamente [startFrame].
 */
internal class MixEngine(
    val sampleRate: Int,
    private val tracks: List<MixTrack>,
    private val startFrame: Long,
    private val endFrame: Long,
    private val tailFrames: Long = 0,
    wet: Float = 0f,
    size: Float = 0.6f,
    private val master: Float = 1f,
    limiter: Boolean = true,
    /** Fundido de los bordes [startFrame] y [endFrame], en frames. */
    private val edgeFade: Int = 0,
    /** Fundido de salida en [endFrame], si es distinto del de entrada (guía de un fragmento). */
    private val endFade: Int = edgeFade,
) : Closeable {

    class Loop(val from: Long, val to: Long)

    @Volatile var loop: Loop? = null
    val reverb = Reverb(sampleRate, wet, size)

    private class Seg(val out: Long, val song: Long)
    @Volatile private var segs = arrayOf(Seg(0, startFrame))

    private class State(val t: MixTrack) {
        val reader = PcmReader(t.file, t.channels)
        // Ubicación con la que se viene leyendo; se compara con la de la pista en cada bloque.
        var off = t.offsetFrames
        var inF = t.inFrame
        var outF = t.outFrame
        var gl = targetL(t)
        var gr = targetR(t)
    }

    private val states = tracks.map { State(it) }
    private val limiterFx = if (limiter) Limiter(sampleRate) else null
    private val latency = limiterFx?.latency ?: 0
    private var pos = startFrame
    /** Frames ya metidos en la cadena / entregados. */
    private var inCount = 0L
    private var outCount = 0L
    private var endIn = -1L
    private val smooth = 1f - exp(-1f / (sampleRate * 0.007f)) // 95 % en ~20 ms
    private val fade = sampleRate * 30 / 1000
    private val declick = sampleRate * 3 / 1000
    private var fadeInFrom = Long.MIN_VALUE

    private var dry = FloatArray(0)
    private var send = FloatArray(0)
    private var tmp = FloatArray(0)

    /** Rinde hasta [frames] frames estéreo en [out]. 0 = terminó. */
    fun render(out: FloatArray, frames: Int): Int {
        if (limiterFx != null && inCount == 0L) {
            // Cebar la anticipación: estos frames de salida son el relleno vacío del limitador.
            var left = latency
            while (left > 0) { val m = min(left, 256); pull(m); left -= m }
        }
        var n = frames
        pull(n)
        if (endIn >= 0) n = min(n.toLong(), endIn - outCount).toInt()
        if (n <= 0) return 0
        System.arraycopy(dry, 0, out, 0, n * 2)
        outCount += n
        return n
    }

    /**
     * Frame de la canción que corresponde al frame de salida [outFrame] (considera los bucles). Con
     * [clamp] no pasa de [endFrame]; sin él sigue contando durante la cola.
     */
    fun songFrameAt(outFrame: Double, clamp: Boolean = true): Double {
        val s = segs
        var i = s.size - 1
        while (i > 0 && s[i].out > outFrame) i--
        val f = s[i].song + (outFrame - s[i].out)
        return if (clamp) min(f, endFrame.toDouble()) else f
    }

    private fun pull(n: Int) {
        if (dry.size < n * 2) { dry = FloatArray(n * 2); send = FloatArray(n * 2) }
        java.util.Arrays.fill(dry, 0, n * 2, 0f)
        java.util.Arrays.fill(send, 0, n * 2, 0f)
        for (s in states) s.t.level *= exp(-n / (sampleRate * 0.12f))
        var done = 0
        while (done < n) {
            var m = n - done
            val lp = loop
            if (lp != null && pos < lp.to) m = min(m.toLong(), lp.to - pos).toInt()
            if (pos >= endFrame) {
                if (endIn < 0) endIn = inCount + done + tailFrames
            } else {
                m = min(m.toLong(), endFrame - pos).toInt()
                for (s in states) mix(s, pos, m, done)
                edges(pos, m, done, lp)
            }
            pos += m; done += m
            if (lp != null && pos == lp.to) {
                pos = lp.from
                fadeInFrom = lp.from
                val keep = segs.let { if (it.size > 64) it.copyOfRange(it.size - 32, it.size) else it }
                segs = keep + Seg(inCount + done, lp.from)
            }
        }
        reverb.process(send, dry, n)
        // La señal seca de las pistas con reverb viaja en [send].
        val g = master
        for (i in 0 until n * 2) dry[i] = (dry[i] + send[i]) * g
        limiterFx?.process(dry, n)
        inCount += n
    }

    /** Fundidos de borde de reproducción y anti-click en los saltos del bucle. */
    private fun edges(p: Long, n: Int, at: Int, lp: Loop?) {
        fun ramp(from: Long, len: Int, up: Boolean) {
            if (len <= 0) return
            val a = max(p, from); val b = min(p + n, from + len)
            var f = a
            while (f < b) {
                val x = (f - from + 0.5f) / len
                val g = curve(if (up) x else 1f - x)
                val j = (at + (f - p).toInt()) * 2
                dry[j] *= g; dry[j + 1] *= g; send[j] *= g; send[j + 1] *= g
                f++
            }
        }
        ramp(startFrame, edgeFade, true)
        ramp(endFrame - endFade, endFade, false)
        if (fadeInFrom != Long.MIN_VALUE) {
            ramp(fadeInFrom, declick, true)
            if (p > fadeInFrom + declick) fadeInFrom = Long.MIN_VALUE
        }
        if (lp != null && lp.to < endFrame) ramp(lp.to - declick, declick, false)
    }

    private fun mix(s: State, p: Long, n: Int, at: Int) {
        val t = s.t
        val off = t.offsetFrames; val inF = t.inFrame; val outF = t.outFrame
        val gl = s.gl; val gr = s.gr
        if (off == s.off && inF == s.inF && outF == s.outF) { place(s, p, n, at, 0); return }
        // La movieron mientras suena: este bloque cruza la ubicación vieja con la nueva.
        place(s, p, n, at, -1)
        s.off = off; s.inF = inF; s.outF = outF
        s.gl = gl; s.gr = gr
        place(s, p, n, at, 1)
    }

    /** [cross]: 0 normal, -1 saliendo durante el bloque, 1 entrando. */
    private fun place(s: State, p: Long, n: Int, at: Int, cross: Int) {
        val t = s.t
        val tl = targetL(t); val tr = targetR(t)
        val a = max(p, max(s.off, s.inF)); val b = min(p + n, min(s.off + s.reader.frames, s.outF))
        if (a >= b) { s.gl = tl; s.gr = tr; return }
        if (tl == 0f && tr == 0f && s.gl < 1e-5f && s.gr < 1e-5f) { s.gl = 0f; s.gr = 0f; return }
        val m = (b - a).toInt()
        val ch = t.channels
        if (tmp.size < m * ch) tmp = FloatArray(m * ch)
        s.reader.read(a - s.off, m, tmp)
        val dst = if (t.reverberates) send else dry
        val lead = (a - p).toInt()
        val base = (at + lead) * 2
        val inEdge = if (s.inF != Long.MIN_VALUE) s.inF else Long.MIN_VALUE / 2
        val outEdge = if (s.outF != Long.MAX_VALUE) s.outF else Long.MAX_VALUE / 2
        var gl = s.gl; var gr = s.gr
        var peak = 0f
        for (i in 0 until m) {
            gl += (tl - gl) * smooth
            gr += (tr - gr) * smooth
            val f = a + i
            var w = 1f
            if (f - inEdge < fade) w = curve((f - inEdge + 0.5f) / fade)
            if (outEdge - f <= fade) w = min(w, curve((outEdge - f - 0.5f) / fade))
            if (cross != 0) { val x = (lead + i + 0.5f) / n; w *= if (cross > 0) x else 1f - x }
            val l = tmp[i * ch] * w
            val r = if (ch > 1) tmp[i * ch + 1] * w else l
            val ol = l * gl; val or = r * gr
            dst[base + 2 * i] += ol
            dst[base + 2 * i + 1] += or
            val pk = max(abs(ol), abs(or)); if (pk > peak) peak = pk
        }
        s.gl = gl; s.gr = gr
        if (peak > t.level) t.level = min(1f, peak)
    }

    override fun close() { states.forEach { it.reader.close() } }

    companion object {
        private fun curve(x: Float): Float { val s = sin((x.coerceIn(0f, 1f) * (PI / 2)).toFloat()); return s * s }

        // Mono: potencia constante. Estéreo: balance con la misma ley, sin pasar de 1 en el centro.
        private fun targetL(t: MixTrack) = if (t.muted) 0f else t.gain * t.baseGain * side(panLeft(t.pan), t.channels)
        private fun targetR(t: MixTrack) = if (t.muted) 0f else t.gain * t.baseGain * side(panRight(t.pan), t.channels)
        private fun side(g: Float, ch: Int) = if (ch == 1) g else min(1f, g * 1.41421356f)
    }
}
