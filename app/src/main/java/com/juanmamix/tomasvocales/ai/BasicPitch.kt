package com.juanmamix.tomasvocales.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import com.juanmamix.tomasvocales.jobs.JobHandle
import java.nio.FloatBuffer

/** Activaciones de Basic Pitch: [t·88 + (midi−21)], a ~86 cuadros por segundo. */
internal class PitchMap(val frames: Int, val note: FloatArray, val onset: FloatArray) {
    /** Cuadro más cercano a un instante. */
    fun frameAt(seconds: Double): Int {
        val s = (seconds * BasicPitch.RATE).toLong().coerceAtLeast(0)
        val w = s / BasicPitch.STEP
        return (w * BasicPitch.KEEP + minOf((s % BasicPitch.STEP + 128) / 256, BasicPitch.KEEP - 1L)).toInt().coerceIn(0, maxOf(0, frames - 1))
    }

    companion object {
        const val PITCHES = 88
        const val LOWEST = 21
        /** Instante exacto de un cuadro: cada ventana avanza STEP muestras y aporta KEEP cuadros. */
        fun time(frame: Int): Double = (frame / BasicPitch.KEEP * BasicPitch.STEP.toLong() + frame % BasicPitch.KEEP * 256L) / BasicPitch.RATE.toDouble()
    }
}

/** Nota en segundos. */
internal class RawNote(val start: Double, val end: Double, val pitch: Int, val amp: Float)

/** Modelo Basic Pitch de Spotify (ICASSP 2022, Apache-2.0): audio mono a 22 050 Hz → activaciones de nota y de ataque. */
internal class BasicPitch(private val session: OrtSession) {
    fun run(audio: FloatArray, job: JobHandle): PitchMap {
        val lead = OVERLAP * 256 / 2
        val windows = (audio.size + lead + STEP - 1) / STEP
        // Un cuadro cada 256 muestras, sin los que caen después del final.
        val total = (0 until windows * KEEP).count { PitchMap.time(it) * RATE < audio.size }
        val note = FloatArray(total * PitchMap.PITCHES); val onset = FloatArray(total * PitchMap.PITCHES)
        val x = FloatArray(WINDOW)
        val name = session.inputNames.first()
        for (w in 0 until windows) {
            job.progress(w.toFloat() / windows, "Detectando notas…")
            val from = w * STEP - lead
            for (i in 0 until WINDOW) x[i] = if (from + i in audio.indices) audio[from + i] else 0f
            OnnxTensor.createTensor(Ort.env, FloatBuffer.wrap(x), longArrayOf(1, WINDOW.toLong(), 1)).use { t ->
                session.run(mapOf(name to t), setOf(NOTE, ONSET)).use { r ->
                    copy((r.get(NOTE).get() as OnnxTensor).floatBuffer, note, w, total)
                    copy((r.get(ONSET).get() as OnnxTensor).floatBuffer, onset, w, total)
                }
            }
        }
        return PitchMap(total, note, onset)
    }

    private fun copy(src: FloatBuffer, dst: FloatArray, window: Int, total: Int) {
        val at = window * KEEP
        val n = minOf(KEEP, total - at)
        if (n <= 0) return
        src.position(OVERLAP / 2 * PitchMap.PITCHES)
        src.get(dst, at * PitchMap.PITCHES, n * PitchMap.PITCHES)
    }

    companion object {
        const val RATE = 22050
        const val WINDOW = 43844
        private const val OVERLAP = 30
        const val STEP = WINDOW - OVERLAP * 256
        const val KEEP = 172 - OVERLAP
        private const val NOTE = "StatefulPartitionedCall:1"
        private const val ONSET = "StatefulPartitionedCall:2"
    }
}

/** Creación de notas polifónicas de Basic Pitch (mismo algoritmo que el paquete de Spotify). */
internal object PolyNotes {
    private const val P = PitchMap.PITCHES
    private const val ONSET_MIN = .5f
    private const val FRAME_MIN = .3f
    private const val MIN_FRAMES = 11
    private const val TOLERANCE = 11
    // El vibrato da "ataques" de 0,5 a 0,7 sin que se caiga la nota; una sílaba nueva da más de 0,85.
    private const val REAL_ATTACK = .78f
    private const val HELD = .45f

