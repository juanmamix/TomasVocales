package com.juanmamix.tomasvocales.video

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import com.juanmamix.tomasvocales.data.Song
import com.juanmamix.tomasvocales.music.TimedLine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Colores de voz por Voice.colorIndex (los mismos que la interfaz). */
internal val VOICE_COLORS = intArrayOf(
    0xFC918B, 0xF2ED2B, 0xA0FBD8, 0x8D76FA, 0xD694FD, 0xB37D8D, 0xCECAFD, 0x7EC3C0, 0xFAC787, 0x5197C6,
)

/**
 * Dibuja una [Scene] en el framebuffer actual: videos recortados y derechos, placas, iniciales,
 * título y letra. Lo usan la vista previa y el export. Todo desde el hilo del contexto GL.
 */
internal class Compositor(context: Context?, private val w: Int, private val h: Int,
    /** Dibujar girado 90° a la izquierda (ver EncoderSpec.turned). */
    private val turned: Boolean = false,
) : AutoCloseable {

    /** Solo hace falta contexto (tipografías) para dibujar textos. */
    private val sprites by lazy { TextSprites(context!!) }
    private val plain = VideoProgram(multiTap = false)
    private val soft = VideoProgram(multiTap = true)
    private val sprite = SpriteProgram()
    private val pos = floatBuffer(8)
    private val tex = floatBuffer(8)
    private val videoTextures = ArrayList<Int>()

    /** Esquina superior izquierda y alto total del framebuffer (para centrar en pantallas de otra proporción). */
    private var ox = 0
    private var oy = 0
    private var surfaceH = h

    private class Tex(val id: Int, val w: Int, val h: Int)
    private class Initial(val plate: Tex, val plateBox: TextSprites.Glyph, val corner: Tex, val cornerBox: TextSprites.Glyph)
    private val initials = HashMap<String, Initial>()
    private var titleTex: Tex? = null
    private var titleKey = ""
    private var white: Tex? = null
    private var lyricTex: Tex? = null
    private var lyricSprite: TextSprites.LyricSprite? = null
    private var lyricLine: TimedLine? = null

    private var song: Song? = null
    private var lyrics: List<TimedLine> = emptyList()
    private var sungColor = 0xF2ED2B
    private val short = min(w, h)
    /** 9:16: la interfaz de Reels/TikTok tapa arriba, abajo y a la derecha. */
    private val tall = h > w * 1.6f

    fun setSong(song: Song, lyrics: List<TimedLine>) {
        this.song = song
        this.lyrics = lyrics
        val lead = song.voice(song.layout.leadVoiceId) ?: song.videoOrder().firstOrNull()
        sungColor = color(lead?.colorIndex ?: 1)
    }

    /** Dónde va el lienzo dentro de una superficie de [sw]×[sh] (centrado). */
    fun place(sw: Int, sh: Int) { ox = (sw - w) / 2; oy = (sh - h) / 2; surfaceH = sh }

    fun newVideoTexture(): Int {
        val t = genTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        videoTextures.add(t)
        return t
    }

    fun deleteVideoTexture(t: Int) { videoTextures.remove(t); GLES20.glDeleteTextures(1, intArrayOf(t), 0) }

    /** Solo los videos recortados en su celda, sobre negro (para los intermedios). */
    fun drawRaw(cells: List<SceneCell>, source: (String) -> VideoFrame?) {
        clear(0f, 0f, 0f)
        for (c in cells) if (c.plate < 1f) source(c.voiceId)?.let { drawVideo(it, c, 0f, 0f) }
    }

    /** [fade]: 0 = normal, 1 = solo el color de fondo. */
    fun draw(scene: Scene, fade: Float = 0f, source: (String) -> VideoFrame?) {
        clear(BG_R, BG_G, BG_B)
        val s = song
        for (c in scene.cells) {
            val v = source(c.voiceId)
            val plate = if (v == null) 1f else c.plate
            if (plate < 1f && v != null) drawVideo(v, c, plate, c.dim) else fill(c)
            val voice = s?.voice(c.voiceId) ?: continue
            if (plate > 0f) drawPlateInitial(voice.initial, color(voice.colorIndex), c, plate)
            if (s.layout.showInitials && plate < 1f) drawCorner(voice.initial, color(voice.colorIndex), c, (1 - plate) * (1 - 0.35f * c.dim))
        }
        if (s == null) return
        if (scene.title > 0f) drawTitle(s, scene.title)
        scene.lyric?.let { m -> lyrics.getOrNull(m.line)?.let { drawLyric(it, m) } }
        if (fade > 0f) {
            val t = white ?: upload(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(-1) }, false).also { white = it }
            drawSprite(t, 0f, 0f, w.toFloat(), h.toFloat(), 0x10242B, fade)
        }
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    // ---- Piezas ----

    private fun clear(r: Float, g: Float, b: Float) {
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(r, g, b, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (turned) GLES20.glViewport(0, 0, h, w) else GLES20.glViewport(ox, surfaceH - oy - h, w, h)
    }

    private fun fill(c: SceneCell) {
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        if (turned) GLES20.glScissor(c.top, c.left, c.height, c.width)
        else GLES20.glScissor(ox + c.left, surfaceH - oy - c.bottom, c.width, c.height)
        GLES20.glClearColor(PLATE_R, PLATE_G, PLATE_B, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }

    private fun drawVideo(v: VideoFrame, c: SceneCell, plate: Float, dim: Float) {
        if (c.width <= 0 || c.height <= 0) return
        GLES20.glDisable(GLES20.GL_BLEND)
        val k = if (v.onCanvas) {
            Crop(c.left / w.toFloat(), c.top / h.toFloat(), c.right / w.toFloat(), c.bottom / h.toFloat())
        } else Crop.of(v.displayWidth / v.displayHeight.toFloat(), c.width / c.height.toFloat(), c.framing)

        // Esquinas en orden de TRIANGLE_STRIP: abajo-izq, abajo-der, arriba-izq, arriba-der.
        val m = v.stMatrix
        val uv = FloatArray(8)
        for (i in 0 until 4) {
            val dx = if (i % 2 == 0) k.l else k.r
            val dy = if (i < 2) k.b else k.t
            val (sx, sy) = displayToSource(dx, dy, v.rotation)
            val t = 1f - sy // a coordenadas de textura (v hacia arriba)
            uv[i * 2] = m[0] * sx + m[4] * t + m[12]
            uv[i * 2 + 1] = m[1] * sx + m[5] * t + m[13]
        }
        // Al achicar mucho, un solo toque bilineal parpadea: promediar cuatro dentro del píxel destino.
        val shrink = max((k.r - k.l) * v.displayWidth / c.width, (k.b - k.t) * v.displayHeight / c.height)
        val p = if (!v.onCanvas && shrink > 1.3f) soft else plain
        GLES20.glUseProgram(p.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, v.texture)
        GLES20.glUniform1f(p.uPlate, plate)
        GLES20.glUniform1f(p.uLight, 1f - DIM_AMOUNT * dim)
        if (p.uDx >= 0) {
            GLES20.glUniform2f(p.uDx, (uv[2] - uv[0]) / c.width / 4, (uv[3] - uv[1]) / c.width / 4)
            GLES20.glUniform2f(p.uDy, (uv[4] - uv[0]) / c.height / 4, (uv[5] - uv[1]) / c.height / 4)
        }
        quad(p.aPos, p.aTex, c.left.toFloat(), c.top.toFloat(), c.right.toFloat(), c.bottom.toFloat(), uv)
    }

    private fun drawPlateInitial(text: String, rgb: Int, c: SceneCell, alpha: Float) {
        val i = initial(text)
        val size = min(c.width, c.height) * 0.56f
        val x = (c.left + c.right - size) / 2
        val y = (c.top + c.bottom - size) / 2
        drawSprite(i.plate, x, y, x + size, y + size, rgb, alpha)
    }

    private fun drawCorner(text: String, rgb: Int, c: SceneCell, alpha: Float) {
        val i = initial(text)
        val g = i.cornerBox
        // Alto del dibujo proporcional a la celda, con mínimo legible y tope.
        val glyphH = (min(c.width, c.height) * 0.15f).coerceIn(short * 0.042f, short * 0.085f)
        val size = glyphH / 0.72f
        val margin = glyphH * 0.42f
        val x = c.left + margin - g.l * size
        val y = c.top + margin - g.t * size
        if (c.width < glyphH * 2 || c.height < glyphH * 1.6f) return
        drawSprite(i.corner, x, y, x + size, y + size, rgb, alpha)
    }

    private fun drawTitle(s: Song, alpha: Float) {
        val key = s.title + "\n" + s.subtitle
        if (key != titleKey || titleTex == null) {
            titleTex?.let { delete(it) }
            titleTex = upload(sprites.title(s.title, s.subtitle, (w * if (tall) 0.84f else 0.8f).toInt(), short * 0.135f), false)
            titleKey = key
        }
        val t = titleTex!!
        val x = (w - t.w) / 2f
        val y = h * if (tall) 0.135f else 0.07f
        drawSprite(t, x, y, x + t.w, y + t.h, 0xFFFFFF, alpha)
    }

    private fun drawLyric(line: TimedLine, m: LyricMoment) {
        if (line !== lyricLine) {
            lyricTex?.let { delete(it) }
            val sp = sprites.lyric(line, (w * if (tall) 0.76f else 0.86f).toInt(), short * 0.062f)
            lyricTex = upload(sp.bitmap, false)
            lyricSprite = sp
            lyricLine = line
        }
        val t = lyricTex!!
        val x = (w - t.w) / 2f
        val y = h * (if (tall) 0.775f else 0.94f) - t.h
        for (r in lyricSprite!!.rows) {
            var cut = 0f
            for (s in r.syllables) {
                if (m.ms >= s.endMs) cut = s.x1
                else if (m.ms >= s.startMs) { cut = s.x0 + (s.x1 - s.x0) * (m.ms - s.startMs) / (s.endMs - s.startMs).coerceAtLeast(1); break }
                else break
            }
            drawSprite(t, x + cut, y + r.top, x + t.w, y + r.bottom, 0xFFFFFF, m.alpha, cut / t.w, r.top / t.h.toFloat(), 1f, r.bottom / t.h.toFloat())
            if (cut > 0f) drawSprite(t, x, y + r.top, x + cut, y + r.bottom, sungColor, m.alpha, 0f, r.top / t.h.toFloat(), cut / t.w, r.bottom / t.h.toFloat())
        }
    }

    private fun initial(text: String) = initials.getOrPut(text) {
        val a = sprites.glyph(text.ifBlank { "?" }, false)
        val b = sprites.glyph(text.ifBlank { "?" }, true)
        Initial(upload(a.bitmap, true), a, upload(b.bitmap, true), b)
    }

    // ---- GL ----

    private fun drawSprite(t: Tex, l: Float, top: Float, r: Float, b: Float, rgb: Int, alpha: Float,
                           u0: Float = 0f, v0: Float = 0f, u1: Float = 1f, v1: Float = 1f) {
        if (alpha <= 0f || r <= l) return
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(sprite.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t.id)
        GLES20.glUniform4f(sprite.uTint, (rgb shr 16 and 255) / 255f * alpha, (rgb shr 8 and 255) / 255f * alpha, (rgb and 255) / 255f * alpha, alpha)
        // Los bitmaps se suben de arriba hacia abajo: v = 0 es el borde superior.
        quad(sprite.aPos, sprite.aTex, l, top, r, b, floatArrayOf(u0, v1, u1, v1, u0, v0, u1, v0))
    }

    private fun quad(aPos: Int, aTex: Int, l: Float, t: Float, r: Float, b: Float, uv: FloatArray) {
        val x0 = l / w * 2 - 1; val x1 = r / w * 2 - 1
        val y0 = 1 - t / h * 2; val y1 = 1 - b / h * 2
        pos.clear()
        pos.put(if (turned) floatArrayOf(-y1, x0, -y1, x1, -y0, x0, -y0, x1) else floatArrayOf(x0, y1, x1, y1, x0, y0, x1, y0))
        pos.position(0)
        tex.clear(); tex.put(uv); tex.position(0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, pos)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, tex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** Punto del cuadro "como se ve" → punto del cuadro decodificado (ambos con y hacia abajo). */
    private fun displayToSource(dx: Float, dy: Float, rotation: Int): Pair<Float, Float> = when (rotation) {
        90 -> Pair(dy, 1 - dx)
        180 -> Pair(1 - dx, 1 - dy)
        270 -> Pair(1 - dy, dx)
        else -> Pair(dx, dy)
    }

    private fun upload(b: Bitmap, mipmaps: Boolean): Tex {
        val id = genTexture(GLES20.GL_TEXTURE_2D)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
        if (mipmaps) {
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        }
        val t = Tex(id, b.width, b.height)
        b.recycle()
        return t
    }

    private fun delete(t: Tex) = GLES20.glDeleteTextures(1, intArrayOf(t.id), 0)

    private fun genTexture(target: Int): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(target, t[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    override fun close() {
        initials.values.forEach { delete(it.plate); delete(it.corner) }
        initials.clear()
        titleTex?.let { delete(it) }; titleTex = null
        white?.let { delete(it) }; white = null
        lyricTex?.let { delete(it) }; lyricTex = null; lyricLine = null
        videoTextures.toList().forEach { deleteVideoTexture(it) }
        GLES20.glDeleteProgram(plain.id); GLES20.glDeleteProgram(soft.id); GLES20.glDeleteProgram(sprite.id)
    }

    private class VideoProgram(multiTap: Boolean) {
        val id = link(VERTEX, (if (multiTap) "" else "#define ONE_TAP\n") + VIDEO)
        val aPos = GLES20.glGetAttribLocation(id, "aPos")
        val aTex = GLES20.glGetAttribLocation(id, "aTex")
        val uPlate = GLES20.glGetUniformLocation(id, "uPlate")
        val uLight = GLES20.glGetUniformLocation(id, "uLight")
        val uDx = GLES20.glGetUniformLocation(id, "uDx")
        val uDy = GLES20.glGetUniformLocation(id, "uDy")
    }

    private class SpriteProgram {
        val id = link(VERTEX, SPRITE)
        val aPos = GLES20.glGetAttribLocation(id, "aPos")
        val aTex = GLES20.glGetAttribLocation(id, "aTex")
        val uTint = GLES20.glGetUniformLocation(id, "uTint")
    }

    companion object {
        /** Cuánto oscurece SilentMode.DIM. */
        const val DIM_AMOUNT = 0.68f
        private const val PLATE_R = 0x1A / 255f
        private const val PLATE_G = 0x34 / 255f
        private const val PLATE_B = 0x3D / 255f
        private const val BG_R = 0x10 / 255f
        private const val BG_G = 0x24 / 255f
        private const val BG_B = 0x2B / 255f

        fun color(index: Int) = VOICE_COLORS[abs(index) % VOICE_COLORS.size]

        private const val VERTEX = """
attribute vec2 aPos;
attribute vec2 aTex;
varying vec2 vTex;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); vTex = aTex; }
"""
        // Con mediump, las coordenadas de un video de 1920 px no alcanzan a distinguir píxeles vecinos.
        private const val PRECISION = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
"""
        private const val VIDEO = "#extension GL_OES_EGL_image_external : require$PRECISION" + """
varying vec2 vTex;
uniform samplerExternalOES sVideo;
uniform float uPlate;
uniform float uLight;
#ifndef ONE_TAP
uniform vec2 uDx;
uniform vec2 uDy;
#endif
void main() {
#ifdef ONE_TAP
    vec3 c = texture2D(sVideo, vTex).rgb;
#else
    vec3 c = 0.25 * (texture2D(sVideo, vTex + uDx + uDy).rgb + texture2D(sVideo, vTex + uDx - uDy).rgb
                   + texture2D(sVideo, vTex - uDx + uDy).rgb + texture2D(sVideo, vTex - uDx - uDy).rgb);
#endif
    gl_FragColor = vec4(mix(c * uLight, vec3($PLATE_R, $PLATE_G, $PLATE_B), uPlate), 1.0);
}
"""
        private const val SPRITE = PRECISION + """
varying vec2 vTex;
uniform sampler2D sTex;
uniform vec4 uTint;
void main() { gl_FragColor = texture2D(sTex, vTex) * uTint; }
"""

        private fun floatBuffer(n: Int): FloatBuffer =
            ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        private fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }

        private fun link(v: String, f: String): Int {
            val p = GLES20.glCreateProgram()
            val vs = compile(GLES20.GL_VERTEX_SHADER, v)
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, f)
            GLES20.glAttachShader(p, vs)
            GLES20.glAttachShader(p, fs)
            GLES20.glLinkProgram(p)
            GLES20.glDeleteShader(vs); GLES20.glDeleteShader(fs)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "Programa GL: " + GLES20.glGetProgramInfoLog(p) }
            return p
        }
    }
}
