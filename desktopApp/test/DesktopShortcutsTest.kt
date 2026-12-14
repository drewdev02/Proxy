package org.uci.proxy

import androidx.compose.ui.input.key.Key
import org.uci.proxy.navigation.AppCommand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopShortcutsTest {
    private val ctrl = Modifiers(ctrl = true)

    private fun send(command: AppCommand) = ShortcutAction.Send(command)

    @Test
    fun `ctrl and a number go to each tab`() {
        assertEquals(send(AppCommand.ShowConnection), DesktopShortcuts.commandFor(Key.One, ctrl))
        assertEquals(send(AppCommand.ShowLogs), DesktopShortcuts.commandFor(Key.Two, ctrl))
        assertEquals(send(AppCommand.ShowProfiles), DesktopShortcuts.commandFor(Key.Three, ctrl))
        assertEquals(send(AppCommand.ShowSettings), DesktopShortcuts.commandFor(Key.Four, ctrl))
    }

    @Test
    fun `the other shortcuts`() {
        assertEquals(send(AppCommand.ShowSettings), DesktopShortcuts.commandFor(Key.Comma, ctrl))
        assertEquals(send(AppCommand.NewProfile), DesktopShortcuts.commandFor(Key.N, ctrl))
        assertEquals(ShortcutAction.CloseWindow, DesktopShortcuts.commandFor(Key.W, ctrl))
        assertEquals(send(AppCommand.Back), DesktopShortcuts.commandFor(Key.DirectionLeft, Modifiers(alt = true)))
        assertEquals(send(AppCommand.ToggleSidebar), DesktopShortcuts.commandFor(Key.S, Modifiers(ctrl = true, alt = true)))
    }

    @Test
    fun `other modifiers or keys do nothing`() {
        // Ctrl+Mayús+N, Ctrl+Alt+1, la tecla sola o Ctrl+S (guardar en un campo de texto) no son atajos de la app.
        assertNull(DesktopShortcuts.commandFor(Key.N, Modifiers(ctrl = true, shift = true)))
        assertNull(DesktopShortcuts.commandFor(Key.One, Modifiers(ctrl = true, alt = true)))
        assertNull(DesktopShortcuts.commandFor(Key.One, Modifiers()))
        assertNull(DesktopShortcuts.commandFor(Key.S, ctrl))
        assertNull(DesktopShortcuts.commandFor(Key.DirectionLeft, ctrl), "Ctrl+← mueve por palabras en los campos")
    }

    @Test
    fun `escape alone goes back and with modifiers does nothing`() {
        assertEquals(send(AppCommand.Back), DesktopShortcuts.escape(Key.Escape, Modifiers()))
        assertNull(DesktopShortcuts.escape(Key.Escape, Modifiers(shift = true)))
        assertNull(DesktopShortcuts.escape(Key.A, Modifiers()))
    }
}
