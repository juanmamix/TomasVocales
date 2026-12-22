package com.juanmamix.tomasvocales.video

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.SystemClock
import android.view.Surface
import java.io.File

/** Cuadro de video disponible en una textura externa. */
internal interface VideoFrame {
    val texture: Int
    val stMatrix: FloatArray
    /** Rotación (grados horarios) a aplicar para ver el video derecho. */
    val rotation: Int
    /** Tamaño del video tal como se ve (ya rotado). */
    val displayWidth: Int
    val displayHeight: Int
    val hasImage: Boolean
    /** true: el video es un lienzo intermedio con las celdas ya en su lugar final. */
    val onCanvas: Boolean get() = false
}

/** Falla de un decodificador. [resources]: el teléfono no da para tantos a la vez (conviene reintentar con menos). */
internal class DecoderTrouble(message: String, cause: Throwable?, val resources: Boolean) : RuntimeException(message, cause)

/** Datos de la pista de video de un archivo, o null si no se puede leer. */
internal class VideoInfo(val format: MediaFormat, val rotation: Int, val width: Int, val height: Int, val durationUs: Long, val firstPtsUs: Long) {
    val displayWidth get() = if (rotation % 180 == 90) height else width
    val displayHeight get() = if (rotation % 180 == 90) width else height

    companion object {
        /** Deja [ex] con la pista de video elegida, al comienzo. */
        fun open(ex: MediaExtractor, file: File): VideoInfo {
            ex.setDataSource(file.absolutePath)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: error("Sin pista de video: ${file.name}")
            ex.selectTrack(track)
            val f = ex.getTrackFormat(track)
            val first = ex.sampleTime
            check(first >= 0) { "Video vacío: ${file.name}" }
            fun int(k: String) = if (f.containsKey(k)) f.getInteger(k) else 0
            val w = int(MediaFormat.KEY_WIDTH); val h = int(MediaFormat.KEY_HEIGHT)
            check(w > 0 && h > 0) { "Video sin tamaño: ${file.name}" }
            val dur = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
            return VideoInfo(f, (int(MediaFormat.KEY_ROTATION) % 360 + 360) % 360, w, h, dur, first)
        }

        fun probe(file: File): VideoInfo? {
            if (!file.isFile || file.length() == 0L) return null
            val ex = MediaExtractor()
            return try { open(ex, file) } catch (e: Exception) { null } finally { ex.release() }
        }
    }
}

/**
 * Decodifica un video hacia una textura externa, a pedido: la textura queda con el último cuadro
 * cuyo tiempo es <= al pedido (contado desde el primer cuadro del archivo). Los cuadros que se
 * saltean se descartan sin dibujarlos. Usar siempre desde el hilo que tiene el contexto GL.
 */
internal class VideoTrackDecoder(file: File, override val texture: Int, frameHandler: Handler, software: Boolean = false) : VideoFrame, AutoCloseable {

    private val extractor = MediaExtractor()
    private val vinfo: VideoInfo
    private var codec: MediaCodec? = null
    private val surfaceTexture: SurfaceTexture
    private val surface: Surface
    private val buf = MediaCodec.BufferInfo()
    private val lock = Object()
    private var available = 0

    override val stMatrix = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    override val rotation get() = vinfo.rotation
    override val displayWidth get() = vinfo.displayWidth
    override val displayHeight get() = vinfo.displayHeight
    override var hasImage = false; private set
    val durationUs get() = vinfo.durationUs

    val software = software || distrustHardware

    private class Out(val index: Int, val ptsUs: Long)

    private var inputDone = false
    private var outputDone = false
    /** Decodificado con tiempo <= al pedido, todavía sin mostrar: puede haber uno mejor. */
    private var candidate: Out? = null
    /** Decodificado con tiempo > al pedido. */
    private var next: Out? = null
    /** Cuadro mandado a la textura que todavía no llegó. */
    private var inFlightUs = NONE
    private var inFlightSince = 0L
    private var lastQueuedUs = NONE
    private var lastSeekUs = 0L
    private var seekPending = false
    private var seekSince = 0L
    /** El cuadro actual sirve para pedidos desde acá en adelante. */
    private var coverFromUs = 0L
    private var positioned = false
    private var lostImages = 0
    private var settledAtUs = NONE
    private var idleSince = 0L
    private var lastCall = 0L

