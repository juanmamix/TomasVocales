package com.juanmamix.tomasvocales.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.juanmamix.tomasvocales.data.Voice

/** Cuánto se llena la capitular: sin tomas 0, con tomas ½, con toma final 1. */
fun llenado(v: Voice) = if (v.finalTake != null) 1f else if (v.activeTakes.isNotEmpty()) .5f else 0f
/** Lo mismo, contando solo las tomas del tramo activo. */
fun llenado(s: com.juanmamix.tomasvocales.data.Song, v: Voice) = if (v.finalTake != null) 1f else if (com.juanmamix.tomasvocales.data.Songs.takesInFocus(s, v).isNotEmpty()) .5f else 0f
fun estado(v: Voice) = when {
    v.finalTake != null -> "toma final lista"
    v.activeTakes.isNotEmpty() -> "falta elegir"
    else -> "sin toma"
}

/**
 * LA pieza del sistema: bloque cuadrado del color de la voz con su inicial gótica. Se llena desde abajo
 * como tinta. Es la misma en la lista, la grabación, la mezcla y la celda del video.
 */
@Composable
fun Capitular(initial: String, color: Color, fill: Float, size: Dp, modifier: Modifier = Modifier, label: String? = null) {
    val f by animateFloatAsState(fill, tween(240, easing = Curva), label = "tinta")
    val tm = rememberTextMeasurer()
    Box(modifier.size(size).semantics { if (label != null) contentDescription = label }.drawBehind {
        val px = this.size.height * (if (initial.length > 1) .86f else 1.24f)
        val style = Tipo.titulo.copy(fontSize = (px / density / fontScale).sp, lineHeight = (px / density / fontScale).sp, fontWeight = androidx.compose.ui.text.font.FontWeight(700))
        val l = tm.measure(initial, style, softWrap = false, maxLines = 1)
        val at = Offset((this.size.width - l.size.width) / 2, (this.size.height - l.size.height) / 2 - px * .03f)
        val top = this.size.height * (1 - f)
        val sw = 2.dp.toPx()
        drawRect(color, Offset(sw / 2, sw / 2), Size(this.size.width - sw, this.size.height - sw), style = Stroke(sw))
        clipRect(bottom = top) { drawText(l, color, at) }
        clipRect(top = top) { drawRect(color); drawText(l, Ink.fondo, at) }
    })
}

@Composable
fun Capitular(v: Voice, size: Dp, modifier: Modifier = Modifier, fill: Float = llenado(v)) =
    Capitular(v.initial, Ink.voz(v.colorIndex), fill, size, modifier, "${v.name}, ${estado(v)}")

/** Acción principal: banda de borde a borde, abajo, donde llega el pulgar. */
@Composable
fun Banda(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, bg: Color = Ink.texto, fg: Color = Ink.fondo, enabled: Boolean = true, glyph: G? = null) {
    Box(modifier.fillMaxWidth().background(if (enabled) bg else Ink.superficie).clickable(enabled = enabled, role = Role.Button, onClick = onClick).windowInsetsPadding(WindowInsets.navigationBars)) {
        Row(Modifier.fillMaxWidth().height(72.dp).padding(horizontal = Margen), verticalAlignment = Alignment.CenterVertically) {
            T(text, Tipo.accion, Modifier.weight(1f), if (enabled) fg else Ink.linea, maxLines = 1)
            if (glyph != null) Glyph(glyph, if (enabled) fg else Ink.linea)
        }
    }
}

/** Botón secundario rectangular, para filas de acciones. */
@Composable
fun Tecla(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, on: Boolean = false, enabled: Boolean = true, glyph: G? = null, color: Color = Ink.texto, height: Dp = 48.dp) {
    val fg = when { !enabled -> Ink.linea; on -> Ink.fondo; else -> color }
    Row(
        modifier.heightIn(min = height).background(if (on) color else Ink.superficie).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (glyph != null) Glyph(glyph, fg, 20.dp)
        T(text, Tipo.fila.copy(fontSize = 15.sp, lineHeight = 18.sp), color = fg, maxLines = 2)
    }
}

