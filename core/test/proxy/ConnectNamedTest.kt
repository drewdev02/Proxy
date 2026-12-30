package org.uci.proxy.core.proxy

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.uci.proxy.core.fakes.FakeProxyConnector
import org.uci.proxy.core.fakes.FakeTunnelConnection
import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.NameOutcome
import org.uci.proxy.core.model.NetFailure
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.port.NameServiceReporter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

class ConnectNamedTest {
    private val profile = ProxyProfile("p1", "UCI", "proxy.uci.cu", 3128, ProxyProtocol.HTTP, "andrey")
    private val publicIp = "149.22.82.28"
    private val target = ProxyTarget(publicIp, 443)
    private val forbidden = ProxyConnectResult.Failed(ProxyFailure.Refused(RefusalReason.FORBIDDEN, "403"))
    private val reports = mutableListOf<Pair<String, NameOutcome>>()
    private val namer = IpNamer(AppSettings(), NameServiceReporter { id, outcome -> reports += id to outcome })

    @Test
    fun `a refusal moves on to the next name and the one that works is reported`() = runTest {
        val connector = FakeProxyConnector { if (it.host.endsWith(".nip.io")) ProxyConnectResult.Connected(FakeTunnelConnection()) else forbidden }
        val tried = mutableListOf<String>()

        val result = connectNamed(connector, profile, "secreto", target, namer, 15.seconds) { tried += it.host }

        assertIs<ProxyConnectResult.Connected>(result)
        assertEquals(listOf("149-22-82-28.sslip.io", "149.22.82.28.nip.io"), tried)
        assertEquals(listOf("149-22-82-28.sslip.io", "149.22.82.28.nip.io"), connector.targets.map { it.host })
        assertEquals(listOf(443, 443), connector.targets.map { it.port })
        assertEquals(listOf("secreto", "secreto"), connector.passwords)
        assertEquals(listOf("sslip" to NameOutcome.REFUSED, "nip" to NameOutcome.WORKED), reports)
    }

    @Test
    fun `when every name is refused the last refusal is returned`() = runTest {
        val connector = FakeProxyConnector { forbidden }

        val result = connectNamed(connector, profile, "", target, namer, 15.seconds)

        assertEquals(forbidden, result)
        assertEquals(listOf("149-22-82-28.sslip.io", "149.22.82.28.nip.io", publicIp), connector.targets.map { it.host })
    }

    @Test
    fun `a network failure stops without trying other names`() = runTest {
        val unreachable = ProxyConnectResult.Failed(ProxyFailure.Unreachable(NetFailure.NO_ROUTE, "sin ruta"))
        val connector = FakeProxyConnector { unreachable }

        val result = connectNamed(connector, profile, "", target, namer, 15.seconds)

        assertEquals(unreachable, result)
        assertEquals(1, connector.targets.size)
        assertEquals(emptyList(), reports)
    }

    @Test
    fun `a timeout gives null and stops`() = runTest {
        val connector = FakeProxyConnector { awaitCancellation() }

        val result = connectNamed(connector, profile, "", target, namer, 15.seconds)

        assertNull(result)
        assertEquals(1, connector.targets.size)
    }
}
