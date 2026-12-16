package org.uci.proxy.connection

import kotlinx.coroutines.flow.StateFlow
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.TunnelState
import org.uci.proxy.core.model.isIdle
import org.uci.proxy.core.model.profileIdOrNull
import org.uci.proxy.core.port.ActiveProfileStore
import org.uci.proxy.core.port.ProfileRepository
import org.uci.proxy.core.port.TunnelControl
import org.uci.proxy.core.port.TunnelMonitor
import org.uci.proxy.core.profile.resolveActiveProfileId
import org.uci.proxy.core.quota.QuotaTracker

/**
 * Conectar, desconectar y elegir perfil desde fuera de la pantalla de Conexión: el menú de la app y el icono de la barra
 * de menús en el escritorio, y la propia pantalla ([ConnectionViewModel]), para que sigan las mismas reglas: conecta el
 * perfil activo y, si la cuota tenía el túnel en pausa, lo da por decidido; y no deja cambiar de perfil con el túnel
 * ocupado.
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

    /** Los perfiles guardados, para elegir uno desde el menú. */
    val profileList: StateFlow<List<ProxyProfile>> get() = profiles.profiles

    /** El perfil que eligió la persona (puede no existir ya); el que se usa lo da [activeProfileId]. */
    val chosenProfileId: StateFlow<String?> get() = activeProfileStore.activeProfileId

    /** Si hay un perfil al que conectar. */
    val canConnect: Boolean get() = activeProfileId() != null

    suspend fun connect() {
        val id = activeProfileId() ?: return
        // Conectar con la pausa por cuota activa es decidir seguir: no se vuelve a pausar hasta que el consumo baje. Solo si
        // la pausa es de este perfil: recién elegido otro, la cuota puede seguir siendo la del anterior.
        val status = quota.status.value
        if (status.paused && status.profileId == id) quota.allowOverLimit()
        control.connect(id)
    }

    suspend fun disconnect() = control.disconnect()

    /**
     * Elige el perfil con el que conectar. Con el túnel ocupado no se cambia: primero hay que desconectar.
     * @return si se eligió (false con el túnel ocupado).
     */
    fun selectProfile(id: String): Boolean {
        if (!canChangeProfile(monitor.state.value)) return false
        activeProfileStore.select(id)
        return true
    }

    /** El perfil con el que se conecta o está conectado: el del túnel, si no el elegido, si no el primero. */
    fun activeProfileId(): String? = activeProfileId(profiles.profiles.value, activeProfileStore.activeProfileId.value, monitor.state.value)

    companion object {
        /** Solo sin túnel (o tras un fallo) se puede cambiar de perfil: primero hay que desconectar. */
        fun canChangeProfile(state: TunnelState): Boolean = state.isIdle

        /** [activeProfileId] a partir de unos valores concretos, para quien ya los observa. */
        fun activeProfileId(profiles: List<ProxyProfile>, chosen: String?, state: TunnelState): String? =
            resolveActiveProfileId(profiles.map { it.id }, chosen, state.profileIdOrNull())
    }
}
