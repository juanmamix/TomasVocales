package com.juanmamix.tomasvocales.video

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer

/** Encoder H.264 concreto (por nombre) con un tamaño que ese encoder acepta. */
internal data class EncoderSpec(
    val codec: String, val width: Int, val height: Int, val bitrate: Int, val gop: Float = 1f,
    /** Hay encoders que solo aceptan 1920×1088 acostado: se codifica girado y el MP4 lleva la rotación anotada. */
    val turned: Boolean = false,
    val maxBitrate: Int = Int.MAX_VALUE,
    /**
     * Videos que solo leemos nosotros (tandas, copias livianas): BT.601. Hay teléfonos cuya GPU convierte siempre
     * con esa matriz, ignorando la que dice el archivo, y con BT.709 cada pasada correría los colores un poco más.
     */
    val internal: Boolean = false,
) {
    fun format(): MediaFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, if (turned) height else width, if (turned) width else height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, minOf(bitrate, maxBitrate))
        setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
        setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, gop)
        setInteger(MediaFormat.KEY_COLOR_STANDARD, if (internal) MediaFormat.COLOR_STANDARD_BT601_NTSC else MediaFormat.COLOR_STANDARD_BT709)
        setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
        setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
    }

    companion object {
        /** Primer encoder que de verdad arranca con uno de los [sizes] (en orden de preferencia). */
        fun choose(sizes: List<Pair<Int, Int>>, gop: Float = 1f, internal: Boolean = false, bitrate: (Int, Int) -> Int): EncoderSpec {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val all = list.codecInfos.filter { c -> c.isEncoder && !c.isAlias && c.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
            var last: Exception? = null
            for ((w, h) in sizes) for (turned in if (h > w) listOf(false, true) else listOf(false)) {
                val cw = if (turned) h else w; val ch = if (turned) w else h
                val plain = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, cw, ch)
                val fit = all.filter { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities?.isSizeSupported(cw, ch) == true }.map { it.name }
                val names = (listOfNotNull(list.findEncoderForFormat(plain)) + fit).distinct()
                for (name in names) {
                    val top = all.firstOrNull { it.name == name }?.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)?.videoCapabilities?.bitrateRange?.upper
                    val spec = EncoderSpec(name, w, h, bitrate(w, h), gop, turned, top ?: Int.MAX_VALUE, internal)
                    try {
                        val c = MediaCodec.createByCodecName(name)
                        try { c.configure(spec.format(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) } finally { c.release() }
                        return spec
                    } catch (e: Exception) {
                        Log.w("EncoderSpec", "$name no acepta $cw×$ch", e)
                        last = e
                    }
                }
            }
            throw IllegalStateException("El teléfono no tiene un codificador de video disponible", last)
        }
    }
}

/** MP4 en construcción: el audio (ya codificado) se intercala con el video a medida que llega. */
internal class Mp4Writer private constructor(private val muxer: MediaMuxer, private val audio: EncodedTrack?) : AutoCloseable {
    constructor(file: File, audio: EncodedTrack? = null) : this(MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4), audio)
    constructor(fd: FileDescriptor, audio: EncodedTrack? = null) : this(MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4), audio)

    private var started = false
    private var stopped = false
    private var videoTrack = -1
    private var audioTrack = -1
    private var audioIndex = 0
    private var videoSamples = 0
    private val info = MediaCodec.BufferInfo()

    /** Antes de empezar: cuánto hay que girar el video (grados horarios) para verlo derecho. */
    fun rotation(degrees: Int) = muxer.setOrientationHint(degrees)

    fun start(videoFormat: MediaFormat) {
        check(!started) { "El codificador cambió de formato a mitad del video" }
        videoTrack = muxer.addTrack(videoFormat)
        if (audio != null) audioTrack = muxer.addTrack(audio.format)
        muxer.start()
        started = true
    }

    fun video(data: ByteBuffer, sample: MediaCodec.BufferInfo) {
        check(started) { "Llegó video antes que su formato" }
        audioUpTo(sample.presentationTimeUs)
        muxer.writeSampleData(videoTrack, data, sample)
        videoSamples++
    }

    private fun audioUpTo(ptsUs: Long) {
        val list = audio?.samples ?: return
        while (audioIndex < list.size && list[audioIndex].ptsUs <= ptsUs) {
            val s = list[audioIndex++]
            info.set(0, s.data.size, s.ptsUs, MediaCodec.BUFFER_FLAG_KEY_FRAME)
            muxer.writeSampleData(audioTrack, ByteBuffer.wrap(s.data), info)
        }
    }

    /** Cierra el archivo; si no se pudo completar, lanza. */
    fun finish() {
        check(started && videoSamples > 0) { "No se generó ningún cuadro de video" }
        audioUpTo(Long.MAX_VALUE)
        stopped = true
        muxer.stop()
    }

    override fun close() {
        if (started && !stopped) runCatching { muxer.stop() }
        runCatching { muxer.release() }
    }
}

/** Lo que necesita quien dibuja una pasada: GL listo, un hilo para avisos de cuadros, y dónde anotar lo que hay que cerrar. */
internal class PassScope(val compositor: Compositor, val handler: Handler, private val closers: ArrayDeque<AutoCloseable>) {
    fun <T : AutoCloseable> own(x: T): T { closers.addFirst(x); return x }
}

