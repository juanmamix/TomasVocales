package com.juanmamix.tomasvocales.audio

import android.content.Context
import com.juanmamix.tomasvocales.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pista de la prueba de aplauso. Los golpes están a intervalos IRREGULARES de más de 1 s, así cada
 * aplauso solo puede corresponder a un golpe aunque el auricular agregue casi un segundo.
 *
 * Como nadie puede aplaudir a tiempo algo que no ve venir (mediría el reflejo, ~200 ms de más), cada
 * golpe viene anunciado por dos "tic" suaves siempre a la misma distancia: tic, tic, PALMA.
 */
internal class ClapPattern(val sampleRate: Int) {
    val count = GAPS.size
    /** Momento (ms de la pista) de cada golpe. */
    val clapMs: DoubleArray
    val countMs: DoubleArray = DoubleArray(4) { 500.0 + it * TICK * 2 }
    val totalFrames: Long

    init {
        var t = countMs.last() + TICK * 4 + 150
        clapMs = DoubleArray(GAPS.size) { i -> t.also { t += GAPS[i] } }
        totalFrames = ((clapMs.last() + 1500) * sampleRate / 1000).toLong()
    }

    /** Estéreo intercalado desde el frame [from]. */
    fun render(from: Long, out: FloatArray, n: Int): Int {
        val m = min(n.toLong(), totalFrames - from).toInt()
        if (m <= 0) return 0
        java.util.Arrays.fill(out, 0, m * 2, 0f)
        for (c in countMs) add(out, from, m, c, 700.0, 0.45)
        for (c in clapMs) {
            add(out, from, m, c - 2 * TICK, 700.0, 0.22)
            add(out, from, m, c - TICK, 700.0, 0.22)
            add(out, from, m, c, 1050.0, 0.75)
        }
        return m
    }

    /** Tonos puros con ataque suave: casi sin energía arriba de 3 kHz, donde escucha [ClapDetector]. */
    private fun add(out: FloatArray, from: Long, n: Int, ms: Double, freq: Double, gain: Double) {
        val start = (ms * sampleRate / 1000).toLong()
        val len = sampleRate * 70 / 1000
        val b = min(from + n, start + len)
        var f = max(from, start)
        while (f < b) {
            val t = (f - start).toDouble() / sampleRate
            val att = if (t < 0.004) { val s = sin(PI / 2 * t / 0.004); s * s } else 1.0
            val rel = if (t > 0.06) (0.07 - t) / 0.01 else 1.0
            val v = (gain * att * rel * exp(-t * 45) * sin(2 * PI * freq * t)).toFloat()
            val i = ((f - from) * 2).toInt()
            out[i] += v; out[i + 1] += v
            f++
        }
    }

    companion object {
        const val TICK = 350.0
        private val GAPS = doubleArrayOf(1210.0, 1490.0, 1130.0, 1620.0, 1290.0, 1410.0, 1150.0, 1560.0, 1240.0, 1700.0, 1330.0, 1450.0)
    }
}

/** Golpe detectado: frame de la grabación donde empieza y fuerza (0..1, en la banda aguda). */
internal class Clap(val frame: Long, val amp: Float)

/** Detecta aplausos en vivo mirando solo los agudos: la fuga de los tonos de la prueba no la dispara. */
internal class ClapDetector(private val sampleRate: Int) {
    private val hp = Array(3) { Biquad.highPass(sampleRate, 3000.0) }
    private val hop = sampleRate / 1000
    private val hist = FloatArray(hop * 12)
    private var pos = 0L
    private var blockPeak = 0f
    private var noise = 0.002f
    private var pendingAt = -1L
    private var last = Long.MIN_VALUE / 2
    val claps = ArrayList<Clap>()

    /** Devuelve true si apareció alguno nuevo. */
    fun feed(s: ShortArray, n: Int): Boolean {
        val before = claps.size
        for (i in 0 until n) {
            var v = s[i] / 32768f
            for (h in hp) v = h.process(v)
            v = abs(v)
            hist[(pos % hist.size).toInt()] = v
            if (v > blockPeak) blockPeak = v
            pos++
            if (pos % hop == 0L) {
                block(blockPeak)
                blockPeak = 0f
            }
        }
        return claps.size > before
    }

