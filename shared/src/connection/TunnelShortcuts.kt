package org.uci.proxy.connection

import kotlinx.coroutines.flow.StateFlow
import org.uci.proxy.core.port.ActiveProfileStore
import org.uci.proxy.core.port.ProfileRepository
import org.uci.proxy.core.port.TunnelControl
import org.uci.proxy.core.port.TunnelMonitor
import org.uci.proxy.core.port.TunnelState
import org.uci.proxy.core.profile.resolveActiveProfileId
import org.uci.proxy.core.quota.QuotaTracker

/**
 * Conectar y desconectar desde fuera de la pantalla de Conexión: el menú de la app en el escritorio. Hace lo mismo que el
 * botón de [ConnectionViewModel]: conecta el perfil activo y, si la cuota tenía el túnel en pausa, lo da por decidido.
 */
class TunnelShortcuts(
    private val profiles: ProfileRepository,
    private val activeProfileStore: ActiveProfileStore,
    private val control: TunnelControl,
    private val monitor: TunnelMonitor,
    private val quota: QuotaTracker = QuotaTracker.None,
) {
    /** False donde el túnel no existe todavía (iOS): entonces no se ofrece. */
    val isAvailable: Boolean get() = control.isAvailable

    val state: StateFlow<TunnelState> get() = monitor.state

    /** Si hay un perfil al que conectar. */
    val canConnect: Boolean get() = activeProfileId() != null

    suspend fun connect() {
        val id = activeProfileId() ?: return
        if (quota.status.value.paused) quota.allowOverLimit()
        control.connect(id)
    }

    suspend fun disconnect() = control.disconnect()

    private fun activeProfileId(): String? {
        val tunnel = when (val state = monitor.state.value) {
            is TunnelState.Connecting -> state.profileId
            is TunnelState.Connected -> state.profileId
            else -> null
        }
        return resolveActiveProfileId(profiles.profiles.value.map { it.id }, activeProfileStore.activeProfileId.value, tunnel)
    }
}
