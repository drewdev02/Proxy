package org.uci.proxy.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.uci.proxy.common.StorageFailure
import org.uci.proxy.common.catchingFailures
import org.uci.proxy.common.classifyStorageError
import org.uci.proxy.common.stateInUi
import org.uci.proxy.connection.TunnelShortcuts
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.TunnelState
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.PlatformInfo
import org.uci.proxy.core.port.ProfileRepository

data class ProfileListUiState(
    val profiles: List<ProxyProfile> = emptyList(),
    /** Por qué falló el último borrado; se muestra hasta que la persona cierra el aviso. */
    val deleteFailure: StorageFailure? = null,
    val tunnel: TunnelUiModel = TunnelUiModel(isAvailable = false, state = TunnelState.Disconnected),
    /** La plataforma («Android», «iOS»…; es un nombre propio, no se traduce), para el pie de la lista. */
    val platformName: String = "",
    /** La versión del sistema, tal como la da la plataforma. */
    val osVersion: String = "",
)

/**
 * El único ViewModel de la lista de perfiles. Lo que comparte con otras pantallas (los perfiles, el túnel, la
 * plataforma) lo lee de los componentes del núcleo, no de otros ViewModels, como recomienda Google.
 */
class ProfileListViewModel(
    private val repository: ProfileRepository,
    /** Conectar desde la lista sigue las reglas de la pantalla de Conexión, el menú y el icono. */
    private val tunnel: TunnelShortcuts,
    platformInfo: PlatformInfo,
    private val logger: Logger,
) : ViewModel() {
    private val deleteFailure = MutableStateFlow<StorageFailure?>(null)
    private val platformName = platformInfo.kind.displayName
    private val osVersion = platformInfo.osVersion

    val uiState: StateFlow<ProfileListUiState> = combine(repository.profiles, deleteFailure, tunnel.state) { profiles, failure, state ->
        ProfileListUiState(
            profiles = profiles,
            deleteFailure = failure,
            tunnel = TunnelUiModel(isAvailable = tunnel.isAvailable, state = state),
            platformName = platformName,
            osVersion = osVersion,
        )
    }.stateInUi(
        viewModelScope,
        ProfileListUiState(
            profiles = repository.profiles.value,
            tunnel = TunnelUiModel(isAvailable = tunnel.isAvailable, state = tunnel.state.value),
            platformName = platformName,
            osVersion = osVersion,
        ),
    )

    fun delete(id: String) {
        viewModelScope.launch {
            // Un fallo del almacén se muestra.
            catchingFailures(
                onFailure = { e ->
                    logger.log(LogLevel.ERROR, TAG, "No se pudo eliminar el perfil $id: ${e.message}")
                    deleteFailure.value = classifyStorageError(e)
                },
            ) { repository.delete(id) }
        }
    }

    fun dismissDeleteError() {
        deleteFailure.value = null
    }

    /** Elige [profileId] y conecta, como si se eligiera en Conexión; con el túnel ocupado no hace nada. */
    fun connect(profileId: String) {
        viewModelScope.launch { if (tunnel.selectProfile(profileId)) tunnel.connect() }
    }

    fun disconnect() {
        viewModelScope.launch { tunnel.disconnect() }
    }

    private companion object {
        const val TAG = "ProfileList"
    }
}
