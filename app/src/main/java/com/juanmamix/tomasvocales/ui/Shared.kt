@file:OptIn(ExperimentalSharedTransitionApi::class)

package com.juanmamix.tomasvocales.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

val LocalShared = compositionLocalOf<SharedTransitionScope?> { null }
val LocalVisibility = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** La capitular viaja de una pantalla a la otra. Sin contexto de navegación no hace nada. */
@Composable
fun Modifier.compartida(key: String): Modifier {
    val s = LocalShared.current ?: return this
    val v = LocalVisibility.current ?: return this
    return with(s) { this@compartida.sharedElement(rememberSharedContentState(key), v, boundsTransform = { _, _ -> tween(320, easing = Curva) }) }
}
