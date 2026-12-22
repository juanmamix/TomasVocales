package com.juanmamix.tomasvocales.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.juanmamix.tomasvocales.R
import com.juanmamix.tomasvocales.music.TimedLine
import kotlin.math.ceil

/** Textos blancos (premultiplicados, para teñir en GL) rasterizados con las tipografías de la app. */
internal class TextSprites(context: Context) {
    private val gothic = runCatching { ResourcesCompat.getFont(context, R.font.grenze_gotisch) }.getOrNull() ?: Typeface.SERIF
    private val sans = runCatching { ResourcesCompat.getFont(context, R.font.archivo) }.getOrNull() ?: Typeface.DEFAULT_BOLD

    private fun paint(face: Typeface, px: Float, weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = face; textSize = px; color = Color.WHITE
        fontVariationSettings = "'wght' $weight"
    }

    /** Inicial centrada en un cuadrado de [GLYPH] px (potencia de dos, para poder achicarla con mipmaps). */
    class Glyph(val bitmap: Bitmap, /** Caja del dibujo dentro del cuadrado, 0..1. */ val l: Float, val t: Float, val r: Float, val b: Float)

    fun glyph(text: String, shadow: Boolean): Glyph {
        val p = paint(gothic, 400f, 700)
        val box = Rect()
        p.getTextBounds(text, 0, text.length, box)
        val room = GLYPH * if (shadow) 0.72f else 0.96f
        val k = minOf(room / box.width().coerceAtLeast(1), room / box.height().coerceAtLeast(1), 1.15f)
        p.textSize *= k
        p.getTextBounds(text, 0, text.length, box)
        val bmp = Bitmap.createBitmap(GLYPH, GLYPH, Bitmap.Config.ARGB_8888)
        val x = (GLYPH - box.width()) / 2f - box.left
        val y = (GLYPH - box.height()) / 2f - box.top
        val c = Canvas(bmp)
        if (shadow) {
            val s = TextPaint(p).apply { setShadowLayer(GLYPH * 0.07f, 0f, GLYPH * 0.012f, Color.argb(210, 0, 0, 0)); color = Color.argb(255, 0, 0, 0) }
            c.drawText(text, x, y, s)
            s.clearShadowLayer(); s.style = Paint.Style.STROKE; s.strokeWidth = GLYPH * 0.035f; s.strokeJoin = Paint.Join.ROUND
            s.color = Color.argb(150, 8, 20, 25)
            c.drawText(text, x, y, s)
        }
        c.drawText(text, x, y, p)
        val g = GLYPH.toFloat()
        return Glyph(bmp, (x + box.left) / g, (y + box.top) / g, (x + box.right) / g, (y + box.bottom) / g)
    }

