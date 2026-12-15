package org.uci.proxy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.connection.TunnelShortcuts
import org.uci.proxy.navigation.AppCommand
import org.uci.proxy.navigation.SidebarMode
import org.uci.proxy.navigation.SidebarSettings
import org.uci.proxy.resources.Res
import org.uci.proxy.resources.ui_sidebar_hide
import org.uci.proxy.resources.ui_sidebar_show
import java.awt.EventQueue

/**
 * Lo propio de la ventana en macOS: el botón nativo de la barra lateral en la barra de título (ver MacToolbar.kt) y el
 * menú de la app. [onNativeToggle] llega con el alto de la barra cuando el botón ya está puesto; hasta entonces, y si no se
 * pudo poner, la app dibuja el suyo dentro de la barra lateral.
 */
@Composable
internal fun FrameWindowScope.MacWindowChrome(
    sidebarSettings: SidebarSettings,
    tunnel: TunnelShortcuts,
    send: (AppCommand) -> Unit,
    onCloseWindow: () -> Unit,
    onMinimize: () -> Unit,
    onNativeToggle: (titleBarInset: Dp) -> Unit,
) {
    val sidebar by sidebarSettings.sidebar.collectAsState()
    val toggleLabel = stringResource(
        if (sidebar.mode == SidebarMode.HIDDEN) Res.string.ui_sidebar_show else Res.string.ui_sidebar_hide,
    )
    val toolbar = remember { MacSidebarToolbar(onToggle = { send(AppCommand.ToggleSidebar) }) }
    LaunchedEffect(Unit) {
        toolbar.install(window.title, toggleLabel) { height ->
            // Llega desde el hilo de AppKit: el estado de Compose se cambia en el de la interfaz.
            EventQueue.invokeLater { onNativeToggle(height.toFloat().dp) }
        }
    }
    LaunchedEffect(toggleLabel) { toolbar.update(toggleLabel) }
    MacMenuBar(send = send, tunnel = tunnel, sidebar = sidebar, onCloseWindow = onCloseWindow, onMinimize = onMinimize)
}

/** Lo propio de la ventana en Windows: el estado del túnel como un punto sobre el botón de la barra de tareas. */
@Composable
internal fun FrameWindowScope.WindowsWindowChrome(tunnel: TunnelShortcuts) {
    val tunnelState by tunnel.state.collectAsState()
    val reportBadge = { status: TrayStatus, applied: Boolean ->
        TestState.record(
            "insignia",
            when {
                !TaskbarBadge.supported -> "no admitida"
                applied -> status.name
                else -> "${status.name} (sin botón todavía)"
            },
        )
    }
    DisposableEffect(window) {
        val detach = TaskbarBadge.attach(window, reportBadge)
        onDispose { detach() }
    }
    LaunchedEffect(tunnelState) {
        val status = TestState.badge ?: TrayStatus.of(tunnelState)
        reportBadge(status, TaskbarBadge.show(window, status))
    }
}
