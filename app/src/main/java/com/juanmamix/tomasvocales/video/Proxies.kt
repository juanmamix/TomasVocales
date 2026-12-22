package com.juanmamix.tomasvocales.video

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.util.Log
import com.juanmamix.tomasvocales.data.Framing
import com.juanmamix.tomasvocales.data.SongRepository
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Copias livianas y ya derechas de las tomas, en songs/<id>/cache. */
internal object Proxies {
    const val SHORT_SIDE = 360
    private val locks = ConcurrentHashMap<String, Any>()

    fun file(repo: SongRepository, songId: String, takeId: String) = File(repo.cacheDir(songId), "$takeId.proxy.mp4")

    /** La copia si ya está hecha y corresponde al video actual. */
    fun existing(repo: SongRepository, songId: String, takeId: String): File? {
        val f = file(repo, songId, takeId)
        return f.takeIf { it.length() > 0 && it.lastModified() >= repo.takeVideo(songId, takeId).lastModified() }
    }

    fun ensure(repo: SongRepository, songId: String, takeId: String): File? = synchronized(locks.getOrPut("$songId/$takeId") { Any() }) {
        existing(repo, songId, takeId)?.let { return it }
        val src = repo.takeVideo(songId, takeId)
        val info = VideoInfo.probe(src) ?: return null
        val out = file(repo, songId, takeId)
        val tmp = File(out.path + ".tmp")
        try {
            val dw = info.displayWidth; val dh = info.displayHeight
            val k = min(1f, SHORT_SIDE / min(dw, dh).toFloat())
            val w = ((dw * k / 8).roundToInt() * 8).coerceAtLeast(16)
            val h = ((dh * k / 8).roundToInt() * 8).coerceAtLeast(16)
            // Un cuadro clave cada medio segundo: los saltos son inmediatos.
            val spec = EncoderSpec.choose(listOf(w to h, w / 16 * 16 to h / 16 * 16), gop = 0.5f, internal = true) { a, b -> (a * b * FPS * 0.22).toInt() }
            val frames = max(1, ((info.durationUs * FPS + 999_999) / 1_000_000).toInt())
            val cell = SceneCell("", 0, 0, spec.width, spec.height, Framing(), 0f, 0f)
            Mp4Writer(tmp).use { writer ->
                encodeVideo(null, spec, writer, frames, {}) { scope ->
                    val s = scope.own(SafeSource(src, scope, software = false));
                    { i ->
                        s.advanceTo(frameTimeUs(i))
                        check(!s.dead) { "Video ilegible" }
                        scope.compositor.drawRaw(listOf(cell)) { s.takeIf { it.hasImage } }
                    }
                }
            }
            check(tmp.renameTo(out)) { "No se pudo guardar la copia" }
            out
        } catch (e: Exception) {
            Log.w("Proxies", "Sin copia liviana de $takeId", e)
            null
        } finally {
            tmp.delete()
        }
    }
}

/**
 * Tiempo que representa el cuadro [i]: el centro de su intervalo. Así, al elegir "el último cuadro
 * con tiempo <=", el error queda repartido (±medio cuadro) en vez de atrasar siempre.
 */
internal fun frameTimeUs(i: Int): Long = (2L * i + 1) * 1_000_000L / (2 * FPS)

internal object Thumbnails {
    fun get(repo: SongRepository, songId: String, takeId: String, maxSide: Int): Bitmap? {
        val src = repo.takeVideo(songId, takeId)
        if (src.length() == 0L) return null
        val song = repo.get(songId)
        val take = song?.voices?.firstNotNullOfOrNull { it.take(takeId) }
        // Un segundo después de que arranca el recorte: la persona ya está cantando.
        val startMs = if (song != null && take?.inFrame != null) (song.frameToMs(take.inFrame) - take.videoOffsetMs(0.0)).toLong().coerceAtLeast(0) else 0L
        val cached = File(repo.cacheDir(songId), "$takeId.mini.$maxSide.$startMs.jpg")
        if (cached.length() > 0) BitmapFactory.decodeFile(cached.path)?.let { return it }

        val info = VideoInfo.probe(src) ?: return null
        val mmr = MediaMetadataRetriever()
        val bmp = try {
            mmr.setDataSource(src.path)
            val durMs = info.durationUs / 1000
            val atMs = min(startMs + 1000, max(0, durMs - 100)).let { if (it > durMs) durMs / 2 else it }
            mmr.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: mmr.frameAtTime
        } catch (e: Exception) { Log.w("Thumbnails", "Sin miniatura de $takeId", e); null } finally { runCatching { mmr.release() } } ?: return null

        val m = Matrix()
        // El sistema ya entrega el cuadro rotado; si algún teléfono no lo hace, se nota en la proporción.
        val upright = info.rotation % 180 == 0 || info.width == info.height || (bmp.width < bmp.height) == (info.displayWidth < info.displayHeight)
        if (!upright) m.postRotate(info.rotation.toFloat())
        val k = min(1f, maxSide / max(bmp.width, bmp.height).toFloat())
        m.postScale(k, k)
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        runCatching {
            repo.cacheDir(songId).listFiles { f -> f.name.startsWith("$takeId.mini.$maxSide.") }?.forEach { it.delete() }
            cached.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
        return out
    }
}
