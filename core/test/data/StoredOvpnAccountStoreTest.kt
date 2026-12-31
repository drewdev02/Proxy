package org.uci.proxy.core.data

import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.fakes.InMemoryKeyValueStore
import org.uci.proxy.core.fakes.InMemorySecretStore
import org.uci.proxy.core.fakes.RecordingLogger
import org.uci.proxy.core.port.KeyValueStore
import org.uci.proxy.core.port.OvpnAccount
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class StoredOvpnAccountStoreTest {
    private val cache = InMemoryKeyValueStore()
    private val secrets = InMemorySecretStore()
    private val logger = RecordingLogger()
    private var saves = 0
    private val store = storeOver(lazyOf(cache))

    private val servers = listOf(
        OvpnServer("s1", "NL-FREE#1", "NL", "Ámsterdam", tier = 0, load = 20),
        OvpnServer("s2", "ES#7", "ES", tier = 2),
    )
    private val account = OvpnAccount(OvpnCredentials(USER, PASSWORD, maxTier = 2), servers, Instant.fromEpochMilliseconds(1_700_000_000_123))
    private val credentialsKey = StoredOvpnAccountStore.credentialsKey("vpn")
    private val catalogKey = StoredOvpnAccountStore.catalogKey("vpn")

    private fun storeOver(cache: Lazy<KeyValueStore>) =
        StoredOvpnAccountStore(cache, secrets, ids = { "marca-${++saves}" }, AppDispatchers(UnconfinedTestDispatcher()), logger)

    /** Pase lo que pase, ni el almacén normal ni el registro ven las credenciales. */
    @AfterTest
    fun nothingSecretOutsideTheSecretStore() {
        val visible = (cache.values.values + logger.entries.map { it.second }).joinToString("\n")
        assertFalse(USER in visible || PASSWORD in visible, visible)
    }

    private fun assertNothingLeft() {
        assertTrue(cache.values.isEmpty() && secrets.secrets.isEmpty(), "quedan ${cache.values.keys + secrets.secrets.keys}")
    }

    @Test
    fun `a saved account is read back whole`() = runTest {
        assertTrue(store.save("vpn", account))

        val loaded = assertNotNull(store.load("vpn"))

        assertEquals(USER, loaded.credentials.username)
        assertEquals(PASSWORD, loaded.credentials.password)
        assertEquals(2, loaded.credentials.maxTier)
        assertEquals(servers, loaded.servers)
        assertEquals(account.savedAt, loaded.savedAt)
        assertNull(store.load("otra"), "cada proveedor tiene la suya")
    }

    @Test
    fun `without an account there is nothing to say`() = runTest {
        assertNull(store.load("vpn"))
        assertTrue(logger.entries.isEmpty())
    }

    @Test
    fun `deleting leaves nothing and can be repeated`() = runTest {
        store.save("vpn", account)

        assertTrue(store.delete("vpn"))
        assertTrue(store.delete("vpn"))

        assertNothingLeft()
    }

    @Test
    fun `half an account is not an account and is deleted`() = runTest {
        store.save("vpn", account)
        cache.remove(catalogKey)
        assertNull(store.load("vpn"))
        assertNothingLeft()

        store.save("vpn", account)
        secrets.remove(credentialsKey)
        assertNull(store.load("vpn"))
        assertNothingLeft()
    }

    @Test
    fun `halves of two different accounts do not make one`() = runTest {
        store.save("vpn", account)
        val old = cache.values.getValue(catalogKey)
        store.save("vpn", account)
        cache.putString(catalogKey, old)

        assertNull(store.load("vpn"))
        assertNothingLeft()
    }

    @Test
    fun `damaged data or data of another version is deleted`() = runTest {
        val damages = listOf<() -> Unit>(
            { cache.putString(catalogKey, cache.values.getValue(catalogKey).dropLast(5)) },
            { secrets.put(credentialsKey, secrets.secrets.getValue(credentialsKey).dropLast(1)) },
            { cache.putString(catalogKey, cache.values.getValue(catalogKey).replace("\"version\":1", "\"version\":0")) },
            { secrets.put(credentialsKey, secrets.secrets.getValue(credentialsKey).replace("\"version\":1", "\"version\":2")) },
            { cache.putString(catalogKey, "{}") },
        )
        damages.forEachIndexed { index, damage ->
            store.save("vpn", account)
            damage()

            assertNull(store.load("vpn"), "daño $index")
            assertNothingLeft()
        }
    }

    @Test
    fun `a store that cannot be read gives nothing and deletes nothing`() = runTest {
        store.save("vpn", account)

        secrets.failOnGet = true
        assertNull(store.load("vpn"))
        secrets.failOnGet = false
        cache.failOnGet = true
        assertNull(store.load("vpn"))
        cache.failOnGet = false

        assertNotNull(store.load("vpn"), "el fallo era pasajero")
    }

    @Test
    fun `a failed save leaves neither half nor the previous account`() = runTest {
        store.save("vpn", account)
        cache.failOnPut = true
        assertFalse(store.save("vpn", account))
        assertNothingLeft()
        cache.failOnPut = false

        store.save("vpn", account)
        secrets.failOnPut = true
        assertFalse(store.save("vpn", account))
        assertNothingLeft()
    }

    @Test
    fun `a failed delete says so and what is left is not an account`() = runTest {
        store.save("vpn", account)
        secrets.failOnRemove = true

        assertFalse(store.delete("vpn"))
        assertNull(store.load("vpn"))

        secrets.failOnRemove = false
        assertTrue(store.delete("vpn"))
        assertNothingLeft()
    }

    @Test
    fun `a cache that cannot be opened is one more failure`() = runTest {
        val broken = storeOver(lazy { error("no se abre") })

        assertNull(broken.load("vpn"))
        assertFalse(broken.save("vpn", account))
        assertFalse(broken.delete("vpn"))
        assertTrue(secrets.secrets.isEmpty())
    }

    @Test
    fun `the account does not show its credentials`() {
        assertFalse(USER in account.toString() || PASSWORD in account.toString())
    }

    private companion object {
        const val USER = "usuario-inventado"
        const val PASSWORD = "clave-inventada"
    }
}