    /** Título (y subtítulo) centrado, de hasta [maxW] px de ancho. */
    fun title(title: String, subtitle: String, maxW: Int, px: Float): Bitmap {
        val p = paint(gothic, px, 700)
        val pad = (px * 0.35f).toInt()
        val w = maxW - 2 * pad
        // Que entre en tres renglones como mucho.
        var a = wrap(title, p, w)
        while (a.lineCount > 3 && p.textSize > px * 0.5f) { p.textSize *= 0.9f; a = wrap(title, p, w) }
        val sp = paint(sans, px * 0.3f, 560)
        val b = if (subtitle.isBlank()) null else wrap(subtitle, sp, w)
        val h = a.height + (b?.let { it.height + (px * 0.12f).toInt() } ?: 0) + 2 * pad
        val bmp = Bitmap.createBitmap(maxW, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate(pad.toFloat(), pad.toFloat())
        shadowed(p, px) { a.draw(c) }
        if (b != null) {
            c.translate(0f, a.height + px * 0.12f)
            shadowed(sp, px * 0.6f) { b.draw(c) }
        }
        return bmp
    }

    /** Renglón de letra ya partido en filas, con la posición de cada sílaba para el barrido de color. */
    class LyricSprite(val bitmap: Bitmap, val rows: List<Row>) {
        class Row(val top: Int, val bottom: Int, val syllables: List<Syl>)
        class Syl(val x0: Float, val x1: Float, val startMs: Int, val endMs: Int)
    }

    fun lyric(line: TimedLine, maxW: Int, px: Float): LyricSprite {
        val p = paint(sans, px, 720)
        val pad = (px * 0.45f).toInt()
        val room = (maxW - 2 * pad).toFloat()
        // Palabras = sílabas consecutivas hasta la que termina en espacio.
        class Piece(val text: String, val start: Int, val end: Int)
        val words = ArrayList<List<Piece>>()
        var cur = ArrayList<Piece>()
        for (s in line.syllables) {
            val chunks = if (s.text.trim().contains(' ')) s.text.trim().split(Regex("\\s+")).map { "$it " } else listOf(s.text)
            for ((i, ch) in chunks.withIndex()) {
                val d = (s.endMs - s.startMs) / chunks.size
                cur.add(Piece(ch, s.startMs + d * i, s.startMs + d * (i + 1)))
                if (ch.endsWith(" ")) { words.add(cur); cur = ArrayList() }
            }
        }
        if (cur.isNotEmpty()) words.add(cur)
        fun width(ws: List<List<Piece>>) = p.measureText(ws.joinToString("") { w -> w.joinToString("") { it.text } }.trimEnd())

        val rows = ArrayList<List<List<Piece>>>()
        fun split() {
            rows.clear()
            val total = width(words)
            val want = ceil(total / room).toInt().coerceAtLeast(1)
            // Filas parejas: mejor dos medianas que una llena y otra con una palabra sola.
            val aim = if (want == 1) room else minOf(room, total / want * 1.15f)
            var row = ArrayList<List<Piece>>()
            for (w in words) {
                if (row.isNotEmpty() && width(row + listOf(w)) > (if (rows.size == want - 1) room else aim)) { rows.add(row); row = ArrayList() }
                row.add(w)
            }
            if (row.isNotEmpty()) rows.add(row)
        }
        split()
        while ((rows.size > 2 || rows.any { width(it) > room }) && p.textSize > px * 0.55f) { p.textSize *= 0.92f; split() }

        val fm = p.fontMetrics
        val lh = ceil((fm.descent - fm.ascent) * 1.04f).toInt()
        val bmp = Bitmap.createBitmap(maxW, lh * rows.size + 2 * pad, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val out = rows.mapIndexed { r, ws ->
            val pieces = ws.flatten()
            val text = pieces.joinToString("") { it.text }.trimEnd()
            val x0 = (maxW - p.measureText(text)) / 2
            val y = pad + r * lh - fm.ascent
            shadowed(p, px * 1.15f) { c.drawText(text, x0, y, p) }
            var n = 0
            LyricSprite.Row(if (r == 0) 0 else pad + r * lh, if (r == rows.size - 1) bmp.height else pad + (r + 1) * lh, pieces.map { s ->
                val a = x0 + p.measureText(text, 0, minOf(n, text.length))
                n += s.text.length
                LyricSprite.Syl(a, x0 + p.measureText(text, 0, minOf(n, text.length)), s.start, s.end)
            })
        }
        return LyricSprite(bmp, out)
    }

    /** Dibuja dos veces: contorno y sombra oscuros, y encima el texto limpio. */
    private inline fun shadowed(p: TextPaint, px: Float, draw: () -> Unit) {
        p.color = Color.argb(190, 8, 20, 25)
        p.style = Paint.Style.STROKE
        p.strokeJoin = Paint.Join.ROUND
        p.strokeWidth = px * 0.09f
        p.setShadowLayer(px * 0.16f, 0f, px * 0.03f, Color.argb(200, 0, 0, 0))
        draw()
        p.clearShadowLayer()
        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        draw()
    }

    private fun wrap(t: String, p: TextPaint, w: Int) = StaticLayout.Builder.obtain(t, 0, t.length, p, w)
        .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, 0.9f).setIncludePad(false)
        .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED).build()

    companion object { const val GLYPH = 512 }
}
