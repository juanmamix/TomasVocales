package com.juanmamix.tomasvocales.video

import android.graphics.RectF
import android.opengl.GLES11Ext
import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Dibuja texturas externas (salida de los decodificadores) en rectángulos del lienzo,
 * con recorte centrado y la rotación del video aplicada.
 */
class GridRenderer(private val canvasW: Int, private val canvasH: Int) {

    private val program: Int
    private val aPosition: Int
    private val aTexCoord: Int
    private val uSTMatrix: Int
    private val pos: FloatBuffer = floatBuffer(8)
    private val tex: FloatBuffer = floatBuffer(8)

    init {
        program = buildProgram(VERTEX, FRAGMENT)
        aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
        uSTMatrix = GLES20.glGetUniformLocation(program, "uSTMatrix")
    }

    fun newExternalTexture(): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, t[0])
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    fun clear() {
        GLES20.glViewport(0, 0, canvasW, canvasH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }

    /**
     * @param cell rectángulo destino en píxeles (origen arriba a la izquierda)
     * @param videoW ancho del video ya rotado (como se ve)
     * @param videoH alto del video ya rotado
     * @param rotation grados horarios a aplicar al cuadro decodificado (0, 90, 180, 270)
     */
    fun draw(texId: Int, stMatrix: FloatArray, cell: RectF, videoW: Int, videoH: Int, rotation: Int) {
        // Recorte centrado (en coordenadas normalizadas del video ya rotado, y hacia abajo).
        val va = videoW.toFloat() / videoH
        val ca = cell.width() / cell.height()
        var x0 = 0f; var x1 = 1f; var y0 = 0f; var y1 = 1f
        if (va > ca) {
            val f = ca / va; x0 = (1 - f) / 2; x1 = 1 - x0
        } else {
            val f = va / ca; y0 = (1 - f) / 2; y1 = 1 - y0
        }
        // Esquinas en orden de TRIANGLE_STRIP: abajo-izq, abajo-der, arriba-izq, arriba-der.
        val dispCorners = floatArrayOf(x0, y1, x1, y1, x0, y0, x1, y0)
        tex.clear()
        for (i in 0 until 4) {
            val (sx, sy) = displayToSource(dispCorners[i * 2], dispCorners[i * 2 + 1], rotation)
            tex.put(sx); tex.put(1f - sy) // a coordenadas de textura (v hacia arriba)
        }
        tex.position(0)

        val l = cell.left / canvasW * 2 - 1
        val r = cell.right / canvasW * 2 - 1
        val t = 1 - cell.top / canvasH * 2
        val b = 1 - cell.bottom / canvasH * 2
        pos.clear(); pos.put(floatArrayOf(l, b, r, b, l, t, r, t)); pos.position(0)

        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glUniformMatrix4fv(uSTMatrix, 1, false, stMatrix, 0)
        GLES20.glEnableVertexAttribArray(aPosition)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 0, pos)
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 0, tex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** Punto del cuadro "como se ve" → punto del cuadro decodificado (ambos con y hacia abajo). */
    private fun displayToSource(dx: Float, dy: Float, rotation: Int): Pair<Float, Float> = when (rotation) {
        90 -> Pair(dy, 1 - dx)
        180 -> Pair(1 - dx, 1 - dy)
        270 -> Pair(1 - dy, dx)
        else -> Pair(dx, dy)
    }

    fun release() = GLES20.glDeleteProgram(program)

    private companion object {
        const val VERTEX = """
            uniform mat4 uSTMatrix;
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            varying vec2 vTex;
            void main() {
                gl_Position = aPosition;
                vTex = (uSTMatrix * aTexCoord).xy;
            }
        """
        const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTex);
            }
        """

        fun floatBuffer(n: Int): FloatBuffer =
            ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        fun compile(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src.trimIndent())
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }

        fun buildProgram(v: String, f: String): Int {
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, v))
            GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, f))
            GLES20.glLinkProgram(p)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "Programa GL: " + GLES20.glGetProgramInfoLog(p) }
            return p
        }
    }
}