/** Selector de opciones excluyentes: un solo riel, sin huecos. */
@Composable
fun <A> Riel(options: List<Pair<A, String>>, selected: A, onSelect: (A) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().background(Ink.superficie)) {
        options.forEach { (v, label) ->
            val on = v == selected
            Box(Modifier.weight(1f).height(48.dp).background(if (on) Ink.texto else Color.Transparent).selectable(on, role = Role.RadioButton) { onSelect(v) }.padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                T(label, Tipo.dato.copy(fontSize = 14.sp), color = if (on) Ink.fondo else Ink.texto, maxLines = 2, align = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

@Composable
fun Interruptor(text: String, on: Boolean, onChange: (Boolean) -> Unit, detail: String? = null, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, role = Role.Switch) { onChange(it) }.padding(horizontal = Margen, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            T(text, Tipo.cuerpo)
            if (detail != null) T(detail, Tipo.dato)
        }
        val f by animateFloatAsState(if (on) 1f else 0f, tween(160, easing = Curva), label = "sw")
        Box(Modifier.size(44.dp, 24.dp).drawBehind {
            drawRect(Ink.linea, style = Stroke(2.dp.toPx()))
            val s = size.height - 8.dp.toPx()
            if (f > 0) drawRect(Ink.texto.copy(alpha = f))
            drawRect(if (f > .5f) Ink.fondo else Ink.linea, Offset(4.dp.toPx() + (size.width - s - 8.dp.toPx()) * f, 4.dp.toPx()), Size(s, s))
        })
    }
}

/** Fader horizontal de 48dp: el nivel vive dentro del riel. Doble toque vuelve a [reset]. */
@Composable
fun Fader(value: Float, onChange: (Float) -> Unit, color: Color, modifier: Modifier = Modifier, level: Float = 0f, reset: Float = .8f, label: String = "Volumen", enabled: Boolean = true, centered: Boolean = false) {
    Box(modifier.height(48.dp).semantics { contentDescription = "$label ${(value * 100).toInt()} por ciento" }.faderGestures(enabled, reset, onChange).drawBehind {
        val c = if (enabled) color else Ink.linea
        drawRect(Ink.superficie)
        val x = value.coerceIn(0f, 1f) * size.width
        if (centered) {
            val m = size.width / 2
            drawRect(c.copy(alpha = .35f), Offset(minOf(m, x), 0f), Size(kotlin.math.abs(x - m), size.height))
            drawRect(Ink.linea, Offset(m - 1, 0f), Size(2f, size.height))
        } else {
            drawRect(c.copy(alpha = .28f), size = Size(x, size.height))
            drawRect(c.copy(alpha = .75f), Offset(0f, size.height - 6.dp.toPx()), Size(x * level.coerceIn(0f, 1f), 6.dp.toPx()))
        }
        drawRect(c, Offset((x - 2.dp.toPx()).coerceIn(0f, size.width - 4.dp.toPx()), 0f), Size(4.dp.toPx(), size.height))
    })
}

/** Encabezado: volver, título gótico, línea de dato y acciones. */
@Composable
fun Encabezado(title: String, onBack: (() -> Unit)?, sub: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = if (onBack != null) 8.dp else Margen, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) GlyphButton(G.BACK, "Volver", onBack)
            Spacer(Modifier.weight(1f))
            actions()
        }
        T(title, if (title.length > 16) Tipo.titulo2 else Tipo.titulo, Modifier.padding(horizontal = Margen), maxLines = 2)
        if (sub != null) T(sub, Tipo.dato, Modifier.padding(start = Margen, end = Margen, top = 6.dp))
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
fun Seccion(text: String, modifier: Modifier = Modifier) = T(text, Tipo.fila, modifier.padding(start = Margen, end = Margen, top = 24.dp, bottom = 8.dp))

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tocar(onClick: () -> Unit, onLong: (() -> Unit)? = null) = combinedClickable(onClick = onClick, onLongClick = onLong)

/** Hoja que sube desde abajo: menús, confirmaciones, ajustes puntuales. */
@Composable
fun Hoja(onClose: () -> Unit, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            Box(Modifier.weight(1f).fillMaxWidth().clickable(indication = null, interactionSource = null, onClick = onClose))
            Column(
                Modifier.fillMaxWidth().background(Ink.superficie).windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)).verticalScroll(rememberScrollState()),
            ) {
                Box(Modifier.fillMaxWidth().height(4.dp).background(Ink.texto))
                if (title != null) T(title, Tipo.titulo2, Modifier.padding(horizontal = Margen, vertical = 16.dp))
                content()
            }
        }
    }
}

