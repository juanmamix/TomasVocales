package com.juanmamix.tomasvocales.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import com.juanmamix.tomasvocales.jobs.JobHandle
import kotlinx.coroutines.CancellationException
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Sesiones de ONNX Runtime con la memoria acotada para un teléfono. */
internal object Ort {
    val env: OrtEnvironment get() = OrtEnvironment.getEnvironment()

    fun session(model: ByteArray, threads: Int = minOf(4, Runtime.getRuntime().availableProcessors())): OrtSession =
        OrtSession.SessionOptions().use { o ->
            // Sin esto el pico de memoria es entre 2 y 3 veces mayor.
            o.setCPUArenaAllocator(false)
            o.setMemoryPatternOptimization(false)
            o.setIntraOpNumThreads(threads)
            env.createSession(model, o)
        }

    private val turn = ReentrantLock()

    /** Un trabajo de IA por vez: dos juntos duplicarían la memoria y no irían más rápido. */
    fun <T> exclusive(job: JobHandle, block: () -> T): T {
        if (!turn.tryLock()) {
            job.progress(0f, "Esperando a que termine otro análisis…")
            while (!turn.tryLock(200, TimeUnit.MILLISECONDS)) job.checkActive()
        }
        try { return block() } finally { turn.unlock() }
    }

    /** Corre [block] pudiendo cortar la inferencia en curso si cancelan el trabajo. */
    fun <T> cancellable(job: JobHandle, block: (OrtSession.RunOptions) -> T): T = OrtSession.RunOptions().use { ro ->
        var cancelled: CancellationException? = null
        val watcher = thread(name = "ia-cancelar", isDaemon = true) {
            try {
                while (true) { Thread.sleep(200); job.checkActive() }
            } catch (_: InterruptedException) {
            } catch (e: CancellationException) {
                cancelled = e
                ro.setTerminate(true)
            }
        }
        try {
            block(ro)
        } catch (e: OrtException) {
            throw cancelled ?: e
        } finally {
            // join: ro no se puede cerrar mientras el vigía lo pueda usar.
            watcher.interrupt()
            watcher.join()
        }
    }
}

/** Parámetros de un MDX-Net según la tabla oficial de UVR (no salen del archivo ONNX). */
internal class MdxParams(val nFft: Int, val dimF: Int, val compensate: Float) {
    companion object {
        /** UVR_MDXNET_9482: predice la voz hasta 14,7 kHz (2048 de las 3073 bandas). */
        val MDX_9482 = MdxParams(6144, 2048, 1.035f)
    }
}

/** Una sesión de MDX-Net: bloque estéreo de 44,1 kHz → la voz de ese bloque. */
internal class MdxModel(private val p: MdxParams, private val session: OrtSession, frames: Int) {
    val stft = MdxStft(p.nFft, HOP, p.dimF, frames)
    private val shape = longArrayOf(1, 4, p.dimF.toLong(), frames.toLong())
    private val data = FloatArray(stft.tensorSize)
    private val inBuf = direct(stft.tensorSize)
    private val outBuf = direct(stft.tensorSize)
    private val inName = session.inputNames.first()
    private val outName = session.outputNames.first()

    fun run(left: FloatArray, right: FloatArray, outL: FloatArray, outR: FloatArray, job: JobHandle) {
        stft.forward(left, right, data)
        for (c in 0 until 4) data.fill(0f, c * p.dimF * stft.frames, (c * p.dimF + 3) * stft.frames) // como UVR: sin las 3 bandas más graves
        inBuf.clear(); inBuf.put(data); inBuf.rewind()
        outBuf.clear()
        OnnxTensor.createTensor(Ort.env, inBuf, shape).use { x ->
            OnnxTensor.createTensor(Ort.env, outBuf, shape).use { y ->
                Ort.cancellable(job) { ro -> session.run(mapOf(inName to x), emptySet(), mapOf(outName to y), ro).close() }
            }
        }
        outBuf.rewind(); outBuf.get(data)
        stft.inverse(data, outL, outR)
    }

