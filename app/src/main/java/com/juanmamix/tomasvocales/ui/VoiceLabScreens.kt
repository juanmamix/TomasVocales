package com.juanmamix.tomasvocales.ui

import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.juanmamix.tomasvocales.audio.LatencyTest
import com.juanmamix.tomasvocales.audio.RangeTest
import com.juanmamix.tomasvocales.data.Settings
import com.juanmamix.tomasvocales.data.VocalRange
import com.juanmamix.tomasvocales.music.NoteNames

fun nota(m: Int) = runCatching { NoteNames.of(m) }.getOrDefault("$m")

/**
 * Barrido de rango: una escalera vertical, un peldaño por semitono (Do2 a Do6). Cada nota que sostenés
 * se entinta; el rango crece hacia arriba y hacia abajo.
 */
@Composable
fun RangeScreen(st: RangeTest.State, saved: VocalRange?, result: VocalRange?, back: () -> Unit, start: () -> Unit, stop: () -> Unit, use: () -> Unit) {
    val color = Ink.voz(2)
    Column(Modifier.fillMaxSize()) {
        Encabezado("Tu rango", back)
        Row(Modifier.weight(1f).fillMaxWidth()) {
            Escalera(st, if (st.running) null else result ?: saved, color, Modifier.weight(.52f).fillMaxSize())
            Column(Modifier.weight(.48f).fillMaxSize().padding(start = 16.dp, end = Margen), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val cur = st.current
                if (st.running) {
                    T(cur?.let { nota(Math.round(it.midi)) } ?: "—", Tipo.nota.copy(fontSize = 64.sp, lineHeight = 68.sp), color = if (cur != null) Ink.texto else Ink.linea, maxLines = 1)
                    T(when { st.low == null -> "Hacé «aaa» en una nota cómoda y sostenela."; (st.high!! - st.low!!) < 8 -> "Ahora bajá de a poco hasta tu nota más grave."; else -> "Subí de a poco, sin forzar. Cuando no llegues más, tocá Listo." }, Tipo.cuerpo.copy(fontSize = 17.sp, lineHeight = 23.sp))
                    Spacer(Modifier.weight(1f))
                    if (st.low != null) { T("Más grave", Tipo.dato); T(nota(st.low), Tipo.accion); T("Más aguda", Tipo.dato); T(nota(st.high!!), Tipo.accion) }
                } else {
                    val r = result ?: saved
                    if (r != null) {
                        T("${nota(r.low)} a ${nota(r.high)}", Tipo.lejos.copy(fontSize = 34.sp, lineHeight = 38.sp))
                        T("Cómodo de ${nota(r.comfortLow)} a ${nota(r.comfortHigh)}.", Tipo.cuerpo)
                        T("Se parece a ${cuerda(r)}.", Tipo.cuerpo, color = Ink.tenue)
                    } else T("Barré con la voz de lo más grave a lo más agudo. Marco las notas que sostenés y después ajusto las canciones a ese rango.", Tipo.cuerpo)
                    if (st.error != null) T(st.error, Tipo.cuerpo, color = Ink.rubrica)
                }
                Spacer(Modifier.height(16.dp))
            }
        }
        Vumetro(if (st.running) st.level else 0f, Modifier.fillMaxWidth().height(6.dp))
        when {
            st.running -> Banda("Listo", stop, bg = color, glyph = G.CHECK)
            result != null -> { Tecla("Repetir", start, Modifier.fillMaxWidth(), height = 56.dp); Banda("Usar este rango", use, bg = color, glyph = G.CHECK) }
            else -> Banda(if (saved == null) "Empezar" else "Medir de nuevo", start, glyph = G.MIC)
        }
    }
}

/** Orientativo: por el centro de la zona cómoda. */
fun cuerda(r: VocalRange): String { val c = (r.comfortLow + r.comfortHigh) / 2; return when { c < 50 -> "un bajo"; c < 54 -> "un barítono"; c < 59 -> "un tenor"; c < 64 -> "una contralto"; c < 68 -> "una mezzo"; else -> "una soprano" } }

