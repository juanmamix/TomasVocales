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
        toca("Grabar ${s.voices[0].name}"); Thread.sleep(2500); mira("grabar", "Escuchás")
        val g = d.findObject(By.desc("Grabar")).visibleBounds; if (g.bottom > ins.uiAutomation.takeScreenshot().height - barra) fallas += "grabar: el botón rojo termina en ${g.bottom}"
        toca("Escuchás"); mira("que-escuchas", "Listo"); d.pressBack(); Thread.sleep(400); d.pressBack()
        assertTrue(fallas.joinToString("\n"), fallas.isEmpty())
    }
}
