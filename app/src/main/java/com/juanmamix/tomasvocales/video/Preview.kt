package com.juanmamix.tomasvocales.video

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.audio.Transport
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Take
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min

/**
 * Vista previa: un hilo propio con contexto GL que, en cada refresco de pantalla, lleva cada decodificador
 * a la posición del Transport y redibuja si algo cambió. Nunca bloquea: si un cuadro no llegó, sigue el anterior.
 */
internal abstract class PreviewEngine(
    private val context: Context, private val repo: SongRepository, @Volatile protected var song: Song, private val transport: Transport,
) : VideoPreview {

    private class Slot(val takeId: String) {
        var texture = 0
        var dec: VideoTrackDecoder? = null
        var file: File? = null
        var software = false
        var failures = 0
        /** El decodificador del teléfono se quedó mudo con esta toma (no por falta de recursos). */
        var stalled = false
        var retryAt = 0L
        var proxyAsked = false
    }

    private val thread = HandlerThread("vista-previa").apply { start() }
    private val handler = Handler(thread.looper)
    private val imageThread = HandlerThread("vista-previa-cuadros").apply { start() }
    private val imageHandler = Handler(imageThread.looper)
    private var egl: EglCore? = null
    private var comp: Compositor? = null
    private var surface: Surface? = null
    private var sw = 0
    private var sh = 0
    private val slots = LinkedHashMap<String, Slot>()
    private var dirty = true
    private var lastScene: Scene? = null
    private var lastPos = 0L
    private var ticking = false
    @Volatile private var released = false
    private var canvasW = 0
    private var canvasH = 0

    /** Tomas que tienen que estar vivas para esta canción. */
    protected abstract fun wanted(song: Song): List<Take>
    /** Tamaño del lienzo dentro de una superficie. */
    protected abstract fun canvas(song: Song, sw: Int, sh: Int): Pair<Int, Int>
    /** Rehacer lo precalculado para la escena. */
    protected abstract fun prepare(song: Song, w: Int, h: Int, comp: Compositor)
    protected abstract fun scene(frame: Long): Scene
    protected abstract fun takeOf(cellId: String): String?

    override fun setSurface(surface: Surface?, width: Int, height: Int) {
        if (released) return
        if (surface == null) onThread(2_000) { detach() }
        else handler.post { if (!released) attach(surface, width, height) }
    }

    override fun update(song: Song) {
        this.song = song
        handler.post { if (!released) refresh() }
    }

    protected fun invalidate() { handler.post { dirty = true } }

    override fun release() {
        if (released) return
        onThread(2_000) {
            released = true
            Choreographer.getInstance().removeFrameCallback(tick)
            detach()
            closeSlots()
            runCatching { comp?.close() }; comp = null
            runCatching { egl?.close() }; egl = null
        }
        released = true
        thread.quitSafely()
        imageThread.quitSafely()
    }

    private fun onThread(timeoutMs: Long, block: () -> Unit) {
        val done = CountDownLatch(1)
        if (handler.post { try { block() } catch (e: Exception) { Log.w(TAG, "vista previa", e) } finally { done.countDown() } })
            done.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    // ---- En el hilo GL ----

    private val sleep = Runnable { if (surface == null) closeSlots() }

    private fun attach(s: Surface, w: Int, h: Int) {
        handler.removeCallbacks(sleep)
        if (w <= 0 || h <= 0 || !s.isValid) return
        try {
            val e = egl ?: EglCore().also { egl = it }
            e.attach(s)
            surface = s; sw = w; sh = h
            refresh()
            if (!ticking) { ticking = true; Choreographer.getInstance().postFrameCallback(tick) }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo usar la superficie", e)
            surface = null
        }
    }

    private fun detach() {
        surface = null
        ticking = false
        Choreographer.getInstance().removeFrameCallback(tick)
        egl?.detach()
        // Girar la pantalla o abrir un diálogo no debería reabrir todo; irse de la pantalla sí libera los decodificadores.
        handler.removeCallbacks(sleep)
        handler.postDelayed(sleep, 1_500)
    }

    private fun refresh() {
        val s = song
        if (surface == null) return
        val (w, h) = canvas(s, sw, sh)
        if (comp == null || w != canvasW || h != canvasH) {
            // Las texturas de video viven en el contexto, no en el compositor: los decodificadores siguen.
            comp?.close()
            comp = Compositor(context, w, h)
            canvasW = w; canvasH = h
        }
        comp!!.place(sw, sh)
        prepare(s, w, h, comp!!)
        val want = wanted(s)
        for (id in slots.keys - want.map { it.id }.toSet()) slots.remove(id)?.let { close(it) }
        for (t in want) slots.getOrPut(t.id) { Slot(t.id) }
        dirty = true
    }

    private fun close(slot: Slot) {
        slot.dec?.close(); slot.dec = null
        if (slot.texture != 0) android.opengl.GLES20.glDeleteTextures(1, intArrayOf(slot.texture), 0)
        slot.texture = 0
        slot.file = null
    }

    private fun closeSlots() = slots.values.forEach { close(it) }

    private val tick: Choreographer.FrameCallback = Choreographer.FrameCallback { onTick() }

    private fun onTick() {
        if (surface == null || released) { ticking = false; return }
        Choreographer.getInstance().postFrameCallback(tick)
        try { frame() } catch (e: Exception) { Log.w(TAG, "Cuadro perdido", e) }
    }

    private fun frame() {
        val s = song
        val sr = transport.sampleRate
        val playing = transport.state.value.playing
        var pos = transport.positionFrames()
        // La posición que se oye se estima y puede retroceder unos ms: no es un salto.
        if (playing && pos < lastPos && lastPos - pos < sr / 12) pos = lastPos
        lastPos = pos
        // Lo que se dibuja ahora se ve en el refresco siguiente.
        val shown = if (playing) pos + sr / 50 else pos

        openOne()
        val delay = runCatching { App.prefs.value.cameraDelayMs }.getOrDefault(60.0)
        val takes = wanted(s)
        for (t in takes) {
            val slot = slots[t.id] ?: continue
            val dec = slot.dec ?: continue
            try {
                if (dec.pump(shown * 1_000_000L / sr - (t.videoOffsetMs(delay) * 1000).toLong() + if (playing) 0 else frameTimeUs(0))) dirty = true
                // Si el de Android sí pudo, no volver a esperar al otro en cada pantalla.
                if (slot.stalled && dec.software && dec.hasImage) { slot.stalled = false; VideoTrackDecoder.distrustHardware = true }
            } catch (e: DecoderTrouble) { if (e.cause == null && !e.resources && !dec.software) slot.stalled = true; fail(slot, e) }
        }
        val scene = scene(shown)
        if (!dirty && scene == lastScene) return
        comp!!.draw(scene) { cell -> slots[takeOf(cell)]?.dec?.takeIf { it.hasImage } }
        egl!!.swapBuffers()
        lastScene = scene
        dirty = false
    }

    /** Abre a lo sumo un decodificador por cuadro, para no trabar. */
    private fun openOne() {
        val now = SystemClock.uptimeMillis()
        val originals = slots.values.count { it.dec != null && it.file?.name?.endsWith(PROXY) == false }
        for (slot in slots.values) {
            if (slot.failures > 4 || now < slot.retryAt) continue
            if (slot.dec != null && slot.file?.name?.endsWith(PROXY) == true) continue
            val proxy = Proxies.existing(repo, song.id, slot.takeId)
            if (proxy == null) askProxy(slot)
            if (slot.dec != null && proxy == null) { slot.retryAt = now + 400; continue }
            val f = proxy ?: repo.takeVideo(song.id, slot.takeId).takeIf { originals < MAX_ORIGINALS && it.length() > 0 }
            if (f == null) { slot.retryAt = now + 400; continue }
            // Al pasar del original a la copia, el decodificador viejo se cierra recién cuando el nuevo está abierto.
            val tex = newTexture()
            try {
                val dec = VideoTrackDecoder(f, tex, imageHandler, slot.software)
                close(slot)
                slot.texture = tex; slot.dec = dec; slot.file = f
                dirty = true
            } catch (e: Exception) {
                android.opengl.GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
                if (slot.dec == null) fail(slot, e) else slot.retryAt = now + 2_000
            }
            return
        }
    }

    private fun newTexture(): Int {
        // Fuera del compositor: sobrevive a los cambios de tamaño.
        val t = IntArray(1)
        android.opengl.GLES20.glGenTextures(1, t, 0)
        val target = android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        android.opengl.GLES20.glBindTexture(target, t[0])
        for ((k, v) in listOf(0x2801 to 0x2601, 0x2800 to 0x2601, 0x2802 to 0x812F, 0x2803 to 0x812F)) android.opengl.GLES20.glTexParameteri(target, k, v)
        return t[0]
    }

    private fun fail(slot: Slot, e: Exception) {
        Log.w(TAG, "Decodificador de ${slot.takeId}", e)
        close(slot)
        slot.failures++
        slot.software = !slot.software
        slot.retryAt = SystemClock.uptimeMillis() + 300L * slot.failures
        dirty = true
    }

    private fun askProxy(slot: Slot) {
        if (slot.proxyAsked) return
        slot.proxyAsked = true
        val songId = song.id
        proxyWorker.execute { if (!released) Proxies.ensure(repo, songId, slot.takeId) }
    }

    private companion object {
        const val TAG = "VistaPrevia"
        const val PROXY = ".proxy.mp4"
        /** Mientras no está la copia liviana se usa el original, pero no más que estos a la vez. */
        const val MAX_ORIGINALS = 3
        val proxyWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "copias-livianas").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } }
    }
}

