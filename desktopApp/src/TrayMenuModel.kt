package org.uci.proxy

import org.uci.proxy.connection.TunnelShortcuts
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.TunnelState

/** Lo que el icono de la barra de menús (o de la bandeja de Windows) dice del túnel. */
internal enum class TrayStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,

    /** Conectado, pero con algo que avisar: el proxy falla o la VPN de Otro País no está. */
    CONNECTED_WITH_PROBLEM,
    FAILED,
    ;

    companion object {
        /** Lo que dice el icono para el estado [state] del túnel (también la insignia de la barra de tareas). */
        fun of(state: TunnelState): TrayStatus = when (state) {
            TunnelState.Disconnected -> DISCONNECTED
            is TunnelState.Connecting -> CONNECTING
            is TunnelState.Connected -> if (state.proxyProblem != null || state.vpnDown) CONNECTED_WITH_PROBLEM else CONNECTED
            is TunnelState.Failed -> FAILED
        }
    }
}

internal data class TrayProfile(val id: String, val name: String, val selected: Boolean)

/**
 * El contenido del menú del icono, calculado del estado del túnel y de los perfiles. Va aparte de la parte gráfica
 * (TrayIcon.kt) para poder probarlo.
 *
 * @param profileName el perfil activo: el del túnel o, sin túnel, el que se usará al conectar.
 * @param canConnect si se ofrece «Conectar» (sin túnel y con algún perfil); si no, se ofrece «Desconectar».
 */
internal data class TrayMenuModel(
    val status: TrayStatus,
    val profileName: String?,
    val canConnect: Boolean,
    val profiles: List<TrayProfile>,
    val canChangeProfile: Boolean,
) {
    /** Sin túnel, o tras un fallo, la acción es conectar; si no, desconectar (también mientras conecta). */
    val offersConnect: Boolean get() = status == TrayStatus.DISCONNECTED || status == TrayStatus.FAILED

    companion object {
        fun of(state: TunnelState, profiles: List<ProxyProfile>, chosenProfileId: String?): TrayMenuModel {
            val activeId = TunnelShortcuts.activeProfileId(profiles, chosenProfileId, state)
            return TrayMenuModel(
                status = TrayStatus.of(state),
                profileName = profiles.firstOrNull { it.id == activeId }?.name,
                canConnect = activeId != null,
                profiles = profiles.map { TrayProfile(it.id, it.name, it.id == activeId) },
                canChangeProfile = TunnelShortcuts.canChangeProfile(state),
            )
        }
    }
}
