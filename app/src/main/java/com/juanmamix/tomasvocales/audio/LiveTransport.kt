package com.juanmamix.tomasvocales.audio

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object Transports {
    fun create(context: Context, sampleRate: Int, lengthFrames: Long, tracks: List<MixTrack>, reverb: Float = 0f, reverbSize: Float = 0.6f): Transport =
        LiveTransport(context.applicationContext, sampleRate, lengthFrames, tracks, reverb, reverbSize)
}

/**
 * Cada play/seek abre una [Session] nueva (mezclador + salida propios) y la anterior se apaga sola: no
 * hay que esperar a ningún hilo ni limpiar buffers, y las marcas de tiempo siempre arrancan de cero.
 */
internal class LiveTransport(
    private val context: Context,
    override val sampleRate: Int,
    private val lengthFrames: Long,
    override val tracks: List<MixTrack>,
    @Volatile private var wet: Float,
    @Volatile private var size: Float,
) : Transport {

    private inner class Session(val from: Long, loop: MixEngine.Loop?) {
        /** Se crea en el hilo de audio (abre archivos) y lo cierra ese mismo hilo. */
        @Volatile var engine: MixEngine? = null
        @Volatile private var pendingLoop = loop
        val latency = Routes.displayLatencyMs(AudioRoute.current(context)) * sampleRate / 1000
        private var lastPublish = 0L
        val out = AudioOut(
            sampleRate,
            render = { b, n -> (engine ?: open()).render(b, n) },
            onTick = {
                val now = System.nanoTime()
                if (now - lastPublish > 30_000_000L) { lastPublish = now; publish(this) }
            },
            onEnd = { completed, _ -> ended(this, completed) },
            onClose = { engine?.close() },
        )

        private fun open() = MixEngine(
            sampleRate, tracks, from, lengthFrames, tailFrames = if (wet > 0f) sampleRate * 3L / 2 else 0L, wet = wet, size = size,
            edgeFade = if (from > 0) sampleRate * 5 / 1000 else 0,
        ).also { it.loop = pendingLoop; engine = it; it.loop = pendingLoop }

        fun setLoop(l: MixEngine.Loop?) { pendingLoop = l; engine?.loop = l }
        fun position(): Long {
            val e = engine ?: return from
            val f = out.clock.live(System.nanoTime()) - latency
            return if (f <= 0) from else e.songFrameAt(f).toLong().coerceIn(0, lengthFrames)
        }
    }

    private val lock = Any()
    private var session: Session? = null
    private var position = 0L
    private var loop: MixEngine.Loop? = null
    private var released = false
    private val guard = PlaybackGuard(context, exclusive = false) { pause() }
    private val _state = MutableStateFlow(TransportState(lengthFrames = lengthFrames))
    override val state: StateFlow<TransportState> = _state

    override fun positionFrames(): Long = synchronized(lock) { session?.position() ?: position }

    private fun publish(s: Session) = synchronized(lock) { if (session === s) emit() }

    private fun emit() {
        _state.value = TransportState(session != null, session?.position() ?: position, lengthFrames, loop?.from, loop?.to)
    }

    private fun ended(s: Session, completed: Boolean) {
        val mine = synchronized(lock) {
            if (session !== s) return@synchronized false
            position = if (completed) lengthFrames else s.position()
            session = null
            emit()
            true
        }
        if (mine) AudioOut.mainHandler.post { if (synchronized(lock) { session == null }) guard.release() }
        tracks.forEach { it.level = 0f }
    }

    private fun startAt(frame: Long) {
        session?.out?.stop()
        position = frame.coerceIn(0, lengthFrames)
        session = Session(position, loop).also { it.out.start() }
        emit()
    }

    override fun play() {
        synchronized(lock) { if (released || session != null) return }
        if (!guard.acquire()) return
        synchronized(lock) {
            if (released || session != null) return
            val lp = loop
            val from = when {
                lp != null && (position < lp.from || position >= lp.to) -> lp.from
                position >= lengthFrames -> 0L
                else -> position
            }
            startAt(from)
        }
    }

    override fun pause() {
        synchronized(lock) {
            val s = session ?: return
            position = s.position()
            session = null
            s.out.stop()
            emit()
        }
        tracks.forEach { it.level = 0f }
        guard.release()
    }

    override fun seek(frame: Long) = synchronized(lock) {
        if (released) return
        if (session != null) startAt(frame) else { position = frame.coerceIn(0, lengthFrames); emit() }
    }

    override fun setLoop(from: Long?, to: Long?) = synchronized(lock) {
        val a = (from ?: 0L).coerceIn(0, lengthFrames)
        val b = (to ?: lengthFrames).coerceIn(0, lengthFrames)
        // Menos de 50 ms no es un bucle: es un zumbido.
        loop = if ((from == null && to == null) || b - a < sampleRate / 20) null else MixEngine.Loop(a, b)
        val s = session
        val lp = loop
        if (s != null) {
            if (lp != null && s.position() >= lp.to) startAt(lp.from) else s.setLoop(lp)
        }
        emit()
    }

    override fun setReverb(wet: Float, size: Float) = synchronized(lock) {
        this.wet = wet; this.size = size
        session?.engine?.reverb?.let { it.wet = wet; it.size = size }
        Unit
    }

    override fun release() {
        synchronized(lock) { if (released) return; released = true }
        pause()
        guard.release()
    }
}
