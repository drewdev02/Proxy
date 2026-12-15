package org.uci.proxy

import androidx.compose.ui.input.key.Key
import org.uci.proxy.navigation.AppCommand

/*
 * Los atajos de teclado en Windows. En macOS están en la barra de menús (MacMenu.kt), que muestra cada uno junto a su
 * opción; en Windows la app no tiene barra de menús, así que se atienden en la ventana. Llevan a las mismas órdenes que
 * el menú de macOS (AppCommand), con Ctrl en lugar de ⌘ y las teclas de Windows para volver.
 */

/** Lo que hace un atajo: una orden para la app o cerrar la ventana (a la bandeja). */
internal sealed interface ShortcutAction {
    data class Send(val command: AppCommand) : ShortcutAction

    data object CloseWindow : ShortcutAction
}

/** Las teclas modificadoras pulsadas junto a la tecla. */
internal data class Modifiers(val ctrl: Boolean = false, val alt: Boolean = false, val shift: Boolean = false, val meta: Boolean = false)

internal object DesktopShortcuts {
    /**
     * El atajo de [key] con [modifiers], o null si no es ninguno. Esc no está aquí: solo vuelve atrás si nada de la
     * pantalla lo usó antes (ver [escape]).
     */
    fun commandFor(key: Key, modifiers: Modifiers): ShortcutAction? {
        val ctrlOnly = modifiers == Modifiers(ctrl = true)
        val altOnly = modifiers == Modifiers(alt = true)
        return when {
            ctrlOnly && key == Key.One -> ShortcutAction.Send(AppCommand.ShowConnection)
            ctrlOnly && key == Key.Two -> ShortcutAction.Send(AppCommand.ShowLogs)
            ctrlOnly && key == Key.Three -> ShortcutAction.Send(AppCommand.ShowProfiles)
            ctrlOnly && key == Key.Four -> ShortcutAction.Send(AppCommand.ShowSettings)
            ctrlOnly && key == Key.Comma -> ShortcutAction.Send(AppCommand.ShowSettings)
            ctrlOnly && key == Key.N -> ShortcutAction.Send(AppCommand.NewProfile)
            ctrlOnly && key == Key.W -> ShortcutAction.CloseWindow
            altOnly && key == Key.DirectionLeft -> ShortcutAction.Send(AppCommand.Back)
            modifiers == Modifiers(ctrl = true, alt = true) && key == Key.S -> ShortcutAction.Send(AppCommand.ToggleSidebar)
            else -> null
        }
    }

    /** Esc sin modificadores vuelve atrás, si llega hasta la ventana sin que lo use un campo, un menú o una alerta. */
    fun escape(key: Key, modifiers: Modifiers): ShortcutAction? =
        if (key == Key.Escape && modifiers == Modifiers()) ShortcutAction.Send(AppCommand.Back) else null
}
