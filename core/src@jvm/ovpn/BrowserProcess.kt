package org.uci.proxy.core.ovpn

import kotlinx.coroutines.future.await
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Un navegador lanzado por la app. */
internal interface BrowserProcess {
    val id: ProcessId
    val isAlive: Boolean

    suspend fun awaitExit()

    /** Espera [graceMs] a que termine solo y mata lo que quede de él y de sus hijos. Bloquea. */
    fun stop(graceMs: Long)
}

internal class JvmBrowserProcess private constructor(private val process: Process) : BrowserProcess {
    override val id = ProcessId.of(process.toHandle())
    override val isAlive: Boolean get() = process.isAlive

    override suspend fun awaitExit() {
        process.onExit().await()
    }

    override fun stop(graceMs: Long) {
        // Antes de que termine: después sus hijos ya no serían suyos y no se sabría cuáles eran.
        val tree = listOf(process.toHandle()) + process.descendants().toList()
        process.waitFor(graceMs, TimeUnit.MILLISECONDS)
        val left = tree.filter { it.isAlive }
        left.forEach { it.destroy() }
        if (!awaitEnd(left, KILL_WAIT_MS)) left.forEach { it.destroyForcibly() }
        awaitEnd(left, KILL_WAIT_MS)
        // En Windows, `ProcessHandle` da por muerto al que aún está terminando; `Process` espera a que acabe del todo.
        process.waitFor(KILL_WAIT_MS, TimeUnit.MILLISECONDS)
    }

    private fun awaitEnd(handles: List<ProcessHandle>, limitMs: Long): Boolean {
        val deadline = System.nanoTime() + limitMs * 1_000_000
        while (handles.any { it.isAlive }) {
            if (System.nanoTime() > deadline) return false
            Thread.sleep(50)
        }
        return true
    }

    companion object {
        private const val KILL_WAIT_MS = 2_000L

        /** [command] es la lista de argumentos tal cual: no pasa por ninguna shell. */
        fun start(command: List<String>): BrowserProcess {
            val process = ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
            process.outputStream.close()
            return JvmBrowserProcess(process)
        }
    }
}

/**
 * La orden que abre [executable] vacío, con el perfil [profile]. Con [proxyPort], todo sale por ese puerto de 127.0.0.1 o no
 * sale; su token no va aquí, porque cualquiera del equipo puede leer los argumentos de un proceso.
 */
internal fun loginBrowserCommand(executable: String, profile: Path, proxyPort: Int?): List<String> = buildList {
    add(executable)
    add("--user-data-dir=$profile")
    // El navegador elige un puerto libre de 127.0.0.1 y lo escribe en su perfil.
    add("--remote-debugging-port=0")
    add("--no-first-run")
    add("--no-default-browser-check")
    add("--disable-sync")
    add("--disable-extensions")
    // Lo que el navegador pide por su cuenta: actualizaciones, sugerencias, informes de fallos.
    add("--disable-background-networking")
    add("--disable-component-update")
    add("--disable-breakpad")
    // Ni usa ni pide abrir el llavero del sistema, donde están las claves del navegador de la persona.
    add("--password-store=basic")
    add("--use-mock-keychain")
    if (proxyPort == null) {
        add("--no-proxy-server")
    } else {
        add("--proxy-server=http://127.0.0.1:$proxyPort")
        // Quita la excepción que el navegador hace por defecto con las direcciones locales.
        add("--proxy-bypass-list=<-loopback>")
        add("--disable-quic")
    }
    add("--new-window")
    add("about:blank")
}

/** Los ajustes que no tienen argumento, para el archivo `Default/Preferences` de un perfil nuevo. */
internal fun loginBrowserPreferences(throughProxy: Boolean): String {
    // WebRTC es lo único que saldría por UDP sin pasar por el proxy.
    val webRtc = if (throughProxy) ""","webrtc":{"ip_handling_policy":"disable_non_proxied_udp"}""" else ""
    return """{"credentials_enable_service":false,"profile":{"password_manager_enabled":false},"signin":{"allowed":false}$webRtc}"""
}
