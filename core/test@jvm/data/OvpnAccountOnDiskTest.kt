package org.uci.proxy.core.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.common.RandomIdGenerator
import org.uci.proxy.core.fakes.RecordingLogger
import org.uci.proxy.core.fakes.ReversingProtector
import org.uci.proxy.core.platform.FileKeyValueStore
import org.uci.proxy.core.platform.JvmPlatformInfo
import org.uci.proxy.core.platform.MacKeychainSecretStore
import org.uci.proxy.core.port.OvpnAccount
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.PlatformKind
import org.uci.proxy.core.port.SecretStore
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.fileSize
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** La cuenta de un proveedor con los almacenes de verdad del escritorio, reabiertos como en otro arranque. */
class OvpnAccountOnDiskTest {
    private val directory = Files.createTempDirectory("proxyuci-ovpn")
    private val cacheFile = directory.resolve("cache.properties")
    private val provider = "prueba-${System.nanoTime()}"
    private val onMac = JvmPlatformInfo.fromSystemProperties().kind == PlatformKind.MACOS

    /** Tantos y tan largos como los del plan de pago de un servicio grande. */
    private val servers = List(1700) {
        OvpnServer("$it".padStart(88, 'x'), "NL-FREE#$it", "NL", "Ámsterdam", tier = it % 3, load = it % 100)
    }
    private val account = OvpnAccount(OvpnCredentials("usuario-inventado", "clave-inventada", 2), servers, Instant.fromEpochMilliseconds(1_700_000_000_000))

    @OptIn(ExperimentalPathApi::class)
    @AfterTest
    fun cleanUp() {
        directory.deleteRecursively()
        if (onMac) keychain().remove(StoredOvpnAccountStore.credentialsKey(provider))
    }

    private fun keychain() = MacKeychainSecretStore("org.uci.proxy.tests")

    private fun encrypted() = EncryptedSecretStore(FileKeyValueStore(directory.resolve("secrets.properties")), ReversingProtector())

    private fun survivesRestart(secrets: () -> SecretStore) = runBlocking {
        fun open() = StoredOvpnAccountStore(
            lazy { FileKeyValueStore(cacheFile) },
            secrets(),
            RandomIdGenerator(),
            AppDispatchers(Dispatchers.IO),
            RecordingLogger(),
        )
        assertTrue(open().save(provider, account))

        val loaded = assertNotNull(open().load(provider))

        assertEquals(servers, loaded.servers)
        assertEquals("clave-inventada", loaded.credentials.password)
        assertFalse("inventad" in cacheFile.readText())
        assertTrue(cacheFile.fileSize() in 100_000..1_000_000, "ocupa ${cacheFile.fileSize()} bytes")
        assertTrue(open().delete(provider))
        assertNull(open().load(provider))
        assertFalse("NL-FREE" in cacheFile.readText())
    }

    @Test
    fun `it survives a restart with an encrypted file`() = survivesRestart(::encrypted)

    @Test
    fun `it survives a restart with the macOS keychain`() {
        if (onMac) survivesRestart(::keychain)
    }

    @Test
    fun `a damaged cache file does not break anything`() = runBlocking {
        Files.writeString(cacheFile, "ovpn.$provider.catalog=\\uZZZZ")
        val store = StoredOvpnAccountStore(
            lazy { FileKeyValueStore(cacheFile) },
            encrypted(),
            RandomIdGenerator(),
            AppDispatchers(Dispatchers.IO),
            RecordingLogger(),
        )

        assertNull(store.load(provider))
        assertFalse(store.save(provider, account))
    }
}
