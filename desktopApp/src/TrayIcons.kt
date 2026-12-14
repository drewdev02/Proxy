package org.uci.proxy

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/*
 * Los dibujos del icono de la barra de menús: los tres arcos del túnel del logo (assets/icon/proxyuci.svg), en una
 * rejilla de 18 × 18. Cada estado se distingue por la forma y no por el color, porque en macOS el sistema pinta el icono
 * de negro o de blanco según el modo (una «imagen plantilla»). En Windows, que no tiene esa regla, va en color.
 */

private const val OUTER = "M1.5 16.5V8a7.5 7.5 0 0 1 15 0v8.5"
private const val MIDDLE = "M4.5 16.5V9.5a4.5 4.5 0 0 1 9 0v7"
private const val INNER = "M7.25 16.5v-5a1.75 1.75 0 0 1 3.5 0v5"
private const val INNER_FILLED = "M7.25 16.5v-5a1.75 1.75 0 0 1 3.5 0v5z"
private const val SLASH = "M2.5 2.5l13 13"

/** Los arcos de dentro afuera: «conectando» los enciende uno tras otro, como el tráfico entrando en el túnel. */
private val ARCS = listOf(INNER, MIDDLE, OUTER)

/** Los fotogramas de «conectando»: uno por arco. */
internal const val CONNECTING_FRAMES = 3

/** Un trazo del icono: [alpha] baja para los arcos apagados. */
private data class Stroke(val path: String, val alpha: Float = 1f, val width: Float = 1.3f, val filled: Boolean = false)

private fun strokes(status: TrayStatus, frame: Int): List<Stroke> = when (status) {
    TrayStatus.DISCONNECTED -> ARCS.map { Stroke(it) }
    TrayStatus.CONNECTING -> ARCS.mapIndexed { index, arc -> Stroke(arc, alpha = if (index == frame % CONNECTING_FRAMES) 1f else 0.3f) }
    // Con algún problema el icono sigue siendo el de conectado: el aviso va en el texto del menú.
    TrayStatus.CONNECTED, TrayStatus.CONNECTED_WITH_PROBLEM ->
        listOf(Stroke(OUTER), Stroke(MIDDLE), Stroke(INNER_FILLED, filled = true))
    TrayStatus.FAILED -> ARCS.map { Stroke(it, alpha = 0.4f) } + Stroke(SLASH, width = 1.8f)
}

/**
 * El icono para [status] (y el fotograma [frame] si está conectando), pintado de [color]. En macOS va en negro: el
 * sistema lo trata como plantilla y lo adapta a la barra (ver `apple.awt.enableTemplateImages` en TitleBar.kt).
 */
internal fun trayIcon(status: TrayStatus, frame: Int, color: Color): ImageVector =
    ImageVector.Builder(
        name = "tray-${status.name}-$frame",
        defaultWidth = 18.dp,
        defaultHeight = 18.dp,
        viewportWidth = 18f,
        viewportHeight = 18f,
    ).apply {
        for (stroke in strokes(status, frame)) {
            addPath(
                pathData = addPathNodes(stroke.path),
                fill = if (stroke.filled) SolidColor(color) else null,
                fillAlpha = stroke.alpha,
                stroke = SolidColor(color),
                strokeAlpha = stroke.alpha,
                strokeLineWidth = stroke.width,
                strokeLineCap = StrokeCap.Round,
            )
        }
    }.build()

/** El color en Windows: el del estado, con los tonos de la app. En macOS el color lo pone el sistema. */
internal fun trayColor(status: TrayStatus): Color = when (status) {
    TrayStatus.DISCONNECTED -> Color(0xFF94A3B8)
    TrayStatus.CONNECTING -> Color(0xFF38BDF8)
    TrayStatus.CONNECTED -> Color(0xFF10B981)
    TrayStatus.CONNECTED_WITH_PROBLEM -> Color(0xFFFBBF24)
    TrayStatus.FAILED -> Color(0xFFF43F5E)
}
