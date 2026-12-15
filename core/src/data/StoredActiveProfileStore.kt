package org.uci.proxy.core.data

import org.uci.proxy.core.port.ActiveProfileStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import org.uci.proxy.core.port.KeyValueStore

/** El perfil elegido. Guardar y publicar van juntos bajo un cerrojo: lo guardado y lo que se ve no se separan. */
class StoredActiveProfileStore(private val keyValueStore: KeyValueStore) : ActiveProfileStore {
    private val state = MutableStateFlow(keyValueStore.getString(ACTIVE_PROFILE_KEY))

    private val lock = SynchronizedObject()

    override val activeProfileId: StateFlow<String?> = state.asStateFlow()

    override fun select(profileId: String) = synchronized(lock) {
        keyValueStore.putString(ACTIVE_PROFILE_KEY, profileId)
        state.value = profileId
    }

    companion object {
        const val ACTIVE_PROFILE_KEY = "active_profile_id"
    }
}
