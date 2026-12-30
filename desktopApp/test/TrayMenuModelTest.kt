package org.uci.proxy

import org.uci.proxy.core.model.ProxyProblem
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.model.TunnelFailure
import org.uci.proxy.core.model.TunnelState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrayMenuModelTest {
    private val uci = ProxyProfile("p1", "UCI", "proxy.uci.cu", 8080, ProxyProtocol.HTTP, "ana")
    private val home = ProxyProfile("p2", "Casa", "10.0.0.1", 3128, ProxyProtocol.SOCKS5, "")
    private val profiles = listOf(uci, home)

    @Test
    fun `without a tunnel it offers to connect the chosen profile and to change it`() {
        val model = TrayMenuModel.of(TunnelState.Disconnected, profiles, chosenProfileId = "p2")

        assertEquals(TrayStatus.DISCONNECTED, model.status)
        assertEquals("Casa", model.profileName)
        assertTrue(model.offersConnect)
        assertTrue(model.canConnect)
        assertTrue(model.canChangeProfile)
        assertEquals(listOf(TrayProfile("p1", "UCI", false), TrayProfile("p2", "Casa", true)), model.profiles)
    }

    @Test
    fun `connected it names the profile of the tunnel and offers to disconnect`() {
        // Aunque la elección guardada sea otra, manda el perfil con el que está conectado el túnel.
        val model = TrayMenuModel.of(TunnelState.Connected("p1"), profiles, chosenProfileId = "p2")

        assertEquals(TrayStatus.CONNECTED, model.status)
        assertEquals("UCI", model.profileName)
        assertFalse(model.offersConnect)
        assertFalse(model.canChangeProfile)
        assertEquals("p1", model.profiles.single { it.selected }.id)
    }

    @Test
    fun `while connecting it offers to disconnect and the profile is locked`() {
        val model = TrayMenuModel.of(TunnelState.Connecting("p2"), profiles, chosenProfileId = "p2")

        assertEquals(TrayStatus.CONNECTING, model.status)
        assertFalse(model.offersConnect)
        assertFalse(model.canChangeProfile)
    }

    @Test
    fun `a failing proxy or a missing vpn is a connection with problems`() {
        val proxy = TrayMenuModel.of(TunnelState.Connected("p1", proxyProblem = ProxyProblem.UNREACHABLE), profiles, null)
        val vpn = TrayMenuModel.of(TunnelState.Connected("p1", vpnDown = true), profiles, null)

        assertEquals(TrayStatus.CONNECTED_WITH_PROBLEM, proxy.status)
        assertEquals(TrayStatus.CONNECTED_WITH_PROBLEM, vpn.status)
    }

    @Test
    fun `after a failure it offers to connect again`() {
        val model = TrayMenuModel.of(TunnelState.Failed(TunnelFailure.EngineStopped), profiles, null)

        assertEquals(TrayStatus.FAILED, model.status)
        assertTrue(model.offersConnect)
        assertTrue(model.canChangeProfile)
        assertEquals("UCI", model.profileName, "sin elección, el primero")
    }

    @Test
    fun `without profiles there is nothing to connect`() {
        val model = TrayMenuModel.of(TunnelState.Disconnected, emptyList(), null)

        assertFalse(model.canConnect)
        assertNull(model.profileName)
        assertTrue(model.profiles.isEmpty())
    }

    @Test
    fun `the taskbar badge has a colour for every state but no tunnel`() {
        assertNull(badgeColor(TrayStatus.DISCONNECTED), "sin túnel no hay punto")
        val colours = listOf(TrayStatus.CONNECTING, TrayStatus.CONNECTED, TrayStatus.CONNECTED_WITH_PROBLEM, TrayStatus.FAILED).map(::badgeColor)
        assertTrue(colours.all { it != null })
        assertEquals(colours.size, colours.toSet().size, "cada estado con su color")
        assertEquals(TrayStatus.CONNECTED, TrayStatus.of(TunnelState.Connected("p1")))
    }
}
