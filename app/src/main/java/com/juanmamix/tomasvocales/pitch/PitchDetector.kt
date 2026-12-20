package com.juanmamix.tomasvocales.pitch

/**
 * Punto de extensión para la afinación en vivo (próxima versión).
 *
 * La idea: un detector (YIN o similar) se registra como [com.juanmamix.tomasvocales.audio.VocalRecorder.PcmListener]
 * durante la grabación, recibe los bloques del micrófono y emite la nota cantada; la vista de
 * piano roll (que va en `guideOverlay` de activity_record.xml) la compara con la nota del MIDI
 * guía en la posición actual de la pista ([com.juanmamix.tomasvocales.audio.PcmPlayer.positionMs]).
 */
interface PitchDetector {
    /** Frecuencia fundamental en Hz del bloque, o null si no hay voz con altura definida. */
    fun detect(samples: ShortArray, count: Int, sampleRate: Int): Float?
}

/** Nota de una guía MIDI, en ms respecto del inicio de la pista guía. */
data class GuideNote(val startMs: Long, val endMs: Long, val midiNote: Int)
