package com.juanmamix.tomasvocales.ai

import android.content.Context
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.jobs.JobHandle
import java.io.File

// CONTRATO (rama IA).

enum class AiModel { SEPARATION, TRANSCRIPTION }

/** Modelos: el chico (transcripción) viene en el APK; el grande (separación) se baja una vez, con verificación SHA-256. */
object ModelStore {
    fun isReady(context: Context, m: AiModel): Boolean = TODO("ia")
    fun downloadBytes(m: AiModel): Long = TODO("ia")
    /** Bloqueante, reanudable, cancelable. */
    fun ensure(context: Context, m: AiModel, job: JobHandle): File = TODO("ia")
    fun delete(context: Context, m: AiModel): Unit = TODO("ia")
}

object StemSeparator {
    class Result(val vocals: File, val instrumental: File, val frames: Long)
    /** [pcm]: estéreo 16 bit LE a [sampleRate]. Escribe los dos stems con el mismo formato y largo. */
    fun separate(context: Context, pcm: File, sampleRate: Int, outDir: File, job: JobHandle): Result = TODO("ia")
}

object AudioToMidi {
    /** Notas (ms, altura) de un audio. Con [monophonic] deja una sola línea melódica (voz solista). */
    fun transcribe(context: Context, pcm: File, channels: Int, sampleRate: Int, monophonic: Boolean, job: JobHandle): List<Note> = TODO("ia")
}
