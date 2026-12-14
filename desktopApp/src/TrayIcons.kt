package org.uci.proxy

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/*
 * Los dibujos del icono de la barra de menús: el túnel del logo (assets/icon/proxyuci.svg) reducido a dos arcos, en una
 * rejilla de 18 × 18. Cada estado se distingue por la forma y no por el color, porque en macOS el sistema pinta el icono
 * de negro o de blanco según el modo (una «imagen plantilla»). En Windows, que no tiene esa regla, va en color.
 */

private const val OUTER = "M2 16.5V8.5a7 7 0 0 1 14 0v8"
private const val INNER = "M5.5 16.5V10a3.5 3.5 0 0 1 7 0v6.5"
private const val INNER_FILLED = "M5.5 16.5V10a3.5 3.5 0 0 1 7 0v6.5z"
private const val SLASH = "M2.5 2.5l13 13"

/** Los fotogramas de «conectando»: se enciende primero el arco de dentro y luego el de fuera. */
internal const val CONNECTING_FRAMES = 2

/** Un trazo del icono: [alpha] baja para los arcos apagados. */
private data class Stroke(val path: String, val alpha: Float = 1f, val width: Float = 1.6f, val filled: Boolean = false)

private fun strokes(status: TrayStatus, frame: Int): List<Stroke> = when (status) {
    TrayStatus.DISCONNECTED -> listOf(Stroke(OUTER), Stroke(INNER))
    TrayStatus.CONNECTING ->
        if (frame % CONNECTING_FRAMES == 0) listOf(Stroke(OUTER, alpha = 0.3f), Stroke(INNER)) else listOf(Stroke(OUTER), Stroke(INNER, alpha = 0.3f))
    // Con algún problema el icono sigue siendo el de conectado: el aviso va en el texto del menú.
    TrayStatus.CONNECTED, TrayStatus.CONNECTED_WITH_PROBLEM -> listOf(Stroke(OUTER), Stroke(INNER_FILLED, filled = true))
    TrayStatus.FAILED -> listOf(Stroke(OUTER, alpha = 0.4f), Stroke(INNER, alpha = 0.4f), Stroke(SLASH, width = 1.8f))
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
