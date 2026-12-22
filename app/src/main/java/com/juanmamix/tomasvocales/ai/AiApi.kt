package com.juanmamix.tomasvocales.ai

import ai.onnxruntime.OrtException
import android.app.ActivityManager
import android.content.Context
import com.juanmamix.tomasvocales.data.Note
import com.juanmamix.tomasvocales.jobs.JobHandle
import java.io.File

// Fachadas para Android. El núcleo (MdxSeparator, BasicPitch, Melody…) no depende de android.* y se prueba en la JVM.

enum class AiModel { SEPARATION, TRANSCRIPTION }

/** Modelos: el chico (transcripción) viene en el APK; el grande (separación) se baja una vez, con verificación SHA-256. */
object ModelStore {
    internal const val SEPARATION_SHA = "f4f365207c56deb115bceedff3ad8fe98a751c745f9e370cecec6226b8b47184"
    private const val SEPARATION_BYTES = 29_704_436L
    private const val TRANSCRIPTION_ASSET = "basic_pitch.onnx"
    internal val separation = ModelDownload(
        "https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/UVR_MDXNET_9482.onnx", SEPARATION_BYTES, SEPARATION_SHA,
    )

    private fun file(context: Context, m: AiModel) = File(context.filesDir, "models/" + if (m == AiModel.SEPARATION) "uvr_mdxnet_9482.onnx" else TRANSCRIPTION_ASSET)

    fun isReady(context: Context, m: AiModel): Boolean = m == AiModel.TRANSCRIPTION || separation.isReady(file(context, m))

    fun downloadBytes(m: AiModel): Long = if (m == AiModel.SEPARATION) SEPARATION_BYTES else 0

    /** Bloqueante, reanudable, cancelable. */
    @Synchronized
    fun ensure(context: Context, m: AiModel, job: JobHandle): File {
        val f = file(context, m)
        if (m == AiModel.SEPARATION) return separation.ensure(f, job)
        val bytes = context.assets.open(TRANSCRIPTION_ASSET).use { it.readBytes() }
        if (f.length() != bytes.size.toLong()) {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            noSpaceAware { tmp.writeBytes(bytes) }
            if (!tmp.renameTo(f)) throw AiException("No se pudo guardar el modelo")
        }
        return f
    }

    /** Borra lo descargado (también una descarga a medias). El de transcripción es parte de la app. */
    fun delete(context: Context, m: AiModel) {
        val f = file(context, m)
        f.delete(); File(f.path + ".part").delete()
    }
}

object StemSeparator {
    class Result(val vocals: File, val instrumental: File, val frames: Long)

    /**
     * [pcm]: estéreo 16 bit LE a [sampleRate]. Escribe los dos stems (vocals.pcm e instrumental.pcm en [outDir]) con el
     * mismo formato y largo; sumados dan la mezcla original. Si falta el modelo lo descarga (15 % inicial del avance).
     */
    fun separate(context: Context, pcm: File, sampleRate: Int, outDir: File, job: JobHandle): Result {
        val ready = ModelStore.isReady(context, AiModel.SEPARATION)
        val model = ModelStore.ensure(context, AiModel.SEPARATION, if (ready) job else job.part(0f, .15f))
        val load = {
            val bytes = model.readBytes()
            if (sha256(bytes) != ModelStore.SEPARATION_SHA) {
                model.delete()
                throw AiException("El modelo está dañado. Volvé a intentar para descargarlo de nuevo.")
            }
            bytes
        }
        val r = MdxSeparator(MdxParams.MDX_9482, load).separate(pcm, sampleRate, outDir, blockSizes(context), if (ready) job else job.part(.15f, 1f))
        return Result(r.vocals, r.instrumental, r.frames)
    }

    /** Bloques de 6 s si sobra memoria (~400 MB de pico); si no, de 3 s (~300 MB) con una pérdida mínima de calidad. */
    private fun blockSizes(context: Context): List<Int> {
        val am = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return if (!am.isLowRamDevice && !info.lowMemory && info.availMem - info.threshold > 900_000_000) listOf(256, 128) else listOf(128)
    }
}

object AudioToMidi {
    /** Notas (ms, altura) de un audio. Con [monophonic] deja una sola línea melódica (voz solista). */
    fun transcribe(context: Context, pcm: File, channels: Int, sampleRate: Int, monophonic: Boolean, job: JobHandle): List<Note> {
        val model = ModelStore.ensure(context, AiModel.TRANSCRIPTION, job).readBytes()
        return try {
            Transcriber(model).transcribe(pcm, channels, sampleRate, monophonic, job)
        } catch (e: OrtException) {
            throw AiException("No se pudieron detectar las notas en este teléfono", e)
        }
    }
}

/** Tramo [from]..[to] del avance de un trabajo más grande. */
internal fun JobHandle.part(from: Float, to: Float) = JobHandle(
    { f, label -> progress(from + f * (to - from), label) },
    { checkActive(); true },
)