    private fun block(p: Float) {
        if (pendingAt >= 0) {
            // Esperar 8 ms para conocer el pico y recién ahí ubicar el comienzo.
            if (pos - pendingAt >= hop * 8L) {
                var peak = 0f
                for (v in hist) if (v > peak) peak = v
                var f = max(0L, pos - hist.size)
                while (f < pos && hist[(f % hist.size).toInt()] < peak * 0.3f) f++
                claps += Clap(f, peak)
                last = f
                pendingAt = -1
            }
            return
        }
        if (pos > hop * 60 && p > max(0.006f, noise * 9f) && pos - last > sampleRate / 4) { pendingAt = pos; return }
        noise += (p - noise) * (if (p < noise) 0.05f else 0.004f)
    }
}

internal sealed interface CalibrationResult {
    /** [matched]: índices de los golpes con aplauso emparejado. */
    class Ok(val latencyMs: Double, val spreadMs: Double, val matched: Set<Int>) : CalibrationResult
    class Bad(val message: String, val matched: Set<Int> = emptySet()) : CalibrationResult
}

internal object LatencyEstimator {
    const val MIN_LAG = -100.0
    const val MAX_LAG = 900.0
    private const val WINDOW = 110.0

    /**
     * [clicks]: momento de cada golpe; [claps]: momento de cada aplauso en ese mismo reloj, con su fuerza.
     * Busca la demora que mejor explica todos los aplausos juntos. Con [final] false no juzga la calidad.
     */
    fun estimate(clicks: DoubleArray, claps: List<Pair<Double, Float>>, final: Boolean = true, touch: Boolean = false): CalibrationResult {
        val golpes = if (touch) "toques" else "aplausos"
        if (claps.isEmpty()) return CalibrationResult.Bad(if (touch) "No tocaste la pantalla. Probá de nuevo: un toque con cada golpe fuerte." else "No se escucharon aplausos. Probá más cerca del micrófono y en un lugar tranquilo.")
        // Ruidos flojitos (o fuga que haya pasado el filtro) no compiten con los aplausos de verdad.
        val amps = claps.map { it.second }.sorted()
        val ref = amps[(amps.size * 3 / 4).coerceAtMost(amps.size - 1)]
        val t = claps.filter { it.second > ref * 0.12f }.map { it.first }.toDoubleArray()

        val n = ((MAX_LAG - MIN_LAG) / 2).toInt() + 1
        val score = DoubleArray(n) { i -> scoreAt(clicks, t, MIN_LAG + i * 2) }
        val bi = score.indices.maxByOrNull { score[it] }!!
        val lag = MIN_LAG + bi * 2
        val res = HashMap<Int, Double>()
        for ((i, c) in clicks.withIndex()) {
            val o = t.minByOrNull { abs(it - c - lag) } ?: continue
            if (abs(o - c - lag) <= WINDOW) res[i] = o - c
        }
        if (!final) return CalibrationResult.Ok(lag, 0.0, res.keys)
        val second = score.indices.filter { abs(it - bi) * 2 > 130 }.maxOfOrNull { score[it] } ?: 0.0
        if (second > score[bi] * 0.6 && second > 2.5) return CalibrationResult.Bad(
            "Hubo $golpes en dos tiempos distintos (¿también en los tics de aviso?). ${if (touch) "Tocá" else "Aplaudí"} una sola vez por grupo, en el golpe fuerte.", res.keys)
        val need = (clicks.size * 6 + 9) / 10
        if (res.size < need) return CalibrationResult.Bad(
            if (touch) "Solo ${res.size} de ${clicks.size} toques cayeron cerca del golpe. Repetí la prueba tocando justo con cada golpe fuerte."
            else "Solo se escucharon bien ${res.size} de ${clicks.size} aplausos. Repetí la prueba aplaudiendo más fuerte y justo con cada golpe.", res.keys)

        // Un aplauso perdido no arruina la medición: mediana y dispersión robusta.
        val v = res.values.toDoubleArray()
        val med = StreamClock.median(v.copyOf())
        val spread = 1.4826 * StreamClock.median(DoubleArray(v.size) { abs(v[it] - med) })
        val s = v.sortedArray()
        // ¿Dos grupos? Corte por el hueco más grande, con al menos un tercio de cada lado.
        val cut = (1 until s.size).filter { it >= s.size / 3 && s.size - it >= s.size / 3 }.maxByOrNull { s[it] - s[it - 1] }
        if (cut != null) {
            val gap = s[cut] - s[cut - 1]
            val inner = max(s[cut - 1] - s[0], s[s.size - 1] - s[cut])
            if (gap > 40 && gap > inner) return CalibrationResult.Bad(
                "Las mediciones se repartieron en dos grupos separados por ${gap.toInt()} ms, así que no es confiable. Repetí la prueba.", res.keys)
        }
        if (spread > 45) return CalibrationResult.Bad(
            "Los $golpes quedaron muy dispersos (±${spread.toInt()} ms). Escuchá primero el patrón «tic, tic, ${if (touch) "toque" else "palma"}» y repetí.", res.keys)
        val good = v.filter { abs(it - med) <= max(30.0, 2.5 * spread) }
        return CalibrationResult.Ok(good.average(), spread, res.keys)
    }

