package org.uci.proxy.core.engine

import org.uci.proxy.core.model.NetFailure
import org.uci.proxy.core.model.ProtocolIssue
import org.uci.proxy.core.model.TunnelFailure
import org.uci.proxy.core.proxy.ProxyFailure
import org.uci.proxy.core.proxy.ProxyTestResult
import org.uci.proxy.core.proxy.RefusalReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProxyCheckTest {
    private fun failure(failure: ProxyFailure) = ProxyTestResult.Failure(failure).blockingFailure()

    @Test
    fun `a working proxy does not block the tunnel`() {
        assertNull(ProxyTestResult.Success.blockingFailure())
    }

    @Test
    fun `a refused test destination does not block the tunnel`() {
        assertNull(failure(ProxyFailure.Refused(RefusalReason.FORBIDDEN, "403")))
    }

    @Test
    fun `a timeout is an unreachable proxy`() {
        assertEquals(TunnelFailure.ProxyUnreachable(NetFailure.TIMEOUT), ProxyTestResult.Timeout.blockingFailure())
    }

    @Test
    fun `each credential failure keeps its own reason`() {
        assertEquals(TunnelFailure.ProxyAuthRequired, failure(ProxyFailure.AuthRequired))
        assertEquals(TunnelFailure.ProxyAuthFailed, failure(ProxyFailure.AuthRejected))
        assertEquals(TunnelFailure.ProxyAuthUnsupported(listOf("Kerberos")), failure(ProxyFailure.UnsupportedAuth(listOf("Kerberos"))))
    }

    @Test
    fun `no network is said as such and other network failures keep their kind`() {
        assertEquals(TunnelFailure.NoNetwork, failure(ProxyFailure.Unreachable(NetFailure.NO_NETWORK, "")))
        assertEquals(TunnelFailure.ProxyUnreachable(NetFailure.REFUSED), failure(ProxyFailure.Unreachable(NetFailure.REFUSED, "")))
    }

    @Test
    fun `a server that does not speak the protocol is a mismatch`() {
        assertEquals(
            TunnelFailure.ProxyProtocolMismatch(ProtocolIssue.NOT_SOCKS5),
            failure(ProxyFailure.ProtocolError(ProtocolIssue.NOT_SOCKS5)),
        )
    }
}