    companion object {
        const val RATE = 44100
        const val HOP = 1024
        private fun direct(n: Int): FloatBuffer = ByteBuffer.allocateDirect(4 * n).order(ByteOrder.nativeOrder()).asFloatBuffer()

        /**
         * El modelo original viene con el tiempo fijo en 256 cuadros. En los bytes del ONNX cambia esa dimensión
         * (`dim_value: 256`) por una libre (`dim_param: "T"`), que ocupa lo mismo. La salida es idéntica, el pico de
         * memoria baja a la mitad y se puede usar un bloque más corto. Modifica [model]; false si no encuentra lo esperado.
         */
        fun freeTimeAxis(model: ByteArray): Boolean {
            val fixed = byteArrayOf(0x0a, 3, 8, 0x80.toByte(), 2)
            val free = byteArrayOf(0x0a, 3, 0x12, 1, 'T'.code.toByte())
            val at = ArrayList<Int>()
            var i = maxOf(0, model.size - 1024) // la entrada y la salida del grafo están al final
            while (i <= model.size - fixed.size) {
                if (fixed.indices.all { model[i + it] == fixed[it] }) { at += i; i += fixed.size } else i++
            }
            if (at.size != 2) return false
            at.forEach { free.copyInto(model, it) }
            return true
        }
    }
}

/** Separación completa de un archivo, por bloques y con memoria acotada: no depende del largo de la canción. */
internal class MdxSeparator(private val params: MdxParams, private val loadModel: () -> ByteArray) {
    class Stems(val vocals: File, val instrumental: File, val frames: Long)

    /** [frames]: cuadros por bloque a probar, en orden de preferencia. */
    fun separate(pcm: File, sampleRate: Int, outDir: File, frames: List<Int>, job: JobHandle): Stems {
        require(sampleRate in 8000..192000) { "Frecuencia de muestreo no soportada: $sampleRate" }
        outDir.mkdirs()
        if (outDir.usableSpace in 1 until 2 * pcm.length() + 10_000_000L) throw NoSpaceException()
        val voc = File(outDir, "vocals.pcm"); val ins = File(outDir, "instrumental.pcm")
        val vocTmp = File(outDir, "vocals.pcm.tmp"); val insTmp = File(outDir, "instrumental.pcm.tmp")
        try {
            val n = Ort.exclusive(job) { attempts(frames, job) { model -> process(model, pcm, sampleRate, vocTmp, insTmp, job) } }
            voc.delete(); ins.delete()
            check(vocTmp.renameTo(voc) && insTmp.renameTo(ins)) { "No se pudieron guardar las pistas separadas" }
            return Stems(voc, ins, n)
        } finally {
            vocTmp.delete(); insTmp.delete()
        }
    }

    /** Prueba con el eje de tiempo libre y, si ONNX Runtime no puede, con el modelo tal como vino. */
    private fun attempts(frames: List<Int>, job: JobHandle, block: (MdxModel) -> Long): Long {
        var last: Throwable? = null
        for ((t, patch) in frames.map { it to true } + (256 to false)) {
            job.progress(0f, "Preparando la separación…")
            try {
                (open(patch) ?: continue).use { return block(MdxModel(params, it, t)) }
            } catch (e: OrtException) {
                last = e
            } catch (e: OutOfMemoryError) {
                last = e
            }
        }
        throw IllegalStateException("No se pudo separar la canción en este teléfono", last)
    }

    private fun open(patch: Boolean): OrtSession? {
        val bytes = loadModel()
        return if (patch && !MdxModel.freeTimeAxis(bytes)) null else Ort.session(bytes)
    }

    private fun process(model: MdxModel, pcm: File, rate: Int, voc: File, ins: File, job: JobHandle): Long =
        PcmReader(pcm, 2).use { mix ->
            val peak = mix.peak(job::checkActive)
            StemWriter(mix, voc, ins).use { out ->
                if (peak == 0) out.silence() else blocks(model, Mix44(mix, rate, 1f / peak), RateSink(rate, mix.frames, peak * params.compensate, out), job)
            }
            mix.frames
        }

