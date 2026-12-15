package org.uci.proxy

import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlin.io.path.Path

/**
 * Solo para pruebas: con `--test-state <archivo>` (o la variable de entorno `PROXYUCI_TEST_STATE`), la app anota en él lo
 * que hace, una línea `clave=valor` por hecho (la pantalla que muestra, que otra instancia le pidió mostrarse...). Lo leen
 * los guiones de prueba del CI (tools/windows-exe/ui-test.ps1), que no pueden mirar la ventana. Sin ellos no hace nada.
 *
 * Se aceptan como argumentos porque un proceso lanzado con `runas` (sin privilegios, como en el CI) no hereda las
 * variables de entorno de quien lo lanza.
 */
internal object TestState {
    const val ARGUMENT = "--test-state"

    /** Enviar una notificación de prueba al arrancar (ver main.kt). */
    const val NOTIFY_ARGUMENT = "--test-notify"

    /** Dibujar sin tarjeta gráfica, como hace falta en los ejecutores de CI. */
    const val SOFTWARE_RENDER_ARGUMENT = "--software-render"

    /** Mostrar en la barra de tareas el punto de un estado (CONNECTED, FAILED…) aunque no haya túnel, para verlo. */
    const val BADGE_ARGUMENT = "--test-badge"

    private var file = System.getenv("PROXYUCI_TEST_STATE")?.takeIf { it.isNotBlank() }?.let(::Path)
    var notify = System.getenv("PROXYUCI_TEST_NOTIFY") == "1"
        private set
    var badge: TrayStatus? = null
        private set

    /** Lee los argumentos de prueba de [args]; se llama al empezar `main`. */
    fun configure(args: List<String>) {
        args.indexOf(ARGUMENT).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }?.let { file = Path(it) }
        if (NOTIFY_ARGUMENT in args) notify = true
        if (SOFTWARE_RENDER_ARGUMENT in args) System.setProperty("skiko.renderApi", "SOFTWARE_COMPAT")
        args.indexOf(BADGE_ARGUMENT).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
            ?.let { name -> TrayStatus.entries.firstOrNull { it.name == name } }?.let { badge = it }
    }

    val enabled: Boolean get() = file != null

    @Synchronized
    fun record(key: String, value: String) {
        val target = file ?: return
        Files.writeString(target, "$key=$value\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
    }
}
