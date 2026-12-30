package org.uci.proxy

import org.uci.proxy.core.model.TunnelFailure
import org.uci.proxy.core.model.TunnelState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TunnelNoticeTest {
    private val failed = TunnelState.Failed(TunnelFailure.EngineStopped)

    @Test
    fun `a failed attempt to connect is notified`() {
        assertEquals(TunnelNotice.CONNECT_FAILED, TunnelNotice.between(TunnelState.Connecting("p1"), failed))
    }

    @Test
    fun `a tunnel that drops is notified`() {
        assertEquals(TunnelNotice.CONNECTION_LOST, TunnelNotice.between(TunnelState.Connected("p1"), failed))
    }

    @Test
    fun `disconnecting on purpose is not notified`() {
        assertNull(TunnelNotice.between(TunnelState.Connected("p1"), TunnelState.Disconnected))
        assertNull(TunnelNotice.between(TunnelState.Connecting("p1"), TunnelState.Disconnected))
    }

    @Test
    fun `cancelling the administrator password is not notified`() {
        assertNull(TunnelNotice.between(TunnelState.Connecting("p1"), TunnelState.Failed(TunnelFailure.VpnPermissionDenied)))
    }

    @Test
    fun `other country going down and coming back is notified once each`() {
        val up = TunnelState.Connected("p1")
        val down = TunnelState.Connected("p1", vpnDown = true)

        assertEquals(TunnelNotice.COUNTRY_DOWN, TunnelNotice.between(up, down))
        assertEquals(TunnelNotice.COUNTRY_BACK, TunnelNotice.between(down, up))
        assertNull(TunnelNotice.between(down, down.copy(viaProxy = listOf("ejemplo.com"))), "sigue caído: no se repite")
    }

    @Test
    fun `connecting with other country already down is notified`() {
        assertEquals(TunnelNotice.COUNTRY_DOWN, TunnelNotice.between(TunnelState.Connecting("p1"), TunnelState.Connected("p1", vpnDown = true)))
        assertNull(TunnelNotice.between(TunnelState.Connecting("p1"), TunnelState.Connected("p1")))
    }

    @Test
    fun `nothing changes nothing is notified`() {
        assertNull(TunnelNotice.between(TunnelState.Disconnected, TunnelState.Disconnected))
        assertNull(TunnelNotice.between(failed, failed))
        assertNull(TunnelNotice.between(TunnelState.Disconnected, TunnelState.Connecting("p1")))
    }
}