/**
 * Codifica [frames] cuadros a 30 fps constantes. [setup] abre las fuentes y devuelve la función que dibuja
 * cada cuadro. Bloqueante; libera todo aunque falle a mitad de la preparación, y propaga cualquier error.
 */
internal fun encodeVideo(
    context: Context?, spec: EncoderSpec, writer: Mp4Writer, frames: Int,
    onFrame: (Int) -> Unit, setup: (PassScope) -> (Int) -> Unit,
) {
    val closers = ArrayDeque<AutoCloseable>()
    fun <T : AutoCloseable> own(x: T): T { closers.addFirst(x); return x }
    try {
        val thread = HandlerThread("cuadros").apply { start() }
        own(AutoCloseable { thread.quitSafely() })
        val encoder = MediaCodec.createByCodecName(spec.codec)
        own(AutoCloseable { runCatching { encoder.stop() }; encoder.release() })
        encoder.configure(spec.format(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input = encoder.createInputSurface()
        own(AutoCloseable { input.release() })
        encoder.start()
        val egl = own(EglCore())
        egl.attach(input)
        val compositor = own(Compositor(context, spec.width, spec.height, spec.turned))
        if (spec.turned) writer.rotation(90)
        val draw = setup(PassScope(compositor, Handler(thread.looper), closers))
        val drain = Drain(encoder, writer)
        for (i in 0 until frames) {
            onFrame(i)
            drain.available()
            draw(i)
            egl.setPresentationTime(i * 1_000_000_000L / FPS)
            check(egl.swapBuffers()) { "No se pudo entregar un cuadro al codificador" }
        }
        encoder.signalEndOfInputStream()
        drain.toEnd { onFrame(frames) }
        writer.finish()
    } finally {
        closers.forEach { c -> runCatching { c.close() }.onFailure { Log.w("VideoPass", "Al liberar", it) } }
    }
}

private class Drain(private val encoder: MediaCodec, private val writer: Mp4Writer) {
    private val info = MediaCodec.BufferInfo()

    fun available() { while (step(0) != Step.NOTHING) Unit }

    fun toEnd(tick: () -> Unit) {
        var last = SystemClock.uptimeMillis()
        while (true) {
            tick()
            when (step(20_000)) {
                Step.END -> return
                Step.SOMETHING -> last = SystemClock.uptimeMillis()
                Step.NOTHING -> check(SystemClock.uptimeMillis() - last < 30_000) { "El codificador de video no terminó" }
            }
        }
    }

    private enum class Step { NOTHING, SOMETHING, END }

    private fun step(timeoutUs: Long): Step {
        val i = encoder.dequeueOutputBuffer(info, timeoutUs)
        if (i == MediaCodec.INFO_TRY_AGAIN_LATER) return Step.NOTHING
        if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { writer.start(encoder.outputFormat); return Step.SOMETHING }
        if (i < 0) return Step.SOMETHING
        val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
            val buf = encoder.getOutputBuffer(i)!!
            buf.position(info.offset); buf.limit(info.offset + info.size)
            writer.video(buf, info)
        }
        encoder.releaseOutputBuffer(i, false)
        return if (end) Step.END else Step.SOMETHING
    }
}

/** Fuente que se arregla sola: si un decodificador falla por el archivo, prueba uno por software; si tampoco, queda muerta. */
internal class SafeSource(private val file: File, private val scope: PassScope, private var software: Boolean, override val onCanvas: Boolean = false,
    /** false: último intento, ya no hay con menos decodificadores; arreglarse como se pueda. */
    private val canRetry: Boolean = true) : VideoFrame, AutoCloseable {
    override val texture = scope.compositor.newVideoTexture()
    private var dec: VideoTrackDecoder? = null
    var dead = false; private set

    init {
        // Falta de recursos → que lo sepa quien arma el plan. Archivo ilegible → placa.
        try { dec = VideoTrackDecoder(file, texture, scope.handler, software) }
        catch (e: DecoderTrouble) { if (e.resources && !software && canRetry) throw e; fallBack(e) }
        catch (e: Exception) { die(e) }
    }

    fun advanceTo(timeUs: Long) {
        if (dead) return
        // Otra fuente ya comprobó que el decodificador del fabricante se traba: no esperar a que pase de nuevo.
        if (VideoTrackDecoder.distrustHardware && dec?.software == false && !hasImage) fallBack(null)
        if (dead) return
        try { dec!!.advanceTo(timeUs) }
        catch (e: DecoderTrouble) {
            if (e.resources && !software && canRetry) throw e
            fallBack(e)
            if (!dead) try { dec!!.advanceTo(timeUs); if (e.cause == null) VideoTrackDecoder.distrustHardware = true } catch (e2: DecoderTrouble) { die(e2) }
        }
    }

    private fun fallBack(e: Exception?) {
        dec?.close(); dec = null
        if (software) return die(e)
        software = true
        try { dec = VideoTrackDecoder(file, texture, scope.handler, true) } catch (e2: Exception) { die(e2) }
    }

    private fun die(e: Exception?) {
        Log.w("SafeSource", "Video inutilizable: ${file.name}", e)
        dec?.close(); dec = null
        dead = true
    }

    override val stMatrix get() = dec!!.stMatrix
    override val rotation get() = dec!!.rotation
    override val displayWidth get() = dec!!.displayWidth
    override val displayHeight get() = dec!!.displayHeight
    override val hasImage get() = dec?.hasImage == true
    override fun close() { dec?.close(); dec = null }
}