@Composable
fun Opcion(text: String, onClick: () -> Unit, glyph: G? = null, detail: String? = null, danger: Boolean = false) {
    val c = if (danger) Ink.rubrica else Ink.texto
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = Margen, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        if (glyph != null) Glyph(glyph, c)
        Column { T(text, Tipo.fila, color = c); if (detail != null) T(detail, Tipo.dato) }
    }
}

@Composable
fun Confirmar(title: String, text: String?, yes: String, onYes: () -> Unit, onClose: () -> Unit, danger: Boolean = false) = Hoja(onClose, title) {
    if (text != null) T(text, Tipo.cuerpo, Modifier.padding(horizontal = Margen), Ink.tenue)
    Spacer(Modifier.height(20.dp))
    Row(Modifier.fillMaxWidth().height(64.dp)) {
        Box(Modifier.weight(1f).fillMaxHeight().background(Ink.alta).clickable(onClick = onClose).padding(horizontal = Margen), contentAlignment = Alignment.CenterStart) { T("Cancelar", Tipo.accion) }
        Box(Modifier.weight(1f).fillMaxHeight().background(if (danger) Ink.rubrica else Ink.texto).clickable { onYes(); onClose() }.padding(horizontal = Margen), contentAlignment = Alignment.CenterStart) { T(yes, Tipo.accion, color = Ink.fondo) }
    }
}

@Composable
fun Campo(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, lines: Int = 1) {
    Column(modifier.fillMaxWidth()) {
        T(hint, Tipo.dato)
        BasicTextField(
            value, onChange, Modifier.fillMaxWidth().padding(top = 4.dp).background(Ink.hondo).padding(horizontal = 14.dp, vertical = 14.dp),
            textStyle = Tipo.cuerpo.copy(fontSize = 17.sp), singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 12,
            cursorBrush = SolidColor(Ink.texto), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
    }
}

/** Estado vacío: capitular en contorno, una frase y nada más. */
@Composable
fun Vacio(initial: String, title: String, text: String?, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = Margen), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Capitular(initial, Ink.linea, 0f, 160.dp)
        T(title, Tipo.titulo2)
        if (text != null) T(text, Tipo.cuerpo, color = Ink.tenue)
    }
}

@Composable
fun Aviso(text: String, onClick: (() -> Unit)? = null, color: Color = Ink.texto, action: String? = null) {
    Row(Modifier.fillMaxWidth().background(Ink.superficie).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(4.dp).height(56.dp).background(color))
        T(text, Tipo.cuerpo, Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 10.dp))
        if (action != null) T(action, Tipo.fila, Modifier.padding(end = Margen))
    }
}

/** La capitular estirada a la forma de una celda del video. */
@Composable
fun CeldaTinta(initial: String, color: Color, fill: Float, modifier: Modifier) {
    val f by animateFloatAsState(fill, tween(400, easing = Curva), label = "celda")
    val tm = rememberTextMeasurer()
    Box(modifier.drawBehind {
        val px = minOf(size.width, size.height) * .8f
        val st = Tipo.titulo.copy(fontSize = (px / density / fontScale).sp, lineHeight = (px / density / fontScale).sp)
        val l = tm.measure(initial, st, softWrap = false, maxLines = 1)
        val at = Offset((size.width - l.size.width) / 2, (size.height - l.size.height) / 2)
        val top = size.height * (1 - f); val sw = 2.dp.toPx()
        drawRect(color, Offset(sw / 2, sw / 2), Size(size.width - sw, size.height - sw), style = Stroke(sw))
        clipRect(bottom = top) { drawText(l, color, at) }
        clipRect(top = top) { drawRect(color); drawText(l, Ink.fondo, at) }
    })
}
