package org.uci.proxy

import com.sun.jna.WString
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.Shell32
import com.sun.jna.platform.win32.WinError
import com.sun.jna.ptr.PointerByReference
import org.slf4j.LoggerFactory

/**
 * La identidad de ProxyUCI para Windows (AppUserModelID). Sin ella, el proceso de la app es `javaw.exe` y Windows le
 * atribuye las notificaciones y el botón de la barra de tareas a Java («OpenJDK Platform binary»). Con ella, y con el
 * acceso directo del menú Inicio que crea el arranque (tools/windows-exe/Launcher.cs) con esa misma identidad, salen como
 * «ProxyUCI» con su icono, y anclar la app a la barra de tareas ancla ProxyUCI.exe y no Java.
 *
 * Tiene que ponerse antes de crear ninguna ventana ni el icono de la bandeja.
 */
internal object WindowsAppIdentity {
    /** La misma que el identificador del paquete de macOS. Tiene que coincidir con la de Launcher.cs. */
    const val ID = "org.uci.proxy.desktop"

    /** Declara la identidad y devuelve la que Windows tiene ahora para el proceso, o null fuera de Windows o si falló. */
    fun apply(): String? {
        if (!isWindows) return null
        return try {
            Shell32.INSTANCE.SetCurrentProcessExplicitAppUserModelID(WString(ID))
            current()
        } catch (e: Throwable) {
            LoggerFactory.getLogger("ProxyUCI").warn("No se pudo declarar la identidad de Windows: {}", e.message)
            null
        }
    }

    private fun current(): String? {
        val result = PointerByReference()
        val status = Shell32.INSTANCE.GetCurrentProcessExplicitAppUserModelID(result)
        if (status.toInt() != WinError.S_OK.toInt()) return null
        val text = result.value ?: return null
        return try {
            text.getWideString(0)
        } finally {
            Ole32.INSTANCE.CoTaskMemFree(text)
        }
    }
}
