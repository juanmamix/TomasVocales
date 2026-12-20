package com.juanmamix.tomasvocales.video

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.view.Surface
import java.io.File

/**
 * Decodifica el video de una toma hacia una textura externa, cuadro a cuadro y a pedido:
 * [advanceTo] deja en la textura el último cuadro con tiempo <= al pedido.
 * Debe usarse siempre desde el hilo que tiene el contexto GL.
 */
class VideoTrackDecoder(file: File, private val texId: Int, frameHandler: Handler) {

    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private val surfaceTexture = SurfaceTexture(texId)
    private val surface: Surface
    private val info = MediaCodec.BufferInfo()
    private val lock = Object()
    private var frameAvailable = false

    val stMatrix = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    /** Rotación (grados horarios) a aplicar para ver el video derecho. */
    val rotation: Int
    /** Tamaño del video tal como se ve (ya rotado). */
    val displayWidth: Int
    val displayHeight: Int
    val durationUs: Long

    private var inputDone = false
    private var outputDone = false
    private var pendingIndex = -1
    private var pendingPts = 0L
    /** Tiempo del cuadro que está en la textura (-1 = todavía ninguno). */
    var currentPtsUs = -1L; private set

    init {
        extractor.setDataSource(file.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: error("La toma no tiene video: ${file.name}")
        extractor.selectTrack(track)
        val fmt = extractor.getTrackFormat(track)
        rotation = if (fmt.containsKey(MediaFormat.KEY_ROTATION)) ((fmt.getInteger(MediaFormat.KEY_ROTATION) % 360) + 360) % 360 else 0
        // La rotación la aplicamos nosotros al dibujar: que el decodificador no rote.
        fmt.setInteger(MediaFormat.KEY_ROTATION, 0)
        val w = fmt.getInteger(MediaFormat.KEY_WIDTH)
        val h = fmt.getInteger(MediaFormat.KEY_HEIGHT)
        if (rotation == 90 || rotation == 270) { displayWidth = h; displayHeight = w } else { displayWidth = w; displayHeight = h }
        durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L

        surfaceTexture.setOnFrameAvailableListener({
            synchronized(lock) { frameAvailable = true; lock.notifyAll() }
        }, frameHandler)
        surface = Surface(surfaceTexture)
        codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(fmt, surface, null, 0)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw IllegalStateException("El teléfono no pudo abrir otro decodificador de video (demasiadas tomas a la vez)", e)
        }
    }

    val texture get() = texId

    /** Deja en la textura el último cuadro con tiempo <= [targetUs] (como mínimo, el primero). */
    fun advanceTo(targetUs: Long) {
        var idle = 0
        while (true) {
            if (pendingIndex < 0) {
                if (outputDone) return
                feedInput()
                val idx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (++idle > 300) { outputDone = true; return } // 3 s sin salida: dar por terminado
                        continue
                    }
                    idx < 0 -> continue // cambio de formato, etc.
                    else -> {
                        idle = 0
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (eos) outputDone = true
                        if (info.size == 0 && eos) {
                            codec.releaseOutputBuffer(idx, false)
                            return
                        }
                        pendingIndex = idx
                        pendingPts = info.presentationTimeUs
                    }
                }
            }
            if (currentPtsUs < 0 || pendingPts <= targetUs) {
                codec.releaseOutputBuffer(pendingIndex, true)
                pendingIndex = -1
                awaitFrame()
                surfaceTexture.updateTexImage()
                surfaceTexture.getTransformMatrix(stMatrix)
                currentPtsUs = pendingPts
            } else {
                return
            }
        }
    }

    private fun feedInput() {
        while (!inputDone) {
            val i = codec.dequeueInputBuffer(0)
            if (i < 0) return
            val buf = codec.getInputBuffer(i)!!
            val n = extractor.readSampleData(buf, 0)
            if (n < 0) {
                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputDone = true
            } else {
                codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                extractor.advance()
            }
        }
    }

    private fun awaitFrame() {
        synchronized(lock) {
            val deadline = System.currentTimeMillis() + 2500
            while (!frameAvailable) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                lock.wait(left)
            }
            frameAvailable = false
        }
    }

    fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { extractor.release() }
        surface.release()
        surfaceTexture.release()
    }
}
