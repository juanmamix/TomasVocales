package com.juanmamix.tomasvocales.video

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.Surface
import com.juanmamix.tomasvocales.audio.OfflineMix
import com.juanmamix.tomasvocales.audio.Transport
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.jobs.JobHandle

// CONTRATO (rama video). La grilla pura (Cell, GridLayouts) está en GridLayouts.kt.

/** Vista previa en vivo de la grilla (o de una sola toma) sobre una Surface, esclava del Transport. */
interface VideoPreview {
    /**
     * Se puede llamar desde el hilo principal. Con null espera a que se deje de dibujar, así que
     * es seguro llamarlo en surfaceDestroyed. La imagen se centra si la Surface no tiene la proporción del video.
     */
    fun setSurface(surface: Surface?, width: Int, height: Int)
    /** Cambia composición/encuadre/recorte sin reiniciar. */
    fun update(song: Song)
    fun release()
}

object VideoPreviews {
    fun grid(context: Context, repo: SongRepository, song: Song, transport: Transport): VideoPreview =
        GridPreview(context.applicationContext, repo, song, transport)
    /** Un solo video a pantalla completa de la superficie. Cambiar con [show] es instantáneo entre las tomas dadas (A/B). */
    fun takes(context: Context, repo: SongRepository, song: Song, voiceId: String, takeIds: List<String>, transport: Transport): TakesPreview =
        TakePreview(context.applicationContext, repo, song, voiceId, takeIds, transport)
}

interface TakesPreview : VideoPreview { fun show(takeId: String) }

object VideoFiles {
    /** Miniatura derecha (rotada) de la toma, un segundo después de su comienzo; cacheada en disco. Bloqueante. */
    fun thumbnail(repo: SongRepository, songId: String, takeId: String, maxSide: Int = 360): Bitmap? =
        Thumbnails.get(repo, songId, takeId, maxSide)
    /** Copia liviana (360 de lado corto, CFR 30) para vista previa y tomas simultáneas. Bloqueante. null si no hay video legible. */
    fun ensureProxy(repo: SongRepository, songId: String, takeId: String): java.io.File? =
        Proxies.ensure(repo, songId, takeId)
}

object Exporter {
    /** Exporta según song.layout a Películas/TomasVocales y devuelve la Uri. Cancelable, sin archivos basura si falla. */
    fun export(context: Context, repo: SongRepository, songId: String, cameraDelayMs: Double, job: JobHandle): Uri {
        val song = repo.get(songId) ?: error("La canción ya no existe")
        return GridExport(context, repo, song, cameraDelayMs, job, audio = { from, to, progress ->
            OfflineMix.forExport(repo, song, from, to, progress)
        }, tail = OfflineMix.tailFrames(song)).run()
    }
}
