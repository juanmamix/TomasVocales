package com.juanmamix.tomasvocales.ai

import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.jobs.JobHandle
import java.io.File
import kotlin.math.roundToInt

/** Audio → notas, sin depender de Android. */
internal class Transcriber(private val model: ByteArray) {
    fun transcribe(pcm: File, channels: Int, sampleRate: Int, monophonic: Boolean, job: JobHandle): List<Note> {
        job.progress(0f, "Leyendo el audio…")
        return transcribe(loadMono(pcm, channels, sampleRate, job), monophonic, job)
    }

    /** [audio]: mono a 22 050 Hz. */
    fun transcribe(audio: FloatArray, monophonic: Boolean, job: JobHandle): List<Note> = Ort.exclusive(job) { detect(audio, monophonic, job) }

    private fun detect(audio: FloatArray, monophonic: Boolean, job: JobHandle): List<Note> {
        if (audio.size < BasicPitch.RATE / 10) return emptyList()
        job.progress(.1f, "Detectando notas…")
        val map = Ort.session(model, threads = 2).use { BasicPitch(it).run(audio, job.part(.1f, .7f)) }
        job.progress(.7f, if (monophonic) "Siguiendo la melodía…" else "Armando las notas…")
        val raw = if (monophonic) Melody(audio, map, job).notes() else PolyNotes.decode(map)
        val end = (audio.size * 1000L / BasicPitch.RATE).toInt()
        val notes = raw.map {
            val a = (it.start * 1000).roundToInt()
            Note(a, (it.end * 1000).roundToInt().coerceIn(a + 1, maxOf(a + 1, end)), it.pitch, (it.amp * 127).roundToInt().coerceIn(1, 127))
        }
        job.progress(1f, "Listo")
        return notes
    }

    companion object {
        fun loadMono(pcm: File, channels: Int, sampleRate: Int, job: JobHandle): FloatArray = PcmReader(pcm, channels).use { r ->
            require(sampleRate in 8000..192000 && channels > 0)
            val block = 1 shl 15
            val rs = if (sampleRate == BasicPitch.RATE) null else Resampler(sampleRate, BasicPitch.RATE)
            val out = FloatArray((r.frames * BasicPitch.RATE / sampleRate).toInt())
            var raw = ShortArray(0); var src = FloatArray(0)
            var n = 0
            while (n < out.size) {
                job.checkActive()
                val c = minOf(block, out.size - n)
                val a = rs?.firstInput(n.toLong()) ?: n.toLong()
                val len = if (rs == null) c else (rs.firstInput(n + c - 1L) + 2 * rs.half - a).toInt()
                if (raw.size < len * channels) { raw = ShortArray(len * channels); src = FloatArray(len) }
                r.read(a, len, raw)
                for (i in 0 until len) { var s = 0; for (ch in 0 until channels) s += raw[i * channels + ch]; src[i] = s / (32768f * channels) }
                if (rs == null) src.copyInto(out, n, 0, c) else rs.process(n.toLong(), c, src, a, out, n)
                n += c
            }
            out
        }
    }
}
