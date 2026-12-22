package com.juanmamix.tomasvocales.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Íconos propios, rectos y de trazo parejo, en una grilla de 24. */
enum class G { PLAY, PAUSE, STOP, BACK, PLUS, MORE, TRASH, SHARE, LOOP, UP, DOWN, CLOSE, MIC, MIX, VIDEO, CHECK, RESTORE, YOUTUBE, PREV, KEY, EAR }

@Composable
fun Glyph(g: G, color: Color = Ink.texto, size: Dp = 24.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { glyph(g, color) }
}

@Composable
fun GlyphButton(g: G, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Ink.texto, enabled: Boolean = true, box: Dp = 48.dp) {
    Box(
        modifier.size(box).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Glyph(g, if (enabled) color else Ink.linea) }
}

private fun DrawScope.glyph(g: G, c: Color) {
    val u = size.width / 24f
    fun o(x: Float, y: Float) = Offset(x * u, y * u)
    val w = 2f * u
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(c, o(x1, y1), o(x2, y2), w)
    fun rect(x: Float, y: Float, rw: Float, rh: Float) = drawRect(c, o(x, y), Size(rw * u, rh * u))
    fun poly(vararg p: Float, fill: Boolean = true, close: Boolean = true) {
        val path = Path().apply {
            moveTo(p[0] * u, p[1] * u)
            for (i in 2 until p.size step 2) lineTo(p[i] * u, p[i + 1] * u)
            if (close) close()
        }
        if (fill) drawPath(path, c) else drawPath(path, c, style = Stroke(w))
    }
    when (g) {
        G.PLAY -> poly(7f, 4f, 20f, 12f, 7f, 20f)
        G.PAUSE -> { rect(6f, 4f, 4f, 16f); rect(14f, 4f, 4f, 16f) }
        G.STOP -> rect(5f, 5f, 14f, 14f)
        G.BACK -> { poly(13f, 4f, 5f, 12f, 13f, 20f, fill = false, close = false); line(5f, 12f, 21f, 12f) }
        G.PLUS -> { rect(11f, 4f, 2f, 16f); rect(4f, 11f, 16f, 2f) }
        G.MORE -> { rect(10.5f, 4f, 3f, 3f); rect(10.5f, 10.5f, 3f, 3f); rect(10.5f, 17f, 3f, 3f) }
        G.TRASH -> { line(4f, 6f, 20f, 6f); rect(9f, 3f, 6f, 2f); poly(6f, 8f, 18f, 8f, 17f, 21f, 7f, 21f, fill = false) }
        G.SHARE -> { line(12f, 3f, 12f, 15f); poly(7f, 8f, 12f, 3f, 17f, 8f, fill = false, close = false); poly(5f, 12f, 5f, 21f, 19f, 21f, 19f, 12f, fill = false, close = false) }
        G.LOOP -> { poly(5f, 14f, 5f, 7f, 18f, 7f, fill = false, close = false); poly(19f, 10f, 19f, 17f, 6f, 17f, fill = false, close = false); poly(15f, 3f, 20f, 7f, 15f, 11f); poly(9f, 13f, 4f, 17f, 9f, 21f) }
        G.UP -> { line(12f, 5f, 12f, 21f); poly(6f, 11f, 12f, 4f, 18f, 11f, fill = false, close = false) }
        G.DOWN -> { line(12f, 3f, 12f, 19f); poly(6f, 13f, 12f, 20f, 18f, 13f, fill = false, close = false) }
        G.CLOSE -> { line(5f, 5f, 19f, 19f); line(19f, 5f, 5f, 19f) }
        G.MIC -> { rect(9f, 3f, 6f, 10f); poly(5f, 10f, 5f, 16f, 19f, 16f, 19f, 10f, fill = false, close = false); line(12f, 16f, 12f, 21f) }
        G.MIX -> { line(6f, 3f, 6f, 21f); line(12f, 3f, 12f, 21f); line(18f, 3f, 18f, 21f); rect(3f, 13f, 6f, 3f); rect(9f, 6f, 6f, 3f); rect(15f, 10f, 6f, 3f) }
        G.VIDEO -> { rect(4f, 3f, 7f, 8f); rect(13f, 3f, 7f, 8f); rect(4f, 13f, 7f, 8f); rect(13f, 13f, 7f, 8f) }
        G.CHECK -> poly(4f, 12f, 10f, 18f, 21f, 6f, fill = false, close = false)
        G.RESTORE -> { poly(9f, 4f, 4f, 9f, 9f, 14f, fill = false, close = false); poly(4f, 9f, 19f, 9f, 19f, 19f, 8f, 19f, fill = false, close = false) }
        G.YOUTUBE -> { poly(2f, 5f, 22f, 5f, 22f, 19f, 2f, 19f, fill = false); poly(10f, 8.5f, 16f, 12f, 10f, 15.5f) }
        G.PREV -> { rect(4f, 4f, 3f, 16f); poly(20f, 4f, 20f, 20f, 8f, 12f) }
        G.KEY -> { line(8f, 3f, 8f, 21f); line(16f, 3f, 16f, 21f); line(4f, 10f, 20f, 8f); line(4f, 17f, 20f, 15f) }
        G.EAR -> { rect(3f, 12f, 4f, 8f); rect(17f, 12f, 4f, 8f); poly(4f, 12f, 4f, 5f, 20f, 5f, 20f, 12f, fill = false, close = false) }
    }
}
