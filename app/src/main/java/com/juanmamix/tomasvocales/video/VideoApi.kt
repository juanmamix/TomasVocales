package com.juanmamix.tomasvocales.video

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.Surface
import com.juanmamix.tomasvocales.audio.Transport
import com.juanmamix.tomasvocales.data.Aspect
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Template
import com.juanmamix.tomasvocales.data.VideoLayout
import com.juanmamix.tomasvocales.jobs.JobHandle

// CONTRATO (rama video).

/** Celda en coordenadas normalizadas del lienzo (0..1, y hacia abajo). */
data class Cell(val voiceId: String, val x: Float, val y: Float, val w: Float, val h: Float)

/** Puro (sin Android): lo usan la pantalla, la vista previa y el export, así lo que se ve es lo que sale. */
object GridLayouts {
    /** Celdas para las voces dadas, en orden. En ENTRANCES es el estado con todas adentro. */
    fun cells(layout: VideoLayout, voiceIds: List<String>): List<Cell> = TODO("video")
    /** Celdas en un instante: solo cambia en ENTRANCES (la grilla se reacomoda, animada, cuando entra una voz). */
    fun cellsAt(layout: VideoLayout, song: Song, frame: Long): List<Cell> = TODO("video")
    fun canvasSize(aspect: Aspect, quality: Int): Pair<Int, Int> = TODO("video")
}

/** Vista previa en vivo de la grilla (o de una sola toma) sobre una Surface, esclava del Transport. */
interface VideoPreview {
    fun setSurface(surface: Surface?, width: Int, height: Int)
    /** Cambia composición/encuadre/recorte sin reiniciar. */
    fun update(song: Song)
    fun release()
}

object VideoPreviews {
    fun grid(context: Context, repo: SongRepository, song: Song, transport: Transport): VideoPreview = TODO("video")
    /** Un solo video a pantalla completa de la superficie. Cambiar con [show] es instantáneo entre las tomas dadas (A/B). */
    fun takes(context: Context, repo: SongRepository, song: Song, voiceId: String, takeIds: List<String>, transport: Transport): TakesPreview = TODO("video")
}

interface TakesPreview : VideoPreview { fun show(takeId: String) }

object VideoFiles {
    /** Miniatura derecha (rotada) de la toma en el momento dado del archivo; cacheada en disco. */
    fun thumbnail(repo: SongRepository, songId: String, takeId: String, maxSide: Int = 360): Bitmap? = TODO("video")
    /** Copia liviana (360 de lado corto, CFR 30) para vista previa y tomas simultáneas. Bloqueante. */
    fun ensureProxy(repo: SongRepository, songId: String, takeId: String): java.io.File? = TODO("video")
}

object Exporter {
    /** Exporta según song.layout a Películas/TomasVocales y devuelve la Uri. Cancelable, sin archivos basura si falla. */
    fun export(context: Context, repo: SongRepository, songId: String, cameraDelayMs: Double, job: JobHandle): Uri = TODO("video")
}
