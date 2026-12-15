package org.uci.proxy

import org.slf4j.LoggerFactory
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.Taskbar
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import javax.swing.Timer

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

    @Volatile
    private var current = TrayStatus.DISCONNECTED

    /**
     * Pone (o quita, sin color) el punto del botón de [window] para [status], y lo recuerda para volver a ponerlo cada vez
     * que la ventana se muestre (ver [attach]). Devuelve si se pudo poner ya.
     */
    fun show(window: Window, status: TrayStatus): Boolean {
        current = status
        return apply(window)
    }

    /**
     * Vuelve a poner el punto cada vez que [window] se muestra o se restaura. Windows ignora el punto de un botón que
     * todavía no existe, y lo crea de nuevo cada vez que la ventana se oculta y se vuelve a mostrar: Java no avisa, así
     * que hay que repetirlo. Se repite dos veces, porque el botón aparece un poco después que la ventana. [report] recibe
     * cada intento. Devuelve con qué quitar los avisos.
     */
    fun attach(window: Window, report: (TrayStatus, Boolean) -> Unit): () -> Unit {
        val reapply = {
            for (delayMs in REAPPLY_DELAYS_MS) {
                Timer(delayMs) { report(current, apply(window)) }.apply { isRepeats = false }.start()
            }
        }
        val windowListener = object : WindowAdapter() {
            override fun windowOpened(e: WindowEvent) = reapply()
            override fun windowDeiconified(e: WindowEvent) = reapply()
        }
        val componentListener = object : ComponentAdapter() {
            override fun componentShown(e: ComponentEvent) = reapply()
        }
        window.addWindowListener(windowListener)
        window.addComponentListener(componentListener)
        if (window.isShowing) reapply()
        return {
            window.removeWindowListener(windowListener)
            window.removeComponentListener(componentListener)
        }
    }

    private fun apply(window: Window): Boolean {
        if (!supported || !window.isShowing) return false
        return try {
            Taskbar.getTaskbar().setWindowIconBadge(window, badgeColor(current)?.let(::dot))
            true
        } catch (e: Exception) {
            log.debug("No se pudo poner el estado en la barra de tareas: {}", e.message)
            false
        }
    }

    private val REAPPLY_DELAYS_MS = listOf(300, 1500)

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