    private fun blocks(model: MdxModel, mix: Mix44, sink: RateSink, job: JobHandle) {
        val chunk = model.stft.chunk
        val trim = params.nFft / 2 // en los bordes la STFT inventa contexto: se descarta
        val usable = chunk - 2 * trim
        val step = usable - FADE
        val l = FloatArray(chunk); val r = FloatArray(chunk); val yl = FloatArray(chunk); val yr = FloatArray(chunk)
        val tailL = FloatArray(FADE); val tailR = FloatArray(FADE)
        val total = maxOf(1L, (mix.frames + step - 1) / step)
        val t0 = System.nanoTime()
        for (k in 0 until total) {
            val eta = if (k < 2) "" else remaining((System.nanoTime() - t0) / 1e9 / k * (total - k))
            job.progress(k.toFloat() / total, "Separando la voz$eta")
            val s = k * step
            mix.read(s - trim, chunk, l, r)
            model.run(l, r, yl, yr, job)
            if (k > 0) for (i in 0 until FADE) { // fundido entre bloques, para que no haya clics en la unión
                val w = (i + .5f) / FADE
                yl[trim + i] = tailL[i] * (1 - w) + yl[trim + i] * w
                yr[trim + i] = tailR[i] * (1 - w) + yr[trim + i] * w
            }
            System.arraycopy(yl, trim + step, tailL, 0, FADE); System.arraycopy(yr, trim + step, tailR, 0, FADE)
            sink.push(yl, yr, trim, minOf(step.toLong(), mix.frames - s).toInt())
        }
        sink.finish()
        job.progress(1f, "Voz separada")
    }

    /** La mezcla a 44,1 kHz por posición, escalada. */
    private class Mix44(private val pcm: PcmReader, rate: Int, private val gain: Float) {
        private val rs = if (rate == MdxModel.RATE) null else Resampler(rate, MdxModel.RATE)
        val frames = if (rs == null) pcm.frames else (pcm.frames * MdxModel.RATE + rate - 1) / rate
        private var raw = ShortArray(0)
        private var srcL = FloatArray(0)
        private var srcR = FloatArray(0)

        fun read(start: Long, count: Int, l: FloatArray, r: FloatArray) {
            if (rs == null) { load(start, count, l, r); return }
            // Antes del cero hay silencio; el remuestreo trabaja solo con posiciones positivas.
            val skip = minOf(count.toLong(), maxOf(0L, -start)).toInt()
            l.fill(0f, 0, skip); r.fill(0f, 0, skip)
            if (skip == count) return
            val n = start + skip; val c = count - skip
            val a = rs.firstInput(n); val len = (rs.firstInput(n + c - 1) + 2 * rs.half - a).toInt()
            if (srcL.size < len) { srcL = FloatArray(len + 16); srcR = FloatArray(len + 16) }
            load(a, len, srcL, srcR)
            rs.process(n, c, srcL, a, l, skip); rs.process(n, c, srcR, a, r, skip)
        }

        private fun load(start: Long, count: Int, l: FloatArray, r: FloatArray) {
            if (raw.size < 2 * count) raw = ShortArray(2 * count + 32)
            pcm.read(start, count, raw)
            for (i in 0 until count) { l[i] = raw[2 * i] * gain; r[i] = raw[2 * i + 1] * gain }
        }
    }

    /** Recibe la voz a 44,1 kHz en orden y la entrega a la frecuencia original, exactamente [frames] cuadros. */
    private class RateSink(rate: Int, private val frames: Long, private val gain: Float, private val out: StemWriter) {
        private val rs = if (rate == MdxModel.RATE) null else Resampler(MdxModel.RATE, rate)
        private var bufL = FloatArray(0); private var bufR = FloatArray(0)
        private var base = -(rs?.half ?: 0).toLong() // muestra de 44,1 kHz que está en buf[0]
        private var size = rs?.half ?: 0 // arranca con el silencio anterior al cero
        private var next = 0L
        private var dl = FloatArray(0); private var dr = FloatArray(0)

        init { bufL = FloatArray(size); bufR = FloatArray(size) }

