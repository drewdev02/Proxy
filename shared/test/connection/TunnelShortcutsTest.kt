package org.uci.proxy.connection

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.uci.proxy.core.data.StoredActiveProfileStore
import org.uci.proxy.core.fakes.InMemoryKeyValueStore
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.model.TunnelState
import org.uci.proxy.core.quota.QuotaStatus
import org.uci.proxy.core.quota.QuotaTracker
import org.uci.proxy.fakes.FakeProfileRepository
import org.uci.proxy.fakes.FakeTunnel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TunnelShortcutsTest {
    private val uci = ProxyProfile("p1", "UCI", "proxy.uci.cu", 8080, ProxyProtocol.HTTP, "ana")
    private val home = ProxyProfile("p2", "Casa", "10.0.0.1", 3128, ProxyProtocol.SOCKS5, "")
    private val storage = InMemoryKeyValueStore()
    private val tunnel = FakeTunnel()

    private fun shortcuts(profiles: List<ProxyProfile> = listOf(uci, home), quota: QuotaTracker = QuotaTracker.None) =
        TunnelShortcuts(FakeProfileRepository(profiles), StoredActiveProfileStore(storage), tunnel, tunnel, quota)

    @Test
    fun `connect uses the chosen profile like the connection screen`() = runTest {
        StoredActiveProfileStore(storage).select("p2")

        shortcuts().connect()

        assertEquals(listOf("p2"), tunnel.connectRequests)
    }

    @Test
    fun `without a choice it connects the first profile`() = runTest {
        shortcuts().connect()

        assertEquals(listOf("p1"), tunnel.connectRequests)
    }

    @Test
    fun `without profiles there is nothing to connect`() = runTest {
        val empty = shortcuts(profiles = emptyList())

        assertFalse(empty.canConnect)
        empty.connect()

        assertTrue(tunnel.connectRequests.isEmpty())
    }

    @Test
    fun `connecting while the quota paused the tunnel means going on`() = runTest {
        val quota = PausedQuota()

        shortcuts(quota = quota).connect()

        assertTrue(quota.allowed)
        assertEquals(listOf("p1"), tunnel.connectRequests)
    }

    @Test
    fun `a pause that still belongs to the previous profile is not lifted for another one`() = runTest {
        val quota = PausedQuota()
        val shortcuts = shortcuts(quota = quota)
        shortcuts.selectProfile("p2")

        shortcuts.connect()

        assertFalse(quota.allowed, "la pausa es de p1: «conectar igual» no vale para p2")
        assertEquals(listOf("p2"), tunnel.connectRequests)
    }

    @Test
    fun `a profile can be chosen without a tunnel but not while connected`() = runTest {
        val shortcuts = shortcuts()

        shortcuts.selectProfile("p2")
        assertEquals("p2", shortcuts.activeProfileId())

        shortcuts.connect()
        shortcuts.selectProfile("p1")
        assertEquals("p2", shortcuts.activeProfileId(), "conectado no se cambia de perfil")
        assertEquals("p2", shortcuts.chosenProfileId.value)
    }

    @Test
    fun `after a failure the profile can be changed again`() {
        assertTrue(TunnelShortcuts.canChangeProfile(TunnelState.Disconnected))
        assertTrue(TunnelShortcuts.canChangeProfile(TunnelState.Failed(org.uci.proxy.core.model.TunnelFailure.EngineStopped)))
        assertFalse(TunnelShortcuts.canChangeProfile(TunnelState.Connecting("p1")))
        assertFalse(TunnelShortcuts.canChangeProfile(TunnelState.Connected("p1")))
    }

    @Test
    fun `disconnect stops the tunnel`() = runTest {
        val shortcuts = shortcuts()
        shortcuts.connect()

        shortcuts.disconnect()

        assertEquals(TunnelState.Disconnected, shortcuts.state.value)
    }

    private class PausedQuota : QuotaTracker {
        var allowed = false
        override val status = MutableStateFlow(QuotaStatus(enabled = true, profileId = "p1", paused = true))
        override fun refresh() = Unit
        override fun allowOverLimit() {
            allowed = true
        }
    }
}
