package org.uci.proxy

import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlin.io.path.Path

/**
 * Solo para pruebas: con la variable de entorno `PROXYUCI_TEST_STATE=<archivo>`, la app anota en él lo que hace, una línea
 * `clave=valor` por hecho (la pantalla que muestra, que otra instancia le pidió mostrarse...). Lo leen los guiones de
 * prueba del CI (tools/windows-exe/ui-test.ps1), que no pueden mirar la ventana. Sin la variable no hace nada.
 */
internal object TestState {
    private val file = System.getenv("PROXYUCI_TEST_STATE")?.takeIf { it.isNotBlank() }?.let(::Path)

    val enabled: Boolean get() = file != null

    @Synchronized
    fun record(key: String, value: String) {
        val target = file ?: return
        Files.writeString(target, "$key=$value\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
    }
}