@Composable
private fun Escalera(st: RangeTest.State, r: VocalRange?, color: Color, modifier: Modifier) {
    val tm = rememberTextMeasurer()
    Canvas(modifier) {
        val lo = 34; val hi = 85; val h = size.height / (hi - lo + 1); val x0 = 52.dp.toPx()
        for (m in lo..hi) {
            val y = size.height - (m - lo + 1) * h; val black = Math.floorMod(m, 12) in setOf(1, 3, 6, 8, 10)
            val held = st.held[m] ?: 0f
            val inR = r != null && m in r.low..r.high; val comfy = r != null && m in r.comfortLow..r.comfortHigh
            val w = (size.width - x0) * (if (black) .62f else 1f)
            drawRect(Ink.superficie, Offset(x0, y + 1), Size(w, h - 2))
            if (held > 0) drawRect(color, Offset(x0, y + 1), Size(w * (held / 1f).coerceIn(.25f, 1f), h - 2))
            if (inR) drawRect(if (comfy) color else Ink.linea, Offset(x0, y + 1), Size(w, h - 2))
            if (Math.floorMod(m, 12) == 0) { val l = tm.measure(nota(m), Tipo.dato); drawText(l, topLeft = Offset(Margen.toPx() - 6.dp.toPx(), y + h / 2 - l.size.height / 2)) }
        }
        st.current?.let { p -> val y = size.height - (p.midi - lo + .5f) * h; if (y in 0f..size.height) drawRect(Ink.texto, Offset(x0 - 8.dp.toPx(), y - 2.dp.toPx()), Size(size.width - x0 + 8.dp.toPx(), 4.dp.toPx())) }
    }
}

/** Calibración: un bloque que late y una fila de teselas que se llenan con cada aplauso. */
@Composable
fun CalibrateScreen(st: LatencyTest.State, route: String?, headphones: Boolean, current: Double?, cameraDelay: Double, back: () -> Unit, start: (Boolean) -> Unit, stop: () -> Unit, tap: (Long) -> Unit = {}, camera: (Double) -> Unit) {
    val done = st.latencyMs
    var touch by remember { mutableStateOf(st.touch) }
    val onTap by rememberUpdatedState(tap)
    // Midiendo con toques, vale toda la pantalla. Importa el instante en que el dedo apoya, no cuando se levanta.
    Column(Modifier.fillMaxSize().then(if (st.running && touch) Modifier.pointerInput(Unit) {
        awaitPointerEventScope { while (true) { val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial); e.changes.firstOrNull { it.changedToDownIgnoreConsumed() }?.let { onTap(it.uptimeMillis) } } }
    } else Modifier)) {
        Encabezado(if (touch) "Tic, tic, toque" else "Tic, tic, palma", back, if (headphones) route else "Conectá los auriculares que usás para grabar")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Margen), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            if (!st.running) Riel(listOf(false to "Aplaudiendo", true to "Tocando la pantalla"), touch, { touch = it })
            val pulse = remember { Animatable(0f) }
            // Con toques, el cuadro late cuando tocás y no con el golpe: si no, se termina siguiendo la luz y no el sonido.
            LaunchedEffect(if (touch) st.taps else st.beat, st.countIn) { if (st.running && (!touch || st.countIn > 0 || st.taps > 0)) { pulse.snapTo(1f); pulse.animateTo(0f, tween(500)) } }
            Box(Modifier.size(240.dp).drawBehind { drawRect(Ink.superficie); drawRect(Ink.texto, alpha = pulse.value) }, contentAlignment = Alignment.Center) {
                val fg = if (pulse.value > .5f) Ink.fondo else Ink.texto
                when {
                    done != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) { T("${Math.round(done)}", Tipo.nota); T("milisegundos", Tipo.dato) }
                    st.running && st.countIn > 0 -> T("${st.countIn}", Tipo.titulo.copy(fontSize = 160.sp, lineHeight = 170.sp, color = fg))
                    st.running && touch && st.taps == 0 -> T("Tocá acá, o donde quieras", Tipo.accion.copy(color = fg), Modifier.padding(24.dp), align = androidx.compose.ui.text.style.TextAlign.Center)
                    st.running -> T("${if (touch) st.taps else st.beat}", Tipo.nota.copy(color = fg))
                    current != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) { T("${Math.round(current)}", Tipo.nota, color = Ink.tenue); T("medidos la última vez", Tipo.dato) }
                    else -> Glyph(G.EAR, Ink.linea, 96.dp)
                }
            }
            Canvas(Modifier.fillMaxWidth().height(24.dp)) {
                val g = 4.dp.toPx(); val w = (size.width - g * (st.total - 1)) / st.total
                for (i in 0 until st.total) { val o = Offset(i * (w + g), 0f); if (i in st.detected || done != null) drawRect(Ink.voz(2), o, Size(w, size.height)) else drawRect(if (st.running && i == st.beat - 1) Ink.texto else Ink.linea, o + Offset(1f, 1f), Size(w - 2, size.height - 2), style = Stroke(2.dp.toPx())) }
            }
            when {
                st.error != null -> T(st.error, Tipo.cuerpo, color = Ink.rubrica)
                done != null -> T("Guardado para ${route ?: "estos auriculares"}. Tus ${if (st.touch) "toques" else "aplausos"} variaron ±${Math.round(st.spreadMs ?: 0.0)} ms.", Tipo.cuerpo)
                else -> T("Cada golpe viene avisado por dos tics suaves: escuchás tic, tic, y ${if (touch) "tocás la pantalla" else "aplaudís"} justo con el fuerte. Son ${st.total} veces, con pausas desparejas a propósito. Si cambiás de auriculares, calibrá de nuevo.", Tipo.cuerpo, color = Ink.tenue)
            }
            if (!st.running) Column {
                T("Imagen y sonido", Tipo.fila, Modifier.padding(top = 8.dp, bottom = 8.dp))
                T("Si en el video la boca se ve atrasada, subilo. Vale para todas las tomas, sin regrabar.", Tipo.dato, Modifier.padding(bottom = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) { Tecla("−10", { camera(cameraDelay - 10) }); T("${cameraDelay.toInt()} ms", Tipo.fila, Modifier.weight(1f), align = androidx.compose.ui.text.style.TextAlign.Center); Tecla("+10", { camera(cameraDelay + 10) }) }
                Spacer(Modifier.height(24.dp))
            }
        }
        if (!touch) Vumetro(if (st.running) st.level else 0f, Modifier.fillMaxWidth().height(6.dp))
        if (st.running) Banda("Cancelar", stop, bg = Ink.superficie, fg = Ink.texto) else Banda(if (done != null || current != null) "Medir de nuevo" else "Empezar", { start(touch) }, enabled = headphones, glyph = G.EAR)
    }
}

