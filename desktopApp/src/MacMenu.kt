package org.uci.proxy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.slf4j.LoggerFactory
import org.uci.proxy.connection.TunnelShortcuts
import org.uci.proxy.core.port.TunnelState
import org.uci.proxy.navigation.AppCommand
import org.uci.proxy.navigation.SidebarMode
import org.uci.proxy.navigation.SidebarState
import org.uci.proxy.resources.Res
import org.uci.proxy.resources.*
import java.awt.Desktop
import java.awt.desktop.AppReopenedListener
import java.net.URI

/*
 * La barra de menús de macOS. El primer menú (ProxyUCI: Acerca de, Ajustes…, Ocultar, Salir) lo pone el sistema:
 * «Acerca de» muestra el panel estándar con el icono, la versión y el copyright del Info.plist, y «Ajustes…» (⌘,) lo
 * atiende [installMacAppHandlers]. Los demás menús y sus atajos son los de aquí.
 */

private const val PROJECT_PAGE = "https://github.com/drewdev02/Proxy"

/** Los menús de la app, con los atajos que espera quien usa un Mac (⌘1…⌘4, ⌘N, ⌘[, ⌃⌘S, ⌘W, ⌘M). */
@Composable
internal fun FrameWindowScope.MacMenuBar(
    send: (AppCommand) -> Unit,
    tunnel: TunnelShortcuts,
    sidebar: SidebarState,
    onCloseWindow: () -> Unit,
    onMinimize: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val state by tunnel.state.collectAsState()
    MenuBar {
        Menu(stringResource(Res.string.menu_file)) {
            Item(stringResource(Res.string.menu_new_profile), shortcut = command(Key.N)) { send(AppCommand.NewProfile) }
            Separator()
            Item(stringResource(Res.string.menu_close_window), shortcut = command(Key.W), onClick = onCloseWindow)
        }
        if (tunnel.isAvailable) {
            Menu(stringResource(Res.string.menu_connection)) {
                if (state is TunnelState.Disconnected || state is TunnelState.Failed) {
                    Item(stringResource(Res.string.menu_connect), enabled = tunnel.canConnect) {
                        scope.launch { tunnel.connect() }
                    }
                } else {
                    Item(stringResource(Res.string.menu_disconnect)) { scope.launch { tunnel.disconnect() } }
                }
            }
        }
        Menu(stringResource(Res.string.menu_view)) {
            Item(stringResource(Res.string.nav_connection), shortcut = command(Key.One)) { send(AppCommand.ShowConnection) }
            Item(stringResource(Res.string.nav_logs), shortcut = command(Key.Two)) { send(AppCommand.ShowLogs) }
            Item(stringResource(Res.string.nav_profiles), shortcut = command(Key.Three)) { send(AppCommand.ShowProfiles) }
            Item(stringResource(Res.string.nav_settings), shortcut = command(Key.Four)) { send(AppCommand.ShowSettings) }
            Separator()
            Item(stringResource(Res.string.menu_back), shortcut = command(Key.LeftBracket)) { send(AppCommand.Back) }
            Separator()
            // ⌃⌘S es el atajo de macOS para la barra lateral (Finder, Mail, Notas).
            Item(
                stringResource(if (sidebar.mode == SidebarMode.HIDDEN) Res.string.ui_sidebar_show else Res.string.ui_sidebar_hide),
                shortcut = KeyShortcut(Key.S, ctrl = true, meta = true),
            ) { send(AppCommand.ToggleSidebar) }
            CheckboxItem(stringResource(Res.string.ui_sidebar_icons_only), checked = sidebar.iconsOnly) { send(AppCommand.ToggleSidebarIconsOnly) }
        }
        Menu(stringResource(Res.string.menu_window)) {
            Item(stringResource(Res.string.menu_minimize), shortcut = command(Key.M), onClick = onMinimize)
        }
        Menu(stringResource(Res.string.menu_help)) {
            Item(stringResource(Res.string.menu_project_page)) { openProjectPage() }
        }
    }
}

/** Un atajo con ⌘. */
private fun command(key: Key) = KeyShortcut(key, meta = true)

private fun openProjectPage() {
    try {
        Desktop.getDesktop().browse(URI(PROJECT_PAGE))
    } catch (e: Exception) {
        LoggerFactory.getLogger("ProxyUCI").warn("No se pudo abrir {}: {}", PROJECT_PAGE, e.message)
    }
}

/**
 * En macOS, abrir la ventana desde el icono de la barra de menús no activa la app por sí solo: la ventana quedaría
 * detrás de la app que tenga el foco. En Windows basta con traer la ventana delante. Solo en macOS.
 */
internal fun bringAppToFront() {
    if (!Desktop.isDesktopSupported()) return
    val desktop = Desktop.getDesktop()
    if (desktop.isSupported(Desktop.Action.APP_REQUEST_FOREGROUND)) desktop.requestForeground(true)
}

/**
 * Lo que macOS pide a la app sin pasar por sus menús: «Ajustes…» (⌘,) del primer menú, y el clic en el icono del Dock
 * cuando la ventana está cerrada, que la vuelve a abrir. Se llama una vez, antes de abrir la ventana.
 */
internal fun installMacAppHandlers(onPreferences: () -> Unit, onReopen: () -> Unit) {
    if (!Desktop.isDesktopSupported()) return
    val desktop = Desktop.getDesktop()
    if (desktop.isSupported(Desktop.Action.APP_PREFERENCES)) desktop.setPreferencesHandler { onPreferences() }
    if (desktop.isSupported(Desktop.Action.APP_EVENT_REOPENED)) desktop.addAppEventListener(AppReopenedListener { onReopen() })
}
