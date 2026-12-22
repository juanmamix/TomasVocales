@file:OptIn(ExperimentalTextApi::class)

package com.juanmamix.tomasvocales.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.juanmamix.tomasvocales.R

/**
 * Sistema visual «Facistol»: el atril del libro de coro que se leía de lejos.
 * Color saturado = una voz. Rúbrica roja = grabar, borrar, error. Todo lo demás, petróleo y hueso.
 * Radio 0, sin sombras ni degradados: separan el tono y el espacio.
 */
object Ink {
    val fondo = Color(0xFF10242B)
    val hondo = Color(0xFF0A181D)
    val superficie = Color(0xFF1A343D)
    val alta = Color(0xFF284954)
    val linea = Color(0xFF64858E)
    val texto = Color(0xFFEDF3F2)
    val tenue = Color(0xFFA3B8BB)
    val rubrica = Color(0xFFFF4B3E)

    val voces = listOf(
        Color(0xFFFC918B), Color(0xFFF2ED2B), Color(0xFFA0FBD8), Color(0xFF8D76FA), Color(0xFFD694FD),
        Color(0xFFB37D8D), Color(0xFFCECAFD), Color(0xFF7EC3C0), Color(0xFFFAC787), Color(0xFF5197C6),
    )
    fun voz(i: Int) = voces[Math.floorMod(i, voces.size)]
}

private fun archivo(w: Int, width: Float = 100f) = Font(
    R.font.archivo, FontWeight(w),
    variationSettings = FontVariation.Settings(FontVariation.weight(w), FontVariation.width(width)),
)
private fun grenze(w: Int) = Font(R.font.grenze_gotisch, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

val Archivo = FontFamily(archivo(400), archivo(500), archivo(600), archivo(700))
/** Condensada: cifras grandes que se leen a un metro. */
val ArchivoAngosta = FontFamily(archivo(700, 75f), archivo(600, 75f))
val Grenze = FontFamily(grenze(600), grenze(700))

private const val TNUM = "tnum"

object Tipo {
    val titulo = TextStyle(fontFamily = Grenze, fontWeight = FontWeight(600), fontSize = 44.sp, lineHeight = 44.sp, color = Ink.texto)
    val titulo2 = titulo.copy(fontSize = 32.sp, lineHeight = 34.sp)
    val accion = TextStyle(fontFamily = Archivo, fontWeight = FontWeight(700), fontSize = 20.sp, lineHeight = 24.sp, color = Ink.texto)
    val fila = TextStyle(fontFamily = Archivo, fontWeight = FontWeight(600), fontSize = 17.sp, lineHeight = 22.sp, color = Ink.texto)
    val cuerpo = TextStyle(fontFamily = Archivo, fontWeight = FontWeight(400), fontSize = 15.sp, lineHeight = 21.sp, color = Ink.texto, fontFeatureSettings = TNUM)
    val dato = TextStyle(fontFamily = Archivo, fontWeight = FontWeight(500), fontSize = 13.sp, lineHeight = 17.sp, color = Ink.tenue, fontFeatureSettings = TNUM)
    val lejos = TextStyle(fontFamily = ArchivoAngosta, fontWeight = FontWeight(700), fontSize = 48.sp, lineHeight = 48.sp, color = Ink.texto, fontFeatureSettings = TNUM)
    val nota = lejos.copy(fontSize = 80.sp, lineHeight = 80.sp)
}

val Curva = CubicBezierEasing(.2f, 0f, 0f, 1f)
val Margen = 20.dp

@Composable
fun FacistolTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalIndication provides ripple(color = Ink.texto)) {
        val hojas = remember { mutableStateListOf<HojaAbierta>() }
        CompositionLocalProvider(LocalHojas provides hojas) {
            Box(Modifier.fillMaxSize().background(Ink.fondo)) {
                // Con una hoja abierta, lo de atrás no existe para el lector de pantalla.
                Box(Modifier.fillMaxSize().then(if (hojas.isNotEmpty()) Modifier.clearAndSetSemantics { } else Modifier)) { content() }
                for (h in hojas) key(h) { HojaVista(h) }
            }
        }
    }
}

/** Texto del sistema. */
@Composable
fun T(
    text: String,
    style: TextStyle = Tipo.cuerpo,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    align: TextAlign = TextAlign.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
) = BasicText(text, modifier, style.merge(TextStyle(color = color, textAlign = align)), overflow = TextOverflow.Ellipsis, maxLines = maxLines)

@Composable
fun T(text: AnnotatedString, style: TextStyle = Tipo.cuerpo, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Unspecified, maxLines: Int = Int.MAX_VALUE) =
    BasicText(text, modifier, style.merge(TextStyle(textAlign = align)), overflow = TextOverflow.Ellipsis, maxLines = maxLines)

fun reloj(ms: Long): String { val s = ms.coerceAtLeast(0) / 1000; return "%d:%02d".format(s / 60, s % 60) }
fun relojFino(ms: Long): String { val m = ms.coerceAtLeast(0); return "%d:%02d,%d".format(m / 60000, m / 1000 % 60, m / 100 % 10) }
fun peso(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9).replace('.', ',')
    bytes >= 1_000_000 -> "${bytes / 1_000_000} MB"
    else -> "${bytes / 1000} kB"
}
