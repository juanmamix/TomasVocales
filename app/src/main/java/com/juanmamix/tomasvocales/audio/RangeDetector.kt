package com.juanmamix.tomasvocales.audio

import android.content.Context
import com.juanmamix.tomasvocales.data.VocalRange
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/**
 * Junta las notas que la persona sostuvo de verdad (puro, sin Android). Una nota vale si durante 250 ms
 * la afinación se queda alrededor de un mismo punto (el vibrato no molesta).
 */
internal class RangeDetector {
    private class P(val t: Double, val midi: Float)

    private val recent = ArrayDeque<P>()
    private var lastT = 0.0
    private var lastStable = Float.NaN
    private var jumpSince = -1.0
    /** Nota → segundos sostenidos. */
    val held = sortedMapOf<Int, Float>()

    /** [t]: segundos desde el arranque; [r] null = silencio. */
    fun add(t: Double, r: PitchReading?) {
        val dt = (t - lastT).coerceIn(0.0, 0.1)
        lastT = t
        if (r == null || r.confidence < 0.78f) {
            // Un hueco corto (una consonante) no corta la nota.
            if (recent.isNotEmpty() && t - recent.last().t > 0.08) { recent.clear(); lastStable = Float.NaN; jumpSince = -1.0 }
            return
        }
        recent.addLast(P(t, r.midi))
        while (recent.first().t < t - 0.30) recent.removeFirst()
        if (t - recent.first().t < 0.25 || recent.size < 8) return
        val sorted = recent.map { it.midi }.sorted()
        val med = sorted[sorted.size / 2]
        // Afinación estable: casi todas las lecturas cerca de la mediana.
        if (recent.count { abs(it.midi - med) < 0.75f } < recent.size * 0.85) return
        // Sin cortar el aire, un salto justo de octava suele ser error del detector: tiene que durar.
        if (!lastStable.isNaN()) {
            val j = abs(med - lastStable)
            if (abs(j - 12f) < 0.7f || abs(j - 19f) < 0.7f || abs(j - 24f) < 0.7f) {
                if (jumpSince < 0) jumpSince = t
                if (t - jumpSince < 0.45) return
            }
        }
        jumpSince = -1.0
        lastStable = med
        val n = round(med).toInt()
        // La primera vez se acreditan los 250 ms que ya pasaron.
        held[n] = (held[n] ?: 0f) + (if (n in held) dt.toFloat() else 0.25f)
    }

    /** Notas confiables: descarta las que quedaron aisladas a más de una cuarta de las demás y duraron poco. */
    private fun solid(): List<Int> {
        val all = held.keys.toList()
        return all.filter { n -> held.getValue(n) >= 1.0f || all.any { it != n && abs(it - n) <= 5 } }
            .let { l ->
                // Un grupito suelto en la punta (p. ej. dos notas una octava arriba) tampoco cuenta si duró poco.
                var r = l
                while (r.size > 2) {
                    val gapHi = r[r.size - 1] - r[r.size - 2]
                    val gapLo = r[1] - r[0]
                    r = when {
                        gapHi > 5 && held.getValue(r.last()) < 1f -> r.dropLast(1)
                        gapLo > 5 && held.getValue(r.first()) < 1f -> r.drop(1)
                        else -> return@let r
                    }
                }
                r
            }
    }

    val low: Int? get() = solid().firstOrNull()
    val high: Int? get() = solid().lastOrNull()

    fun result(now: Long): VocalRange? {
        val s = solid()
        if (s.isEmpty()) return null
        val lo = s.first(); val hi = s.last()
        if (hi - lo < 5) return null
        // La zona cómoda se recorta más si la nota extrema apenas se sostuvo.
        fun cut(sec: Float, base: Int) = when { sec >= 1.2f -> base - 1; sec < 0.45f -> base + 1; else -> base }
        var cl = lo + cut(held.getValue(lo), 2)
        var ch = hi - cut(held.getValue(hi), 3)
        while (ch - cl < 4) { if (cl > lo) cl--; if (ch < hi && ch - cl < 4) ch++ }
        return VocalRange(lo, hi, cl, ch, now)
    }
}

/** Barrido de rango vocal: micrófono + PitchTracker + detección de notas sostenidas. */
class RangeTest(context: Context) {
    data class State(
        val running: Boolean = false,
        val current: PitchReading? = null,
        /** Notas (MIDI) sostenidas al menos 250 ms y afinadas de manera estable → segundos acumulados. */
        val held: Map<Int, Float> = emptyMap(),
        val low: Int? = null,
        val high: Int? = null,
        val level: Float = 0f,
        val error: String? = null,
    )

    private val app = context.applicationContext
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> get() = _state
    private var rec: VocalRecorder? = null
    @Volatile private var detector = RangeDetector()

    /** Empieza de cero. */
    fun start() {
        rec?.let { if (it.failure == null) return; it.stop(); rec = null }
        val sr = 48000
        val det = RangeDetector().also { detector = it }
        val tracker = PitchTracker(sr)
        val r = VocalRecorder(app, sr, null)
        var level = 0f
        var blocks = 0
        r.listeners.add { s, n, first ->
            val p = tracker.feed(s, n)
            synchronized(det) { det.add((first + n).toDouble() / sr, p) }
            level = max(VocalRecorder.peak(s, n), level * 0.8f)
            if (++blocks % 2 == 0) synchronized(det) {
                _state.update { it.copy(current = p, held = det.held.toMap(), low = det.low, high = det.high, level = level) }
            }
        }
        r.onFailure = { e -> _state.update { it.copy(running = false, current = null, level = 0f, error = e.message ?: "Falló el micrófono") } }
        try {
            r.start()
            rec = r
            _state.value = State(running = true)
        } catch (e: Exception) {
            _state.value = State(error = e.message ?: "No se pudo abrir el micrófono")
        }
    }

    fun stop() {
        rec?.stop()
        rec = null
        _state.update { it.copy(running = false, current = null, level = 0f) }
    }

    /** null si no alcanzó (menos de 5 semitonos). */
    fun result(): VocalRange? = detector.let { synchronized(it) { it.result(System.currentTimeMillis()) } }
}