    private fun scoreAt(clicks: DoubleArray, t: DoubleArray, lag: Double): Double {
        var s = 0.0
        for (c in clicks) {
            var best = 1e9
            for (o in t) { val d = abs(o - c - lag); if (d < best) best = d }
            if (best < 120) s += exp(-(best * best) / (2 * 28.0 * 28.0))
        }
        return s
    }
}

/**
 * Prueba de aplauso, o de toque: ahí no se usa el micrófono, el golpe es el dedo en la pantalla. No guarda nada: quien la usa decide si acepta [State.latencyMs] y lo escribe en
 * Settings.latencyByRoute[AudioRoute.key].
 */
class LatencyTest(context: Context) {
    data class State(
        val running: Boolean = false,
        val countIn: Int = 0,
        /** Pulso actual 1..total (0 = todavía no empezó). */
        val beat: Int = 0,
        val total: Int = 12,
        /** Índices de los pulsos con aplauso detectado. */
        val detected: Set<Int> = emptySet(),
        val level: Float = 0f,
        val latencyMs: Double? = null,
        val spreadMs: Double? = null,
        val error: String? = null,
        /** Midiendo (o medido) con toques en la pantalla en vez de aplausos. */
        val touch: Boolean = false,
        /** Toques recibidos, para que la pantalla responda a cada uno. */
        val taps: Int = 0,
    )

    private val app = context.applicationContext
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> get() = _state

    private inner class Run(val touch: Boolean) {
        val sr = 48000
        val pattern = ClapPattern(sr)
        val detector = ClapDetector(sr)
        val rec = if (touch) null else VocalRecorder(app, sr, null)
        /** Instantes de cada toque, en el mismo reloj monotónico que la salida de audio. */
        val taps = ArrayList<Double>()
        val route = AudioRoute.current(app)
        var pos = 0L
        var lastTick = 0L
        @Volatile var level = 0f
        @Volatile var done = false
        val guard = PlaybackGuard(app, exclusive = true) { abort(this, "Se interrumpió el audio. Repetí la prueba.") }
        val out: AudioOut = AudioOut(sr, { b, n -> pattern.render(pos, b, n).also { pos += it } }, onTick = { tick(this) }, onEnd = { ok, e ->
            if (ok) finish(this) else abort(this, e?.message ?: "Falló la salida de audio")
        })
    }

    @Volatile private var run: Run? = null

    /** Aplausos llevados al reloj de la pista (ms). */
    private fun mapped(r: Run): List<Pair<Double, Float>> {
        val play = r.out.clock.line() ?: return emptyList()
        if (r.rec == null) return synchronized(r.taps) { r.taps.toList() }.map { play.frameAt(it) * 1000 / r.sr to 1f }
        val rec = r.rec.line()
        return synchronized(r.detector) { r.detector.claps.toList() }
            .map { play.frameAt(rec.nanosAt(it.frame.toDouble())) * 1000 / r.sr to it.amp }
    }

