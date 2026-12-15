package org.uci.proxy.core.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.uci.proxy.core.model.IpNameService
import org.uci.proxy.core.model.NameOutcome
import org.uci.proxy.core.port.KeyValueStore
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Los almacenes reciben escrituras desde varias corrutinas a la vez (el motor informa de cada servicio de nombres en
 * paralelo): ninguna puede perderse, ni en memoria ni en el [KeyValueStore]. Con hilos de verdad, no con tiempo virtual.
 */
class ConcurrentStoresTest {
    /** Un almacén seguro entre hilos, algo lento al escribir para que dos escrituras se crucen si nada lo impide. */
    private class SlowKeyValueStore : KeyValueStore {
        val values = ConcurrentHashMap<String, String>()

        override fun getString(key: String): String? = values[key]

        override fun putString(key: String, value: String) {
            Thread.sleep(0, 200_000)
            values[key] = value
            Thread.sleep(0, 200_000)
        }

        override fun remove(key: String) {
            values.remove(key)
        }
    }

    private val clock = object : Clock {
        override fun now() = Instant.fromEpochMilliseconds(1_700_000_000_000)
    }

    private fun concurrently(times: Int, block: (Int) -> Unit) = runBlocking {
        coroutineScope { repeat(times) { index -> launch(Dispatchers.Default) { block(index) } } }
    }

    @Test
    fun `name service reports for different services are all kept`() {
        val store = SlowKeyValueStore()
        val repository = StoredNameServiceStatusRepository(store, clock)

        concurrently(COUNT) { repository.report("servicio-$it", NameOutcome.WORKED) }

        assertEquals(COUNT, repository.statuses.value.size, "en memoria")
        assertEquals(COUNT, StoredNameServiceStatusRepository(store, clock).statuses.value.size, "guardados")
    }

    @Test
    fun `added name services and changed flags are all kept`() {
        val store = SlowKeyValueStore()
        val repository = StoredSettingsRepository(store)
        val builtIn = repository.settings.value.nameServices.size

        concurrently(COUNT) { index ->
            when (index) {
                0 -> repository.setAnswerConnectivityChecks(false)
                1 -> repository.setIntranetDirect(false)
                2 -> repository.setVpnFallbackToProxy(false)
                3 -> repository.updateQuota { it.copy(checkMinutes = 42) }
                else -> repository.addNameService(IpNameService("propio-$index", "Propio $index", "{ip}.example"))
            }
        }

        for (settings in listOf(repository.settings.value, StoredSettingsRepository(store).settings.value)) {
            assertEquals(builtIn + COUNT - 4, settings.nameServices.size)
            assertEquals(false, settings.answerConnectivityChecks)
            assertEquals(false, settings.intranetDirect)
            assertEquals(false, settings.vpnFallbackToProxy)
            assertEquals(42, settings.quota.checkMinutes)
        }
    }

    @Test
    fun `the active profile in memory is the one saved`() {
        repeat(20) {
            val store = SlowKeyValueStore()
            val active = StoredActiveProfileStore(store)

            concurrently(8) { active.select("perfil-$it") }

            assertEquals(store.values[StoredActiveProfileStore.ACTIVE_PROFILE_KEY], active.activeProfileId.value)
        }
    }

    private companion object {
        const val COUNT = 64
    }
}
