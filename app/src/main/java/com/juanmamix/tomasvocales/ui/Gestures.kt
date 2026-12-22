package com.juanmamix.tomasvocales.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange

/**
 * Gestos de fader: hay que arrastrar en horizontal (rozarlo no cambia nada, y dentro de una lista el
 * desplazamiento vertical sigue funcionando). Doble toque vuelve al valor de fábrica.
 */
fun Modifier.faderGestures(enabled: Boolean, reset: Float, onChange: (Float) -> Unit): Modifier = composed {
    val change by rememberUpdatedState(onChange)
    val start = androidx.compose.runtime.remember { floatArrayOf(0f) }
    this.then(Modifier.pointerInput(enabled) {
        if (!enabled) return@pointerInput
        var lastTap = 0L
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val slop = awaitHorizontalTouchSlopOrCancellation(down.id) { c, _ -> c.consume() }
            if (slop != null) {
                // Valor absoluto bajo el dedo: el riel mide lo que se ve.
                start[0] = slop.position.x / size.width
                change(start[0].coerceIn(0f, 1f))
                horizontalDrag(slop.id) { c ->
                    start[0] += c.positionChange().x / size.width
                    change(start[0].coerceIn(0f, 1f)); c.consume()
                }
            } else {
                if (down.uptimeMillis - lastTap < 350) change(reset)
                lastTap = down.uptimeMillis
            }
        }
    })
}