    private fun tick(r: Run) {
        val now = System.nanoTime()
        if (r.done || now - r.lastTick < 30_000_000L) return
        r.lastTick = now
        val ms = r.out.clock.live(now) * 1000 / r.sr - Routes.displayLatencyMs(r.route)
        val p = r.pattern
        val counting = ms >= p.countMs[0] && ms < p.countMs.last() + 2 * ClapPattern.TICK
        _state.update { s ->
            if (r.done) s else s.copy(
                countIn = if (counting) p.countMs.size - p.countMs.indexOfLast { it <= ms } else 0,
                beat = p.clapMs.indexOfLast { it <= ms } + 1, level = r.level,
            )
        }
    }

    private fun onClap(r: Run) {
        val est = LatencyEstimator.estimate(r.pattern.clapMs, mapped(r), final = false, touch = r.touch)
        if (est is CalibrationResult.Ok) _state.update { if (r.done) it else it.copy(detected = it.detected + est.matched) }
    }

    /** Un dedo apoyado en [uptimeMs] (MotionEvent.eventTime, que corre con el mismo reloj que nanoTime). */
    fun tap(uptimeMs: Long) {
        val r = run?.takeIf { it.touch && !it.done } ?: return
        val t = (uptimeMs - TOUCH_LAG_MS) * 1e6
        synchronized(r.taps) { if (r.taps.isNotEmpty() && t - r.taps.last() < 250e6) return; r.taps += t }
        _state.update { if (r.done) it else it.copy(taps = it.taps + 1) }
        onClap(r)
    }

    fun start(touch: Boolean = false) {
        if (run != null) return
        val r = Run(touch)
        r.rec?.listeners?.add { s, n, _ ->
            r.level = max(VocalRecorder.peak(s, n), r.level * 0.8f)
            if (synchronized(r.detector) { r.detector.feed(s, n) }) onClap(r)
        }
        r.rec?.onFailure = { abort(r, it.message ?: "Falló el micrófono") }
        try {
            check(r.guard.acquire()) { "Otra app está usando el audio" }
            r.rec?.start()
            run = r
            _state.value = State(running = true, total = r.pattern.count, touch = touch)
            r.out.start()
        } catch (e: Exception) {
            r.done = true; run = null
            r.guard.release()
            _state.value = State(error = e.message ?: "No se pudo iniciar la prueba", touch = touch)
        }
    }

    /** En el hilo de audio, cuando terminó de sonar la pista. */
    private fun finish(r: Run) {
        if (r.done) return
        r.done = true
        val claps = mapped(r)
        val result = when {
            !r.out.clock.hasTimestamps -> CalibrationResult.Bad("Este teléfono no informa cuándo suena el audio; ajustá la latencia a mano.")
            AudioRoute.current(app).key != r.route.key -> CalibrationResult.Bad("Cambió la salida de audio durante la prueba. Repetila.")
            else -> LatencyEstimator.estimate(r.pattern.clapMs, claps, touch = r.touch)
        }
        close(r)
        _state.update {
            when (result) {
                is CalibrationResult.Ok -> it.copy(running = false, countIn = 0, level = 0f, detected = result.matched, latencyMs = result.latencyMs, spreadMs = result.spreadMs, error = null)
                is CalibrationResult.Bad -> it.copy(running = false, countIn = 0, level = 0f, detected = result.matched, latencyMs = null, spreadMs = null, error = result.message)
            }
        }
    }

    private fun abort(r: Run, message: String) {
        if (r.done) return
        r.done = true
        _state.update { it.copy(running = false, countIn = 0, level = 0f, latencyMs = null, spreadMs = null, error = message) }
        // Puede llegar desde el propio hilo del micrófono: cerrar desde afuera.
        App.scope.launch(Dispatchers.IO) { close(r) }
    }

    private fun close(r: Run) {
        r.out.stop()
        r.rec?.stop()
        AudioOut.mainHandler.post { r.guard.release() }
        if (run === r) run = null
    }

    fun stop() {
        val r = run ?: return
        if (r.done) return
        r.done = true
        run = null
        _state.value = State()
        App.scope.launch(Dispatchers.IO) { close(r) }
    }

    private companion object {
        /** Lo que tarda una pantalla típica en avisar que la tocaron. Es un promedio, no se mide en cada teléfono. */
        const val TOUCH_LAG_MS = 15
    }
}