data class TrashItem(val songId: String, val voiceId: String, val takeId: String, val text: String, val detail: String)

@Composable
fun SettingsScreen(s: Settings, route: String?, calibrated: Double?, used: Long, trash: List<TrashItem>, modelReady: Boolean, back: () -> Unit, range: () -> Unit, calibrate: () -> Unit, restore: (TrashItem) -> Unit, empty: () -> Unit, importBackup: () -> Unit, deleteModel: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    var legal by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().sobreLaBarra().verticalScroll(rememberScrollState())) {
        Encabezado("Tu voz y tu equipo", back)
        Opcion("Rango vocal", range, G.KEY, s.range?.let { "${nota(it.low)} a ${nota(it.high)}, cómodo de ${nota(it.comfortLow)} a ${nota(it.comfortHigh)}" } ?: "Sin medir")
        Opcion("Calibrar auriculares", calibrate, G.EAR, (route ?: "Sin auriculares") + (calibrated?.let { ": ${Math.round(it)} ms" } ?: ": sin calibrar"))
        Seccion("Espacio")
        T("Tus canciones ocupan ${peso(used)}.", Tipo.cuerpo, Modifier.padding(horizontal = Margen, vertical = 4.dp))
        Opcion("Abrir una copia de seguridad", importBackup, G.RESTORE, "Un archivo .coro que guardaste antes")
        if (modelReady) Opcion("Borrar el separador de voces", deleteModel, G.TRASH, "Libera 30 MB. Se vuelve a bajar si lo usás.")
        Seccion("Papelera")
        if (trash.isEmpty()) T("Vacía.", Tipo.cuerpo, Modifier.padding(horizontal = Margen), Ink.tenue)
        trash.forEach { t -> Opcion(t.text, { restore(t) }, G.RESTORE, t.detail) }
        if (trash.isNotEmpty()) Opcion("Vaciar la papelera", { confirm = true }, G.TRASH, danger = true)
        Seccion("Créditos")
        T("Separación de voces: modelo UVR MDX-Net de Anjok07 y aufr33, con ONNX Runtime. Transcripción: Basic Pitch, de Spotify (Apache 2.0). Tipografías: Grenze Gotisch y Archivo, de Omnibus-Type (OFL). Todo corre en tu teléfono.", Tipo.dato, Modifier.padding(horizontal = Margen))
        Opcion("Licencias", { legal = true })
        Spacer(Modifier.height(16.dp))
    }
    if (legal) {
        val am = androidx.compose.ui.platform.LocalContext.current.assets
        val text = remember { licencias(am) }
        Hoja({ legal = false }, "Licencias") { T(text, Tipo.dato, Modifier.padding(horizontal = Margen, vertical = 8.dp)) }
    }
    if (confirm) Confirmar("¿Vaciar la papelera?", "Esas tomas no se recuperan más.", "Vaciar", empty, { confirm = false }, danger = true)
}

private fun licencias(a: android.content.res.AssetManager, dir: String = "licenses"): String =
    a.list(dir).orEmpty().joinToString("\n\n") { n -> val p = "$dir/$n"; if (a.list(p).isNullOrEmpty()) a.open(p).bufferedReader().use { it.readText().trim() } else licencias(a, p) }