    /** [joinVibrato]: une los pedazos de una nota larga que el vibrato hace parecer ataques repetidos. */
    fun decode(map: PitchMap, joinVibrato: Boolean = true): List<RawNote> {
        val n = map.frames
        if (n < 3) return emptyList()
        val f = map.note
        val o = withInferredOnsets(map)
        val energy = f.copyOf()
        val out = ArrayList<IntArray>()
        fun clear(t: Int, p: Int) { for (q in maxOf(0, p - 1)..minOf(P - 1, p + 1)) energy[t * P + q] = 0f }
        fun amp(a: Int, b: Int, p: Int): Float { var s = 0f; for (t in a until b) s += f[t * P + p]; return s / (b - a) }

        for (t in n - 2 downTo 1) for (p in P - 1 downTo 0) {
            val v = o[t * P + p]
            if (v < ONSET_MIN || v <= o[(t - 1) * P + p] || v <= o[(t + 1) * P + p]) continue
            var i = t + 1; var k = 0
            while (i < n - 1 && k < TOLERANCE) { if (energy[i * P + p] < FRAME_MIN) k++ else k = 0; i++ }
            i -= k
            if (i - t <= MIN_FRAMES) continue
            for (j in t until i) clear(j, p)
            out += intArrayOf(t, i, p)
        }
        // "Melodia trick": energía sostenida a la que no se le vio el ataque, de mayor a menor.
        val order = energy.indices.filter { energy[it] > FRAME_MIN }.sortedByDescending { energy[it] }
        for (idx in order) {
            if (energy[idx] <= FRAME_MIN) continue
            val mid = idx / P; val p = idx % P
            energy[idx] = 0f
            var i = mid + 1; var k = 0
            while (i < n - 1 && k < TOLERANCE) { if (energy[i * P + p] < FRAME_MIN) k++ else k = 0; clear(i, p); i++ }
            val end = i - 1 - k
            i = mid - 1; k = 0
            while (i > 0 && k < TOLERANCE) { if (energy[i * P + p] < FRAME_MIN) k++ else k = 0; clear(i, p); i-- }
            val start = i + 1 + k
            if (end - start > MIN_FRAMES) out += intArrayOf(start, end, p)
        }
        out.sortWith(compareBy({ it[0] }, { it[2] }))
        val notes = if (joinVibrato) join(map, out) else out
        return notes.map { (a, b, p) -> RawNote(PitchMap.time(a), PitchMap.time(b), p + PitchMap.LOWEST, amp(a, b, p)) }
    }

    /** Une notas pegadas de la misma altura si en la unión el modelo no ve un ataque ni se cae la nota. */
    private fun join(map: PitchMap, notes: List<IntArray>): List<IntArray> {
        val last = arrayOfNulls<IntArray>(P)
        val out = ArrayList<IntArray>()
        for (e in notes) {
            val prev = last[e[2]]
            if (prev != null && e[0] - prev[1] <= 3) {
                var attack = 0f; var low = 1f
                for (t in maxOf(0, e[0] - 3)..minOf(map.frames - 1, e[0] + 3)) {
                    attack = maxOf(attack, map.onset[t * P + e[2]]); low = minOf(low, map.note[t * P + e[2]])
                }
                if (attack < REAL_ATTACK && low > HELD) { prev[1] = e[1]; continue }
            }
            out += e; last[e[2]] = e
        }
        return out
    }

    private fun withInferredOnsets(map: PitchMap): FloatArray {
        val f = map.note; val o = map.onset
        val d = FloatArray(f.size)
        var maxD = 0f; var maxO = 0f
        for (i in f.indices) {
            maxO = maxOf(maxO, o[i])
            if (i >= 2 * P) { d[i] = maxOf(0f, minOf(f[i] - f[i - P], f[i] - f[i - 2 * P])); maxD = maxOf(maxD, d[i]) }
        }
        if (maxD > 0) for (i in d.indices) d[i] = maxOf(o[i], d[i] * maxO / maxD) else o.copyInto(d)
        return d
    }
}