    /** true si la textura ya tiene exactamente el cuadro del último pedido. */
    var settled = false; private set
    var currentPtsUs = NONE; private set

    init {
        var st: SurfaceTexture? = null
        var sf: Surface? = null
        try {
            vinfo = VideoInfo.open(extractor, file)
            val fmt = vinfo.format
            // La rotación la aplicamos nosotros al dibujar: que el decodificador no rote.
            fmt.setInteger(MediaFormat.KEY_ROTATION, 0)
            st = SurfaceTexture(texture)
            st.setOnFrameAvailableListener({ synchronized(lock) { available++; lock.notifyAll() } }, frameHandler)
            sf = Surface(st)
            try {
                codec = create(fmt.getString(MediaFormat.KEY_MIME)!!, this.software)
                codec!!.configure(fmt, sf, null, 0)
                codec!!.start()
            } catch (e: Exception) {
                throw DecoderTrouble("El teléfono no pudo abrir otro decodificador de video (demasiadas tomas a la vez)", e, true)
            }
        } catch (e: Throwable) {
            runCatching { codec?.release() }
            extractor.release()
            sf?.release(); st?.release()
            throw e
        }
        surfaceTexture = st
        surface = sf
    }

    /** Bloquea hasta tener en la textura el cuadro de [timeUs]. */
    fun advanceTo(timeUs: Long) = guard { advance(timeUs, true) }

