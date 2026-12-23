package com.juanmamix.tomasvocales

import android.Manifest
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Before
import java.io.File
import java.util.regex.Pattern

/** Lo común de las pruebas que tocan la pantalla como una persona. */
abstract class Toques(carpeta: String) {
    protected val ins = InstrumentationRegistry.getInstrumentation()
    protected val d = UiDevice.getInstance(ins)
    protected val ctx = ins.targetContext
    protected val dir = File(ctx.getExternalFilesDir(null), carpeta).apply { mkdirs() }
    private var n = 0

    @Before fun permisos() {
        Configurator.getInstance().waitForIdleTimeout = 0
        for (p in listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
            runCatching { ins.uiAutomation.grantRuntimePermission(ctx.packageName, p) }
    }

    protected fun foto(name: String) { Thread.sleep(500); d.takeScreenshot(File(dir, "%02d-%s.png".format(++n, name))) }
    protected fun re(t: String) = Pattern.compile(".*" + Pattern.quote(t) + ".*", Pattern.CASE_INSENSITIVE or Pattern.DOTALL)
    protected fun busca(t: String, ms: Long): UiObject2? {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            // Sin esto, lo que entra al desplazar una lista puede no aparecer nunca.
            if (android.os.Build.VERSION.SDK_INT >= 34) ins.uiAutomation.clearCache()
            val o = d.findObject(By.text(re(t))) ?: d.findObject(By.desc(re(t)))
            if (o != null) return o
            Thread.sleep(150)
        }
        return null
    }
    protected fun ve(t: String, ms: Long = 20_000): UiObject2 = busca(t, ms) ?: run { foto("FALTA-${t.filter { it.isLetterOrDigit() }.take(20)}"); error("No aparece «$t». En pantalla: " + d.findObjects(By.pkg(ctx.packageName)).mapNotNull { runCatching { it.text ?: it.contentDescription }.getOrNull() }.joinToString(" | ").take(600)) }
    protected fun toca(t: String, ms: Long = 20_000) { val b = ve(t, ms).visibleBounds; d.click(b.centerX(), b.centerY()); Thread.sleep(400) }

    /** Baja por la lista hasta que aparezca. */
    protected fun baja(t: String) { repeat(8) { if (busca(t, 600) != null) return; d.swipe(d.displayWidth / 2, d.displayHeight * 7 / 10, d.displayWidth / 2, d.displayHeight * 6 / 10, 25); Thread.sleep(400) }; ve(t, 500) }

    protected fun abrir() {
        d.wakeUp()
        ctx.startActivity(ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