        fun push(l: FloatArray, r: FloatArray, at: Int, count: Int) {
            if (rs == null) { out.write(l, r, at, count, gain); next += count; return }
            if (bufL.size < size + count) { bufL = bufL.copyOf(size + count); bufR = bufR.copyOf(size + count) }
            System.arraycopy(l, at, bufL, size, count); System.arraycopy(r, at, bufR, size, count)
            size += count
            // Todas las salidas cuyo filtro ya entra entero en lo recibido.
            var n = ((base + size - rs.half) * rs.to / rs.from + 1).coerceIn(next, frames)
            while (n > next && rs.firstInput(n - 1) + 2 * rs.half > base + size) n--
            emit((n - next).toInt())
            val drop = (rs.firstInput(next) - base).coerceIn(0, size.toLong()).toInt()
            System.arraycopy(bufL, drop, bufL, 0, size - drop); System.arraycopy(bufR, drop, bufR, 0, size - drop)
            size -= drop; base += drop
        }

        fun finish() {
            if (rs != null && next < frames) {
                val need = (rs.firstInput(frames - 1) + 2 * rs.half - base).toInt()
                if (need > bufL.size) { bufL = bufL.copyOf(need); bufR = bufR.copyOf(need) }
                if (need > size) { bufL.fill(0f, size, need); bufR.fill(0f, size, need); size = need }
                emit((frames - next).toInt())
            }
            check(next == frames) { "Largo inesperado: $next de $frames" }
        }

        private fun emit(count: Int) {
            if (count == 0) return
            if (dl.size < count) { dl = FloatArray(count); dr = FloatArray(count) }
            rs!!.process(next, count, bufL, base, dl); rs.process(next, count, bufR, base, dr)
            out.write(dl, dr, 0, count, gain)
            next += count
        }
    }

    /** Escribe la voz y lo que queda. Voz + instrumental da la mezcla original, muestra por muestra. */
    private class StemWriter(private val mix: PcmReader, voc: File, ins: File) : AutoCloseable {
        private val v = BufferedOutputStream(FileOutputStream(voc), 1 shl 16)
        private val i = BufferedOutputStream(FileOutputStream(ins), 1 shl 16)
        private var pos = 0L
        private var raw = ShortArray(0)
        private var bv = ByteArray(0); private var bi = ByteArray(0)

        fun write(l: FloatArray, r: FloatArray, at: Int, count: Int, gain: Float) = noSpaceAware {
            if (raw.size < 2 * count) { raw = ShortArray(2 * count); bv = ByteArray(4 * count); bi = ByteArray(4 * count) }
            mix.read(pos, count, raw)
            for (k in 0 until 2 * count) {
                val m = raw[k].toInt()
                val x = (if (k and 1 == 0) l else r)[at + (k shr 1)] * gain
                // El recorte deja espacio para que el resto también entre en 16 bit.
                val a = (if (x.isNaN()) 0 else x.roundToInt()).coerceIn(maxOf(-32768, m - 32767), minOf(32767, m + 32768))
                val b = m - a
                bv[2 * k] = a.toByte(); bv[2 * k + 1] = (a shr 8).toByte()
                bi[2 * k] = b.toByte(); bi[2 * k + 1] = (b shr 8).toByte()
            }
            v.write(bv, 0, 4 * count); i.write(bi, 0, 4 * count)
            pos += count
        }

        fun silence() {
            val z = FloatArray(PcmReader.BLOCK)
            while (pos < mix.frames) write(z, z, 0, minOf(z.size.toLong(), mix.frames - pos).toInt(), 0f)
        }

        override fun close() = noSpaceAware { v.use { i.close() } }
    }

    companion object {
        /** Muestras de fundido entre bloques (23 ms). */
        private const val FADE = 1024

        private fun remaining(seconds: Double): String {
            val m = (seconds / 60).roundToInt()
            return when { m < 1 -> " · falta menos de 1 min"; m == 1 -> " · falta 1 min"; else -> " · faltan $m min" }
        }
    }
}

internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
internal fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
