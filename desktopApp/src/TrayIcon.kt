package org.uci.proxy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.rememberTrayState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.common.reasonForNotification
import org.uci.proxy.connection.TunnelShortcuts
import org.uci.proxy.core.model.TunnelState
import org.uci.proxy.core.port.PlatformKind
import org.uci.proxy.resources.*
import org.uci.proxy.resources.Res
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
    platform: PlatformKind,
    tunnel: TunnelShortcuts,
    notices: DesktopNotices,
    macNotifications: MacNotifications?,
    developerMode: Boolean,
    onOpen: () -> Unit,
    onSettings: () -> Unit,
    onQuit: () -> Unit,
) {
    val state by tunnel.state.collectAsState()
    val trayState = rememberTrayState()
    TunnelNotifications(state, notices)
    LaunchedEffect(notices) {
        notices.notices.collect { notice ->
            // En macOS, las de UNUserNotificationCenter (MacNotifications.kt); las de Java no llegan a mostrarse.
            if (macNotifications?.available == true) {
                macNotifications.show(notice.title, notice.message)
            } else {
                trayState.sendNotification(Notification(notice.title, notice.message, if (notice.warning) Notification.Type.Warning else Notification.Type.Info))
            }
        }
    }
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
    val color = if (platform == PlatformKind.MACOS) Color.Black else trayColor(model.status)
    val icon = rememberVectorPainter(remember(model.status, frame, color) { trayIcon(model.status, frame, color) })

    val statusText = statusText(model.status)
    val title = model.profileName?.let { stringResource(Res.string.tray_status_with_profile, statusText, it) } ?: statusText

    Tray(icon = icon, state = trayState, tooltip = "ProxyUCI · $title", onAction = onOpen) {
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
        if (developerMode) {
            // Solo en modo desarrollo: comprueba de punta a punta que el sistema muestra las notificaciones de la app.
            // Espera unos segundos: macOS no muestra el aviso si la app que lo envía está delante, y abrir este menú la trae.
            Item("Probar notificación en 5 s") {
                scope.launch {
                    delay(5_000)
                    notices.post(DesktopNotice("ProxyUCI", "Notificación de prueba del modo desarrollo."))
                }
            }
        }
        Separator()
        Item(stringResource(Res.string.tray_quit), onClick = onQuit)
    }
}

/**
 * Avisa de los cambios del túnel que importan aunque la ventana esté cerrada (ver [TunnelNotice]). Los textos se leen
 * aquí, en la composición, porque los de los fallos solo existen como texto de la interfaz.
 */
@Composable
private fun TunnelNotifications(state: TunnelState, notices: DesktopNotices) {
    var previous by remember { mutableStateOf(state) }
    val failure = (state as? TunnelState.Failed)?.failure?.reasonForNotification()
    val connectFailed = stringResource(Res.string.notice_connect_failed_title)
    val connectionLost = stringResource(Res.string.notice_connection_lost_title)
    val countryDownTitle = stringResource(Res.string.connection_vpn_down_title)
    val countryDown = stringResource(Res.string.connection_vpn_down_message)
    val countryBlocked = stringResource(Res.string.connection_vpn_down_blocked_message)
    val countryBackTitle = stringResource(Res.string.notice_country_back_title)
    val countryBack = stringResource(Res.string.notice_country_back_text)
    LaunchedEffect(state) {
        val notice = when (TunnelNotice.between(previous, state)) {
            TunnelNotice.CONNECT_FAILED -> DesktopNotice(connectFailed, failure.orEmpty(), warning = true)
            TunnelNotice.CONNECTION_LOST -> DesktopNotice(connectionLost, failure.orEmpty(), warning = true)
            TunnelNotice.COUNTRY_DOWN ->
                DesktopNotice(countryDownTitle, if ((state as? TunnelState.Connected)?.vpnBlocked == true) countryBlocked else countryDown, warning = true)
            TunnelNotice.COUNTRY_BACK -> DesktopNotice(countryBackTitle, countryBack)
            null -> null
        }
        previous = state
        notice?.let(notices::post)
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
