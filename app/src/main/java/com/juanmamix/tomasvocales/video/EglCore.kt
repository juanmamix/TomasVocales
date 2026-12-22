package com.juanmamix.tomasvocales.video

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.view.Surface

/**
 * Contexto EGL (GLES 2) que sobrevive a las Surfaces: arranca sobre un pbuffer mínimo y se le puede
 * enchufar una ventana (la entrada de un encoder o la pantalla). Todo desde un solo hilo.
 */
internal class EglCore : AutoCloseable {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var idle: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private val config: EGLConfig

    init {
        check(display != EGL14.EGL_NO_DISPLAY) { "Sin EGL display" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize falló" }
        try {
            config = choose(true) ?: choose(false) ?: error("Sin config EGL")
            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            ) ?: EGL14.EGL_NO_CONTEXT
            check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext falló" }
            idle = EGL14.eglCreatePbufferSurface(
                display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
            ) ?: EGL14.EGL_NO_SURFACE
            check(idle != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface falló" }
            makeCurrent(idle)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    val hasWindow get() = window != EGL14.EGL_NO_SURFACE

    fun attach(surface: Surface) {
        detach()
        val s = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(s != null && s != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface falló: ${EGL14.eglGetError()}" }
        window = s
        makeCurrent(s)
    }

    fun detach() {
        if (!hasWindow) return
        makeCurrent(idle)
        EGL14.eglDestroySurface(display, window)
        window = EGL14.EGL_NO_SURFACE
    }

    fun setPresentationTime(nanos: Long) { EGLExt.eglPresentationTimeANDROID(display, window, nanos) }

    fun swapBuffers(): Boolean = EGL14.eglSwapBuffers(display, window)

    private fun makeCurrent(s: EGLSurface) =
        check(EGL14.eglMakeCurrent(display, s, s, context)) { "eglMakeCurrent falló: ${EGL14.eglGetError()}" }

    private fun choose(recordable: Boolean): EGLConfig? {
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            if (recordable) EGL_RECORDABLE_ANDROID else EGL14.EGL_NONE, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        return if (EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) configs[0] else null
    }

    override fun close() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (hasWindow) EGL14.eglDestroySurface(display, window)
        if (idle != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, idle)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        window = EGL14.EGL_NO_SURFACE; idle = EGL14.EGL_NO_SURFACE; context = EGL14.EGL_NO_CONTEXT
        EGL14.eglReleaseThread()
        // En Android el display lleva cuenta de referencias: no afecta a la interfaz ni a otro export.
        EGL14.eglTerminate(display)
    }

    private companion object {
        const val EGL_RECORDABLE_ANDROID = 0x3142
    }
}
