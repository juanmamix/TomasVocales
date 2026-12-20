package com.juanmamix.tomasvocales.audio

import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.data.SongRepository
import com.juanmamix.tomasvocales.data.Take
import kotlin.math.sqrt

/** Arma la mezcla de una canción a partir de sus [MixSettings]. */
object SongMix {

    fun voices(repo: SongRepository, song: Song, takes: List<Take>): List<Voice> {
        val active = takes.filter { !song.mix.isMuted(it.id) && repo.takeVocal(song, it.id).exists() }
        val norm = 1f / sqrt(maxOf(1, active.size).toFloat())
        return active.map { t ->
            val file = repo.takeVocal(song, t.id)
            var gain = song.mix.gainOf(t.id)
            if (song.mix.autoLevel) {
                val p = MixSource.peakOfMono(file)
                if (p > 0.001f) gain *= (0.5f / p).coerceAtMost(8f)
                gain *= norm
            }
            Voice(file, t.audioOffsetFrames(song.sampleRate), gain)
        }
    }

    fun source(
        repo: SongRepository,
        song: Song,
        voices: List<Voice>,
        masterGain: Float = 1f,
        softClip: Boolean = true,
    ) = MixSource(
        sampleRate = song.sampleRate,
        guide = repo.guidePcm(song),
        guideGain = song.mix.guideGain,
        voices = voices,
        totalFrames = song.guideFrames,
        masterGain = masterGain,
        vocalEffects = emptyList(), // acá va a entrar la reverb (song.mix.reverbMix)
        softClip = softClip,
    )

    /** Ganancia master para que la mezcla completa quede con pico ~0.95 (máximo x2). */
    fun normalizingGain(repo: SongRepository, song: Song, voices: List<Voice>): Float {
        val headroom = 0.25f
        val peak = MixSource.peakOf { source(repo, song, voices, masterGain = headroom, softClip = false) } / headroom
        return if (peak < 0.001f) 1f else (0.95f / peak).coerceAtMost(2f)
    }
}
