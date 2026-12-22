package com.juanmamix.tomasvocales.menus

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import com.juanmamix.tomasvocales.App
import com.juanmamix.tomasvocales.Toques
import com.juanmamix.tomasvocales.data.LibraryItem
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Con barra de tres botones, letra grande y poca altura: todo lo que se toca abajo tiene que verse entero y por encima de la barra. */
@RunWith(AndroidJUnit4::class)
class MenusTest : Toques("recorrido") {
    private val fallas = ArrayList<String>()
    private val barra = ctx.resources.let { r -> r.getDimensionPixelSize(r.getIdentifier("navigation_bar_height", "dimen", "android")) }

    /** Saca la foto y anota cuánto aire queda entre cada texto y la barra del sistema. */
    private fun mira(name: String, vararg textos: String) {
        Thread.sleep(500)
        val alto = ins.uiAutomation.takeScreenshot().height
        for (t in textos) {
            val o = busca(t, 4000)
            val b = o?.visibleBounds ?: Rect()
            val aire = alto - barra - b.bottom
            android.util.Log.i("Menus", "$name «$t»: $b, alto $alto, barra $barra, aire $aire")
            if (o == null) fallas += "$name: no se ve «$t»" else if (aire < 0 || b.height() < 20) fallas += "$name: «$t» queda a $aire px de la barra, mide ${b.height()}"
        }
        foto(name)
    }

    @Test fun nadaQuedaAfuera() {
        abrir(); ve("Nueva canción", 60_000); mira("biblioteca", "Nueva canción")
        toca("Ajustes de sonido"); toca("Calibrar auriculares"); mira("calibrar", "Empezar"); d.pressBack(); Thread.sleep(500); d.pressBack()
        toca("Nueva canción"); mira("nueva", "Empezar en blanco"); d.pressBack()
        toca("Repertorio para"); toca("Noche de paz"); toca("Cantar esta"); ve("Escuchar todo"); Thread.sleep(1500)
        val s = (App.repo.items.value.first() as LibraryItem.Ok).song
        mira("cancion", "Mezcla", "Grabar ${s.voices[0].name}")
        toca("Tono"); mira("tono", s.voices.last().name); d.pressBack(); Thread.sleep(400)
        toca("Más opciones"); mira("opciones", "Guardar como MIDI"); toca("Pegar la letra"); Thread.sleep(800); mira("letra", "Poner la letra"); d.pressBack(); Thread.sleep(500)
        if (busca("Poner la letra", 600) != null) { d.pressBack(); Thread.sleep(400) }
        baja("Agregar voz"); toca("Agregar voz"); mira("agregar", "Agregar"); d.pressBack(); Thread.sleep(400)
        toca("Toda la canción"); mira("partes", "Cantar esta parte"); d.pressBack()
        toca("Mezcla"); mira("mezcla", "Escuchar la mezcla"); d.pressBack()
        d.findObject(By.desc("${s.voices[0].name}, sin toma"))!!.click(); mira("voz", "Escuchar y ensayar", "Grabar ${s.voices[0].name}"); d.pressBack()
        toca("Grabar ${s.voices[0].name}"); Thread.sleep(2500); mira("grabar", "Escuchás")
        val g = d.findObject(By.desc("Grabar")).visibleBounds; if (g.bottom > ins.uiAutomation.takeScreenshot().height - barra) fallas += "grabar: el botón rojo termina en ${g.bottom}"
        toca("Escuchás"); mira("que-escuchas", "Listo"); d.pressBack(); Thread.sleep(400); d.pressBack()
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }

    /** El navegador interno trae un MIDI y termina en la elección de voces. La página es de mentira y vive en el teléfono. */
    @Test fun loQueSeBajaEntraSolo() {
        val midi = com.juanmamix.tomasvocales.music.MidiExport.write(com.juanmamix.tomasvocales.music.Catalog.score("noche-de-paz"))
        val html = "<!doctype html><meta name=viewport content='width=device-width'><body style='font-size:28px'><p><a href='/getter-7'>Bajar con boton</a><p><a href='/uploads/coro.mid'>Bajar directo</a>".toByteArray()
        val srv = java.net.ServerSocket(0)
        kotlin.concurrent.thread(isDaemon = true) { while (true) { val c = runCatching { srv.accept() }.getOrNull() ?: break; kotlin.concurrent.thread { runCatching { c.use {
            val path = it.getInputStream().bufferedReader().readLine().orEmpty().split(' ').getOrElse(1) { "/" }
            val file = path.startsWith("/getter") || path.endsWith(".mid"); val b = if (file) midi else html
            it.getOutputStream().apply { write(("HTTP/1.1 200 OK\r\nContent-Type: ${if (file) "application/octet-stream" else "text/html"}\r\n" + (if (path.startsWith("/getter")) "Content-Disposition: attachment; filename=\"Coro de prueba.mid\"\r\n" else "") + "Content-Length: ${b.size}\r\nConnection: close\r\n\r\n").toByteArray()); write(b); flush() }
        } } } } }
        for (boton in listOf("Bajar con boton", "Bajar directo")) {
            abrir(); ve("Nueva canción", 60_000)
            com.juanmamix.tomasvocales.ui.paginaDePrueba = "http://127.0.0.1:${srv.localPort}/"
            toca("Nueva canción"); toca("No tengo el archivo"); mira("buscar", "BitMidi")
            d.findObject(By.clazz("android.widget.EditText")).text = "Coro de prueba"
            d.pressBack(); if (busca("BitMidi", 1500) == null) toca("No tengo el archivo")
            baja("BitMidi"); toca("BitMidi"); ve(boton, 40_000); foto("navegador"); toca(boton)
            ve("Las voces", 30_000); ve("Sumar 4 voces"); foto("bajado")
        }
        com.juanmamix.tomasvocales.ui.paginaDePrueba = null; srv.close()
    }
}