internal class GridPreview(context: Context, repo: SongRepository, song: Song, transport: Transport) : PreviewEngine(context, repo, song, transport) {
    private var scenes: SceneBuilder? = null
    private var finals: Map<String, String> = emptyMap()

    override fun wanted(song: Song) = GridLayouts.voicesInVideo(song).map { it.finalTake!! }

    override fun canvas(song: Song, sw: Int, sh: Int): Pair<Int, Int> {
        val a = song.layout.aspect
        val k = min(sw / a.w.toFloat(), sh / a.h.toFloat())
        val w = (a.w * k).toInt(); val h = (a.h * k).toInt()
        // Un píxel de redondeo no merece una franja.
        return (if (abs(sw - w) <= 2) sw else w) to (if (abs(sh - h) <= 2) sh else h)
    }

    override fun prepare(song: Song, w: Int, h: Int, comp: Compositor) {
        finals = GridLayouts.voicesInVideo(song).associate { it.id to it.finalTakeId!! }
        val b = SceneBuilder(song, w, h)
        scenes = b
        comp.setSong(song, b.lyrics)
    }

    override fun scene(frame: Long) = scenes!!.at(frame)
    override fun takeOf(cellId: String) = finals[cellId]
}

internal class TakePreview(
    context: Context, repo: SongRepository, song: Song, private val voiceId: String, private val takeIds: List<String>, transport: Transport,
) : PreviewEngine(context, repo, song, transport), TakesPreview {
    @Volatile private var shown = takeIds.firstOrNull()
    private var w = 0
    private var h = 0

    override fun show(takeId: String) { shown = takeId; invalidate() }

    override fun wanted(song: Song): List<Take> {
        val v = song.voice(voiceId) ?: return emptyList()
        return (takeIds + listOfNotNull(shown)).distinct().mapNotNull { v.take(it) }
    }

    override fun canvas(song: Song, sw: Int, sh: Int) = sw to sh

    override fun prepare(song: Song, w: Int, h: Int, comp: Compositor) {
        this.w = w; this.h = h
        comp.setSong(song.copy(layout = song.layout.copy(showInitials = false)), emptyList())
    }

    /** La toma llena la superficie; fuera del recorte se ve atenuada. */
    override fun scene(frame: Long): Scene {
        val s = song
        val t = s.voice(voiceId)?.take(shown) ?: return Scene(emptyList())
        return Scene(listOf(SceneCell(voiceId, 0, 0, w, h, t.framing, 0f, silence(t, s.sampleRate, s.lengthFrames, frame))))
    }

    override fun takeOf(cellId: String) = shown
}
