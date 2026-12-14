package org.uci.proxy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Tray
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.connection.TunnelShortcuts
import org.uci.proxy.resources.Res
import org.uci.proxy.resources.*
import kotlin.time.Duration.Companion.milliseconds

/** Cada cuánto cambia de fotograma el icono mientras conecta. */
private val CONNECTING_FRAME = 600.milliseconds

/**
 * El icono de ProxyUCI en la barra de menús de macOS (o en la bandeja de Windows): muestra el estado del túnel y, en su
 * menú, conectar o desconectar, elegir perfil, abrir la ventana, Ajustes y salir. En Windows, el doble clic abre la
 * ventana ([onOpen]); en macOS cualquier clic abre el menú.
 */
@Composable
internal fun ApplicationScope.ProxyTray(
    tunnel: TunnelShortcuts,
    onOpen: () -> Unit,
    onSettings: () -> Unit,
    onQuit: () -> Unit,
) {
    val state by tunnel.state.collectAsState()
    val profiles by tunnel.profileList.collectAsState()
    val chosen by tunnel.chosenProfileId.collectAsState()
    val model = remember(state, profiles, chosen) { TrayMenuModel.of(state, profiles, chosen) }
    val scope = rememberCoroutineScope()

    var frame by remember { mutableIntStateOf(0) }
    LaunchedEffect(model.status) {
        frame = 0
        while (model.status == TrayStatus.CONNECTING) {
            delay(CONNECTING_FRAME)
            frame = (frame + 1) % CONNECTING_FRAMES
        }
    }
    // En macOS, negro: el sistema lo usa de plantilla y lo pinta del color de la barra.
    val color = if (isMac) Color.Black else trayColor(model.status)
    val icon = rememberVectorPainter(remember(model.status, frame, color) { trayIcon(model.status, frame, color) })

    val statusText = statusText(model.status)
    val title = model.profileName?.let { stringResource(Res.string.tray_status_with_profile, statusText, it) } ?: statusText

    Tray(icon = icon, tooltip = "ProxyUCI · $title", onAction = onOpen) {
        Item(title, enabled = false) {}
        if (tunnel.isAvailable) {
            if (model.offersConnect) {
                Item(stringResource(Res.string.menu_connect), enabled = model.canConnect) { scope.launch { tunnel.connect() } }
            } else {
                Item(stringResource(Res.string.menu_disconnect)) { scope.launch { tunnel.disconnect() } }
            }
        }
        if (model.profiles.isNotEmpty()) {
            Menu(stringResource(Res.string.tray_profile), enabled = model.canChangeProfile) {
                // El menú del icono es de AWT, que no tiene opciones de radio: el elegido lleva la marca, como en los menús
                // de macOS. Desmarcar el elegido no hace nada (siempre hay uno).
                for (profile in model.profiles) {
                    CheckboxItem(profile.name, checked = profile.selected) { tunnel.selectProfile(profile.id) }
                }
            }
        }
        Separator()
        Item(stringResource(Res.string.tray_open), onClick = onOpen)
        Item(stringResource(Res.string.tray_settings), onClick = onSettings)
        Separator()
        Item(stringResource(Res.string.tray_quit), onClick = onQuit)
    }
}

@Composable
private fun statusText(status: TrayStatus): String = stringResource(
    when (status) {
        TrayStatus.DISCONNECTED -> Res.string.tray_status_disconnected
        TrayStatus.CONNECTING -> Res.string.tray_status_connecting
        TrayStatus.CONNECTED -> Res.string.tray_status_connected
        TrayStatus.CONNECTED_WITH_PROBLEM -> Res.string.tray_status_connected_problem
        TrayStatus.FAILED -> Res.string.tray_status_failed
    },
)
