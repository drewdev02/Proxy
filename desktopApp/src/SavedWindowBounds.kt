package org.uci.proxy

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import org.uci.proxy.core.port.KeyValueStore
import java.awt.GraphicsEnvironment
import java.awt.Rectangle

/**
 * Dónde estaba la ventana y qué tamaño tenía al cerrar la app, para abrirla igual la vez siguiente, como hacen las apps
 * del sistema. Se guarda en los ajustes de la app, en unidades de pantalla (las de Compose y AWT, sin escalar).
 *
 * @param onScreen si un rectángulo se ve en alguna pantalla. Sirve para no abrir la ventana fuera de la vista cuando se
 *   desconectó el monitor en el que estaba.
 */
internal class SavedWindowBounds(
    private val store: KeyValueStore,
    private val onScreen: (Rectangle) -> Boolean = ::isOnSomeScreen,
) {
    /** La posición guardada, o la que elija el sistema si no hay o ya no cae en ninguna pantalla. */
    val position: WindowPosition
    val size: DpSize

    init {
        val saved = KEYS.map { store.getString(it)?.toIntOrNull() }
        val (x, y, width, height) = saved
        val sizeOk = width != null && height != null && width >= MIN_WIDTH && height >= MIN_HEIGHT
        size = if (sizeOk) DpSize(width!!.dp, height!!.dp) else DEFAULT_SIZE
        position = if (sizeOk && x != null && y != null && onScreen(Rectangle(x, y, width!!, height!!))) {
            WindowPosition(x.dp, y.dp)
        } else {
            WindowPosition.PlatformDefault
        }
    }

    /** Guarda la posición y el tamaño de ahora. Una posición que no es absoluta (la del sistema) no se guarda. */
    fun save(position: WindowPosition, size: DpSize) {
        if (position !is WindowPosition.Absolute) return
        val values = listOf(position.x.value, position.y.value, size.width.value, size.height.value).map { it.toInt() }
        KEYS.zip(values).forEach { (key, value) -> store.putString(key, value.toString()) }
    }

    companion object {
        /** El tamaño mínimo de la ventana: por debajo la interfaz ya no cabe. */
        const val MIN_WIDTH = 420
        const val MIN_HEIGHT = 560

        /** El de la primera vez: con la barra lateral, el contenido aún cabe en dos columnas. */
        val DEFAULT_SIZE = DpSize(960.dp, 680.dp)

        private val KEYS = listOf("window.x", "window.y", "window.width", "window.height")
    }
}

/** Si al menos una parte de [bounds] se ve en alguna de las pantallas conectadas. */
private fun isOnSomeScreen(bounds: Rectangle): Boolean = try {
    GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any {
        it.defaultConfiguration.bounds.intersects(bounds)
    }
} catch (_: Exception) {
    // Sin entorno gráfico no hay forma de saberlo: que decida el sistema.
    false
}