    /** Sin bloquear: avanza lo que pueda hacia [timeUs]. true si la textura cambió. */
    fun pump(timeUs: Long): Boolean = guard {
        val before = currentPtsUs
        val had = hasImage
        advance(timeUs, false)
        hasImage && (!had || before != currentPtsUs)
    }

    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: MediaCodec.CodecException) {
        val res = e.errorCode == MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE || e.errorCode == MediaCodec.CodecException.ERROR_RECLAIMED
        throw DecoderTrouble("Falló un decodificador de video", e, res)
    } catch (e: IllegalStateException) {
        throw DecoderTrouble("Falló un decodificador de video", e, false)
    } catch (e: IllegalArgumentException) {
        throw DecoderTrouble("Video ilegible", e, false)
    }

    private fun advance(timeUs: Long, block: Boolean) {
        if (inFlightUs != NONE && !latchIfReady()) {
            if (block) awaitImage()
            else if (SystemClock.uptimeMillis() - inFlightSince > 500) inFlightUs = NONE
            else return
        }
        var target = maxOf(timeUs, 0L) + vinfo.firstPtsUs
        if (settled && target == settledAtUs) return
        // Arrastrando la barra llegan pedidos sin parar: terminar un salto antes de empezar otro.
        if (!block && seekPending && SystemClock.uptimeMillis() - seekSince < 700) target = lastSeekUs
        else if (target < coverFromUs || target > maxOf(lastQueuedUs, lastSeekUs) + JUMP_US && !inputDone) seek(target)
        settled = false

        val c = codec!!
        // Entre pedidos muy separados no se puede saber si está trabado.
        val entered = SystemClock.uptimeMillis()
        if (entered - lastCall > 1_000) idleSince = 0L
        lastCall = entered
        while (true) {
            next?.let { n ->
                if (n.ptsUs <= target) {
                    candidate?.let { c.releaseOutputBuffer(it.index, false) }
                    candidate = n
                    next = null
                }
            }
            if (next == null && !outputDone) {
                feed(c)
                val i = c.dequeueOutputBuffer(buf, if (block) 10_000 else 0)
                if (i >= 0) {
                    idleSince = 0L
                    val eos = buf.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (eos) outputDone = true
                    if (eos && buf.size == 0) c.releaseOutputBuffer(i, false) else next = Out(i, buf.presentationTimeUs)
                    continue
                }
                if (i != MediaCodec.INFO_TRY_AGAIN_LATER) continue
                val now = SystemClock.uptimeMillis()
                if (idleSince == 0L) idleSince = now
                else if (now - idleSince > (if (block) STALL_MS else STALL_LIVE_MS)) throw DecoderTrouble("El decodificador de video se trabó", null, false)
                if (!block) {
                    // Reproduciendo, el cuadro es casi seguro el último: mostrarlo ya en vez de esperar al siguiente.
                    // (Y si el teléfono no llega a tiempo real, mostrar algo cada tanto en vez de congelarse.)
                    val k = candidate
                    val late = !seekPending && now - inFlightSince > 250
                    if (k != null && (k.ptsUs > target - 50_000 || late)) { candidate = null; show(k, target, false) }
                    return
                }
                continue
            }
            val best = candidate ?: if (!positioned) next else null
            if (best != null) {
                if (best === candidate) candidate = null else next = null
                show(best, target, block)
            }
            settled = inFlightUs == NONE
            settledAtUs = target
            return
        }
    }

    private fun show(o: Out, target: Long, block: Boolean) {
        codec!!.releaseOutputBuffer(o.index, true)
        inFlightUs = o.ptsUs
        inFlightSince = SystemClock.uptimeMillis()
        coverFromUs = minOf(o.ptsUs, target)
        positioned = true
        seekPending = false
        if (block) awaitImage() else latchIfReady()
    }

    private fun seek(target: Long) {
        extractor.seekTo(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        codec!!.flush()
        candidate = null; next = null
        inputDone = false; outputDone = false
        lastQueuedUs = NONE
        lastSeekUs = target
        coverFromUs = target
        positioned = false
        seekPending = true
        seekSince = SystemClock.uptimeMillis()
    }

    private fun feed(c: MediaCodec) {
        while (!inputDone) {
            val i = c.dequeueInputBuffer(0)
            if (i < 0) return
            val n = extractor.readSampleData(c.getInputBuffer(i)!!, 0)
            if (n < 0) {
                c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputDone = true
            } else {
                lastQueuedUs = maxOf(lastQueuedUs, extractor.sampleTime)
                c.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                extractor.advance()
            }
        }
    }

    private fun latchIfReady(): Boolean {
        synchronized(lock) { if (available == 0) return false; available-- }
        latch()
        return true
    }

    private fun latch() {
        surfaceTexture.updateTexImage()
        surfaceTexture.getTransformMatrix(stMatrix)
        currentPtsUs = inFlightUs
        inFlightUs = NONE
        hasImage = true
    }

    /** Espera el cuadro mandado; si aparece uno viejo que había quedado en la cola, sigue hasta el correcto. */
    private fun awaitImage() {
        val wanted = inFlightUs
        var deadline = SystemClock.uptimeMillis() + 5_000
        var got = false
        while (true) {
            val ready = synchronized(lock) {
                while (available == 0) {
                    val left = deadline - SystemClock.uptimeMillis()
                    if (left <= 0) break
                    lock.wait(left)
                }
                if (available > 0) { available--; true } else false
            }
            if (!ready) break
            latch(); got = true
            if (surfaceTexture.timestamp / 1000 >= wanted - 1) break
            deadline = SystemClock.uptimeMillis() + 60 // marcas de tiempo raras: no esperar de más
        }
        inFlightUs = NONE
        currentPtsUs = wanted
        if (got) lostImages = 0
        else if (++lostImages >= 2) throw DecoderTrouble("El decodificador no entregó imágenes", null, false)
    }

    override fun close() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { extractor.release() }
        surface.release()
        surfaceTexture.release()
    }

    companion object {
        private const val NONE = Long.MIN_VALUE / 4
        private const val JUMP_US = 1_500_000L
        private const val STALL_MS = 12_000L
        private const val STALL_LIVE_MS = 4_000L

        /** El decodificador del fabricante se trabó con un video que el de Android sí pudo leer: no insistir. */
        @Volatile var distrustHardware = false

        private fun create(mime: String, software: Boolean): MediaCodec {
            if (software) {
                // isSoftwareOnly no alcanza: hay fabricantes que no lo declaran bien. Primero los de Android.
                val names = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                    .filter { !it.isEncoder && !it.isAlias && it.supportedTypes.any { t -> t.equals(mime, true) } }
                    .sortedBy { if (it.name.startsWith("c2.android.") || it.name.startsWith("OMX.google.")) 0 else if (it.isSoftwareOnly) 1 else 2 }
                names.firstOrNull()?.let { return MediaCodec.createByCodecName(it.name) }
            }
            return MediaCodec.createDecoderByType(mime)
        }
    }
}
