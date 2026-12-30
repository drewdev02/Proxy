package org.uci.proxy

/*
 * Los tonos que el escritorio pinta fuera de Compose (la bandeja, el punto de la barra de tareas, la barra de título), en
 * RGB sin alfa: unos los usan como colores de Compose y otros de AWT.
 */

/** Fondo de la app: el color `Canvas` del tema. */
internal const val APP_BACKGROUND_RGB = 0x0B0F17

/** El tono de cada estado del túnel, el mismo en el icono de la bandeja y en el punto de la barra de tareas. */
internal fun statusRgb(status: TrayStatus): Int = when (status) {
    TrayStatus.DISCONNECTED -> 0x94A3B8
    TrayStatus.CONNECTING -> 0x38BDF8
    TrayStatus.CONNECTED -> 0x10B981
    TrayStatus.CONNECTED_WITH_PROBLEM -> 0xFBBF24
    TrayStatus.FAILED -> 0xF43F5E
}
