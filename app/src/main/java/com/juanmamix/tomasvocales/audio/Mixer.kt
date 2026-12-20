package com.juanmamix.tomasvocales.audio

import java.io.File
import kotlin.math.abs
import kotlin.math.tanh

/**
 * Efecto sobre audio estéreo intercalado en float (-1..1). La reverb de la próxima
 * versión va a implementar esto y se va a agregar a [MixSource.vocalEffects].
 */
fun interface AudioEffect {
    fun process(stereo: FloatArray, frames: Int)
}

/** Una voz a mezclar: PCM mono, ubicada en [offsetFrames] de la guía (puede ser negativo). */
class Voice(val file: File, val offsetFrames: Long, val gain: Float)

/**
 * Mezcla la guía con N voces (mono, al centro). Sale estéreo 16 bit.
 * Las voces se suman en un bus al que se le aplican [vocalEffects]; después se suma la guía.
 */
class MixSource(
    override val sampleRate: Int,
    guide: File?,
    private val guideGain: Float,
    voices: List<Voice>,
    private val totalFrames: Long,
    private val masterGain: Float = 1f,
    private val vocalEffects: List<AudioEffect> = emptyList(),
    /** Si es true aplica saturación suave en vez de recortar (para escuchar sin pre-análisis). */
    private val softClip: Boolean = true,
) : PcmSource {

    private class VoiceReader(val voice: Voice) {
        val reader = PcmFileReader(voice.file, 1)
        /** Próximo frame (en la línea de tiempo de la guía) que se va a leer de esta voz. */
        var nextFrame: Long = voice.offsetFrames
        var done = false

        init {
            if (voice.offsetFrames < 0) {
                reader.skipFrames(-voice.offsetFrames)
                nextFrame = 0
            }
        }
    }

    private val guideReader = guide?.let { PcmFileReader(it, 2) }
    private val readers = voices.map { VoiceReader(it) }
    private var pos = 0L
    private var guideBuf = ShortArray(0)
    private var voiceBuf = ShortArray(0)
    private var bus = FloatArray(0)

    override fun read(dst: ShortArray, frames: Int): Int {
        val n = minOf(frames.toLong(), totalFrames - pos).toInt()
        if (n <= 0) return 0
        if (bus.size < n * 2) {
            bus = FloatArray(n * 2); guideBuf = ShortArray(n * 2); voiceBuf = ShortArray(n)
        }
        java.util.Arrays.fill(bus, 0, n * 2, 0f)

        // Bus de voces.
        for (v in readers) {
            if (v.done) continue
            val start = maxOf(pos, v.nextFrame)
            val skip = (start - pos).toInt()
            if (skip >= n) continue
            val got = v.reader.read(voiceBuf, n - skip)
            if (got < n - skip) v.done = true
            v.nextFrame = start + got
            val g = v.voice.gain / 32768f
            for (i in 0 until got) {
                val s = voiceBuf[i] * g
                val j = (skip + i) * 2
                bus[j] += s; bus[j + 1] += s
            }
        }
        for (e in vocalEffects) e.process(bus, n)

        // Guía.
        if (guideReader != null) {
            val got = guideReader.read(guideBuf, n)
            val g = guideGain / 32768f
            for (i in 0 until got * 2) bus[i] += guideBuf[i] * g
        }

        for (i in 0 until n * 2) {
            var s = bus[i] * masterGain
            if (softClip && abs(s) > 0.8f) s = (if (s > 0) 1 else -1) * (0.8f + 0.2f * tanh((abs(s) - 0.8f) / 0.2f))
            dst[i] = GuideDecoder.toShort(s)
        }
        pos += n
        return n
    }

    override fun close() {
        guideReader?.close()
        readers.forEach { it.reader.close() }
    }

    companion object {
        /** Pico (0..1) de un PCM 16 bit mono. */
        fun peakOfMono(file: File): Float {
            var peak = 0
            PcmFileReader(file, 1).use { r ->
                val buf = ShortArray(8192)
                while (true) {
                    val n = r.read(buf, buf.size)
                    if (n <= 0) break
                    for (i in 0 until n) { val a = abs(buf[i].toInt()); if (a > peak) peak = a }
                }
            }
            return peak / 32768f
        }

        /** Recorre la mezcla completa y devuelve el pico (para normalizar el export). */
        fun peakOf(make: () -> MixSource): Float {
            var peak = 0
            make().use { src ->
                val buf = ShortArray(8192 * 2)
                while (true) {
                    val n = src.read(buf, 8192)
                    if (n <= 0) break
                    for (i in 0 until n * 2) { val a = abs(buf[i].toInt()); if (a > peak) peak = a }
                }
            }
            return peak / 32767f
        }
    }
}
