package com.juanmamix.tomasvocales.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.juanmamix.tomasvocales.R
import kotlin.math.abs
import kotlin.math.log10

fun formatMs(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000)
    return "%d:%02d".format(s / 60, s % 60)
}

/** Diálogo modal con texto y barra de progreso. */
class ProgressDialog(activity: Activity, title: String) {
    private val view = LayoutInflater.from(activity).inflate(R.layout.dialog_progress, null)
    private val label = view.findViewById<TextView>(R.id.label)
    private val bar = view.findViewById<LinearProgressIndicator>(R.id.bar)
    private val dialog: AlertDialog = MaterialAlertDialogBuilder(activity)
        .setTitle(title)
        .setView(view)
        .setCancelable(false)
        .show()

    fun update(fraction: Float, text: String) {
        label.text = text
        bar.setProgressCompat((fraction * 1000).toInt().coerceIn(0, 1000), true)
    }

    fun dismiss() = runCatching { dialog.dismiss() }
}

/** Vúmetro simple (nivel en dB, de -60 a 0). */
class LevelMeterView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val bg = Paint().apply { color = Color.argb(80, 128, 128, 128) }
    private val fg = Paint()
    private var level = 0f // 0..1

    /** [peak] de 0 a 1 (amplitud). */
    fun setPeak(peak: Float) {
        val db = if (peak <= 0.00001f) -60f else 20 * log10(peak)
        level = ((db + 60f) / 60f).coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, bg)
        fg.color = when {
            level > 0.95f -> Color.rgb(229, 57, 53)
            level > 0.8f -> Color.rgb(253, 216, 53)
            else -> Color.rgb(102, 187, 106)
        }
        canvas.drawRoundRect(0f, 0f, width * level, height.toFloat(), r, r, fg)
    }

    companion object {
        fun peakOf(samples: ShortArray, count: Int): Float {
            var m = 0
            for (i in 0 until count) { val a = abs(samples[i].toInt()); if (a > m) m = a }
            return m / 32768f
        }
    }
}
