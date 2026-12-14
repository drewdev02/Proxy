package org.uci.proxy

import org.slf4j.LoggerFactory
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.Taskbar
import java.awt.Window
import java.awt.image.BufferedImage

/*
 * El estado del túnel sobre el botón de ProxyUCI en la barra de tareas de Windows: un punto de color, como el de Teams o
 * Discord. Java lo pone con Taskbar.setWindowIconBadge, que en Windows es la «superposición» del botón. En macOS no se
 * usa: el estado ya está en el icono de la barra de menús.
 */

/** El color del punto para [status], o null si no lleva (sin túnel). Los mismos tonos que el icono de la bandeja. */
internal fun badgeColor(status: TrayStatus): Color? = when (status) {
    TrayStatus.DISCONNECTED -> null
    TrayStatus.CONNECTING -> Color(0x38, 0xBD, 0xF8)
    TrayStatus.CONNECTED -> Color(0x10, 0xB9, 0x81)
    TrayStatus.CONNECTED_WITH_PROBLEM -> Color(0xFB, 0xBF, 0x24)
    TrayStatus.FAILED -> Color(0xF4, 0x3F, 0x5E)
}

internal object TaskbarBadge {
    private val log = LoggerFactory.getLogger("ProxyUCI")

    /** Si el sistema deja poner el punto en el botón de una ventana (Windows 7 o posterior). */
    val supported: Boolean by lazy {
        try {
            Taskbar.isTaskbarSupported() && Taskbar.getTaskbar().isSupported(Taskbar.Feature.ICON_BADGE_IMAGE_WINDOW)
        } catch (_: Throwable) {
            false
        }
    }

    /** Pone (o quita, sin color) el punto del botón de [window] para [status]. */
    fun show(window: Window, status: TrayStatus) {
        if (!supported) return
        try {
            Taskbar.getTaskbar().setWindowIconBadge(window, badgeColor(status)?.let(::dot))
        } catch (e: Exception) {
            log.debug("No se pudo poner el estado en la barra de tareas: {}", e.message)
        }
    }

    /** Un punto de 16 px con un borde oscuro, para que se vea sobre el icono claro u oscuro de la app. */
    private fun dot(color: Color): BufferedImage = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB).apply {
        createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            this.color = color
            fillOval(1, 1, SIZE - 2, SIZE - 2)
            this.color = Color(0x0B, 0x0F, 0x17)
            stroke = BasicStroke(1.5f)
            drawOval(1, 1, SIZE - 3, SIZE - 3)
            dispose()
        }
    }

    private const val SIZE = 16
}
