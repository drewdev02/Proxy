package org.uci.proxy.core.engine

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.data.StoredProfileRepository
import org.uci.proxy.core.dns.dnsQuery
import org.uci.proxy.core.fakes.FakePlatformTunnel
import org.uci.proxy.core.fakes.FakeProxyConnector
import org.uci.proxy.core.fakes.FakeTunnelConnection
import org.uci.proxy.core.fakes.InMemoryKeyValueStore
import org.uci.proxy.core.fakes.InMemorySecretStore
import org.uci.proxy.core.fakes.RecordingLogger
import org.uci.proxy.core.fakes.fakeEngines
import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.CountryExit
import org.uci.proxy.core.model.CountryExitSecrets
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.model.NetFailure
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.model.RouteExit
import org.uci.proxy.core.model.RouteRule
import org.uci.proxy.core.model.RoutingRules
import org.uci.proxy.core.model.RuleKind
import org.uci.proxy.core.model.TunnelFailure
import org.uci.proxy.core.model.TunnelState
import org.uci.proxy.core.packet.Ipv4Packet
import org.uci.proxy.core.packet.PROTOCOL_TCP
import org.uci.proxy.core.packet.PROTOCOL_UDP
import org.uci.proxy.core.packet.TcpFlags
import org.uci.proxy.core.packet.TcpSegment
import org.uci.proxy.core.packet.UdpDatagram
import org.uci.proxy.core.packet.buildTcpPacket
import org.uci.proxy.core.packet.buildUdpPacket
import org.uci.proxy.core.packet.formatIpv4
import org.uci.proxy.core.packet.internetChecksum
import org.uci.proxy.core.packet.parseIpv4
import org.uci.proxy.core.packet.readInt
import org.uci.proxy.core.packet.readU16
import org.uci.proxy.core.packet.sumWords
import org.uci.proxy.core.packet.writeInt
import org.uci.proxy.core.packet.writeU16
import org.uci.proxy.core.port.ConnectionOwner
import org.uci.proxy.core.port.TcpException
import org.uci.proxy.core.proxy.ProxyConnectors
import org.uci.proxy.core.vpn.CountryExitStart
import org.uci.proxy.core.vpn.VpnConnectResult
import org.uci.proxy.core.vpn.VpnNetwork
import org.uci.proxy.core.vpn.VpnSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private val VPN_ADDRESS = parseIpv4("10.98.0.9")!!
private val VPN_DNS = parseIpv4("10.98.0.1")!!

/** Una sesión VPN en memoria: lo que la prueba meta en [fromServer] llega al motor, y lo que el motor envíe queda en [sent]. */
private class ScriptedVpnSession : VpnSession {
    override val network = VpnNetwork(address = "10.98.0.9", prefixLength = 16, dnsServers = listOf("10.98.0.1"), mtu = 1500)
    val sent = mutableListOf<ByteArray>()
    val fromServer = Channel<ByteArray>(Channel.UNLIMITED)
    var closed = false
        private set

    /** La sesión murió por debajo: escribir lanza, como OpenVPN con la conexión del proxy rota. */
    var broken = false

    override suspend fun writePacket(packet: ByteArray) {
        if (broken) throw TcpException(NetFailure.RESET, "conexión con el proxy perdida")
        sent += packet
    }

    override suspend fun receive(onPacket: suspend (ByteArray) -> Unit) {
        for (packet in fromServer) onPacket(packet)
    }

    override fun close() {
        closed = true
        fromServer.close()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SplitRoutingTest {
    private val logger = RecordingLogger()
    private val stateStore = TunnelStateStore()
    private val platformTunnel = FakePlatformTunnel()
    private val tun get() = platformTunnel.tun
    private val proxyTunnel = FakeTunnelConnection()
    private val connector = FakeProxyConnector.connectingTo(proxyTunnel)
    private val start = CountryExitStart(CountryExit.OpenVpn("pais.ovpn", "vpnuser"), CountryExitSecrets.OpenVpn("client\n", "vpnpass"))

    private val rules = RoutingRules(
        enabled = true,
        defaultExit = RouteExit.PROXY,
        rules = listOf(
            RouteRule(RuleKind.DOMAIN, "netflix.com", RouteExit.VPN),
            RouteRule(RuleKind.DOMAIN, "ads.example", RouteExit.BLOCK),
            RouteRule(RuleKind.IP, "200.55.0.0/16", RouteExit.DIRECT),
        ),
    )
    private val profile = ProxyProfile("p1", "UCI", "proxy.uci.cu", 3128, ProxyProtocol.HTTP, "andrey", CountryExit.OpenVpn("pais.ovpn", "vpnuser"), rules)

    /** La app dueña de cada conexión, por su puerto de origen. */
    private val appsByPort = mutableMapOf<Int, List<String>>()
    private val owner = ConnectionOwner { _, _, sourcePort, _, _ -> appsByPort[sourcePort].orEmpty() }

    /** Lo que devuelve cada intento de abrir la VPN, por orden; el último se repite. */
    private val results = ArrayDeque<VpnConnectResult>()
    private val sessions = mutableListOf<ScriptedVpnSession>()
    private var attempts = 0
    private val exit = fakeEngines { _, _ ->
        attempts++
        val next = if (results.size > 1) results.removeFirst() else results.firstOrNull() ?: VpnConnectResult.Connected(ScriptedVpnSession())
        // Cada conexión correcta es una sesión nueva.
        if (next is VpnConnectResult.Connected) VpnConnectResult.Connected(ScriptedVpnSession().also { sessions += it }) else next
    }

    private fun TestScope.connect(
        profile: ProxyProfile = this@SplitRoutingTest.profile,
        vpn: CountryExitStart? = start,
        settings: AppSettings = AppSettings(),
    ) = backgroundScope.launch {
        val dispatchers = AppDispatchers(background = UnconfinedTestDispatcher(testScheduler))
        val runner = TunnelRunner(
            profiles = StoredProfileRepository(InMemoryKeyValueStore(), InMemorySecretStore(), dispatchers, logger),
            addressPlanner = TunAddressPlanner(localAddresses = { emptyList() }, randomBytes = { ByteArray(it) { 56 } }),
            engineFactory = TunnelEngineFactory(ProxyConnectors(listOf(connector)), { ByteArray(it) { 1 } }, testScheduler.timeSource, logger, owner = owner),
            hostResolver = { "10.8.0.20" },
            stateStore = stateStore,
            dispatchers = dispatchers,
            logger = logger,
            engines = exit,
            timeSource = testScheduler.timeSource,
        )
        runner.run(platformTunnel, profile, "x", settings = settings, vpn = vpn)
    }.also { runCurrent() }

    private val app get() = parseIpv4(assertNotNull(platformTunnel.config).address)!!
    private val tunDns get() = parseIpv4(assertNotNull(platformTunnel.config).dnsServer)!!
    private val session get() = sessions.last()

    private fun TestScope.send(packet: ByteArray) {
        tun.inject(packet)
        runCurrent()
    }

    private fun TestScope.fromVpn(packet: ByteArray) {
        session.fromServer.trySend(packet)
        runCurrent()
    }

    private fun TestScope.askDns(name: String, port: Int = 41000) =
        send(buildUdpPacket(app, tunDns, sourcePort = port, destinationPort = 53, payload = dnsQuery(name, id = 0x4242)))

    private fun syn(destination: Int, port: Int = 443, sourcePort: Int = 50000) =
        buildTcpPacket(app, destination, sourcePort, port, sequence = 100, acknowledgment = 0, flags = TcpFlags.SYN, window = 65535)

    /** La pila TCP del túnel (el camino del proxy) contestó al SYN en nombre de [destination]. */
    private fun assertAnsweredByProxyStack(destination: Int) {
        val reply = lastToApp()
        val segment = assertNotNull(TcpSegment.parse(reply))
        assertEquals(destination, reply.source)
        assertTrue(segment.has(TcpFlags.SYN) && segment.has(TcpFlags.ACK), "SYN-ACK de la pila local")
    }

    /** La dirección inventada que el DNS del túnel da a [name]. */
    private fun TestScope.fakeAddressOf(name: String): Int {
        askDns(name, port = 42000)
        val payload = UdpDatagram.parse(lastToApp())!!.payload
        return payload.readInt(payload.size - 4)
    }

    private fun lastToApp() = assertNotNull(Ipv4Packet.parse(tun.written.last()))

    private fun assertValidChecksums(bytes: ByteArray) {
        val packet = assertNotNull(Ipv4Packet.parse(bytes))
        assertEquals(0, internetChecksum(sumWords(bytes, 0, packet.headerLength)), "checksum IP")
        val pseudoHeader = sumWords(bytes, 12, 8) + packet.protocol + packet.payloadLength
        assertEquals(0, internetChecksum(pseudoHeader + sumWords(bytes, packet.headerLength, packet.payloadLength)), "checksum TCP/UDP")
    }

    /** La respuesta del DNS de la VPN a la consulta 0x4242 por [name], con la IP [address]. */
    private fun vpnDnsAnswer(name: String, address: String?, port: Int = 41000, id: Int = 0x4242): ByteArray {
        val query = dnsQuery(name, id = id)
        if (address == null) {
            query.writeU16(2, 0x8183) // NXDOMAIN, sin respuestas
            return buildUdpPacket(VPN_DNS, VPN_ADDRESS, sourcePort = 53, destinationPort = port, payload = query)
        }
        val answer = ByteArray(16).also {
            it.writeU16(0, 0xC00C)
            it.writeU16(2, 1)
            it.writeU16(4, 1)
            it.writeInt(6, 300)
            it.writeU16(10, 4)
            it.writeInt(12, parseIpv4(address)!!)
        }
        val message = query + answer
        message.writeU16(2, 0x8180)
        message.writeU16(6, 1)
        return buildUdpPacket(VPN_DNS, VPN_ADDRESS, sourcePort = 53, destinationPort = port, payload = message)
    }

    @Test
    fun `names that go abroad are asked to the VPN's DNS and the real answer reaches the app`() = runTest(UnconfinedTestDispatcher()) {
        connect()

        askDns("www.netflix.com")
        val query = assertNotNull(Ipv4Packet.parse(session.sent.single()))
        assertEquals(VPN_ADDRESS, query.source, "sale con la dirección de la VPN")
        assertEquals(VPN_DNS, query.destination, "al DNS de la VPN")
        assertValidChecksums(session.sent.single())
        assertTrue(tun.written.isEmpty(), "no se contesta con el DNS falso")

        fromVpn(vpnDnsAnswer("www.netflix.com", "52.1.2.3"))
        val reply = lastToApp()
        assertEquals(tunDns, reply.source, "como si contestara el DNS del túnel")
        assertEquals(app, reply.destination)
        assertValidChecksums(tun.written.last())
        val payload = UdpDatagram.parse(reply)!!.payload
        assertEquals("52.1.2.3", formatIpv4(payload.readInt(payload.size - 4)))
    }

    @Test
    fun `other names get the fake DNS as always`() = runTest(UnconfinedTestDispatcher()) {
        connect()

        askDns("www.uci.cu")

        assertTrue(session.sent.isEmpty())
        val payload = UdpDatagram.parse(lastToApp())!!.payload
        assertTrue(formatIpv4(payload.readInt(payload.size - 4)).startsWith("10."), "una dirección inventada")
    }

    @Test
    fun `a connection to an address learned from the VPN goes through the VPN both ways`() = runTest(UnconfinedTestDispatcher()) {
        connect()
        askDns("www.netflix.com")
        fromVpn(vpnDnsAnswer("www.netflix.com", "52.1.2.3"))
        val server = parseIpv4("52.1.2.3")!!

        send(syn(server))
        val out = assertNotNull(Ipv4Packet.parse(session.sent.last()))
        assertEquals(PROTOCOL_TCP, out.protocol)
        assertEquals(VPN_ADDRESS, out.source)
        assertEquals(server, out.destination)
        assertValidChecksums(session.sent.last())
        assertTrue(connector.targets.isEmpty(), "no pasa por el proxy")

        val synAck = buildTcpPacket(server, VPN_ADDRESS, 443, 50000, 7000, 101, TcpFlags.SYN or TcpFlags.ACK, 65535)
        fromVpn(synAck)
        val back = lastToApp()
        assertEquals(server, back.source)
        assertEquals(app, back.destination, "vuelve a la dirección de la interfaz")
        assertValidChecksums(tun.written.last())
    }

    @Test
    fun `UDP to an address learned from the VPN also goes through it`() = runTest(UnconfinedTestDispatcher()) {
        connect()
        askDns("video.netflix.com")
        fromVpn(vpnDnsAnswer("video.netflix.com", "52.1.2.4"))

        send(buildUdpPacket(app, parseIpv4("52.1.2.4")!!, 50001, 443, ByteArray(1200)))

        val out = assertNotNull(Ipv4Packet.parse(session.sent.last()))
        assertEquals(PROTOCOL_UDP, out.protocol, "QUIC sale por la VPN en vez de rechazarse")
        assertValidChecksums(session.sent.last())
    }

    @Test
    fun `blocked names are refused at once`() = runTest(UnconfinedTestDispatcher()) {
        connect()
        askDns("tracker.ads.example")
        val payload = UdpDatagram.parse(lastToApp())!!.payload
        val fake = payload.readInt(payload.size - 4)

        send(syn(fake))

        val reply = lastToApp()
        val segment = assertNotNull(TcpSegment.parse(reply))
        assertTrue(segment.has(TcpFlags.RST))
        assertTrue(connector.targets.isEmpty())
        assertTrue(session.sent.size == 0)
    }

    @Test
    fun `direct ranges are left out of the interface`() = runTest(UnconfinedTestDispatcher()) {
        connect()

        val routes = assertNotNull(platformTunnel.config).routes
        assertFalse(routes.any { it.contains(parseIpv4("200.55.1.1")!!) }, "lo directo no entra en el túnel")
        assertTrue(routes.any { it.contains(parseIpv4("8.8.8.8")!!) })
    }

    @Test
    fun `if the VPN does not connect the tunnel still starts and its names use the proxy`() = runTest(UnconfinedTestDispatcher()) {
        results += VpnConnectResult.Failed(TunnelFailure.VpnServerUnreachable)
        connect()

        assertEquals(TunnelState.Connected("p1", vpnDown = true), stateStore.state.value)
        askDns("www.netflix.com")
        assertEquals(1, tun.written.size, "contestado con el DNS falso, para ir por el proxy")
    }

    @Test
    fun `when the VPN drops it warns and falls back to the proxy and comes back on retry`() = runTest(UnconfinedTestDispatcher()) {
        connect()
        assertEquals(TunnelState.Connected("p1"), stateStore.state.value)
        val first = session

        first.fromServer.close()
        runCurrent()
        assertTrue(first.closed)
        assertEquals(TunnelState.Connected("p1", vpnDown = true), stateStore.state.value)
        assertTrue(platformTunnel.config != null && !tun.closed, "el túnel sigue en pie")
        askDns("www.netflix.com")
        assertTrue(first.sent.isEmpty())

        advanceTimeBy(6.seconds)
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(TunnelState.Connected("p1"), stateStore.state.value)
        askDns("www.netflix.com", port = 41001)
        assertEquals(1, session.sent.size, "la nueva sesión recibe la consulta")
    }

    @Test
    fun `a VPN session that fails to write sends its traffic through the proxy without bringing the tunnel down`() = runTest(UnconfinedTestDispatcher()) {
        connect()
        askDns("www.netflix.com")
        fromVpn(vpnDnsAnswer("www.netflix.com", "52.1.2.3"))
        val server = parseIpv4("52.1.2.3")!!
        val first = session

        first.broken = true
        send(syn(server))

        assertAnsweredByProxyStack(server)
        assertTrue(first.closed, "se cierra para que el supervisor vea la caída")
        assertEquals(TunnelState.Connected("p1", vpnDown = true), stateStore.state.value)
        assertFalse(tun.closed, "el túnel sigue en pie")
        val written = tun.written.size
        askDns("www.netflix.com", port = 41001)
        assertEquals(written + 1, tun.written.size, "contestado con el DNS falso, para ir por el proxy")

        advanceTimeBy(6.seconds)
        runCurrent()
        assertEquals(TunnelState.Connected("p1"), stateStore.state.value, "y se reintenta como en cualquier caída")
    }

    @Test
    fun `bad VPN credentials are not retried`() = runTest(UnconfinedTestDispatcher()) {
        results += VpnConnectResult.Failed(TunnelFailure.VpnAuthFailed)
        connect()

        advanceTimeBy(300.seconds)
        runCurrent()

        assertEquals(1, attempts)
        assertEquals(TunnelState.Connected("p1", vpnDown = true), stateStore.state.value)
    }

    @Test
    fun `rules without the VPN never open it`() = runTest(UnconfinedTestDispatcher()) {
        connect(profile.copy(routing = RoutingRules(enabled = true, rules = listOf(RouteRule(RuleKind.DOMAIN, "ads.example", RouteExit.BLOCK)))))

        assertEquals(0, attempts)
        assertEquals(TunnelState.Connected("p1"), stateStore.state.value)
    }

    private val allThroughVpn get() = profile.copy(routing = RoutingRules())
    private val killSwitch = AppSettings(vpnFallbackToProxy = false)

    /** El túnel contestó al último SYN con un RST, sin abrir nada en el proxy. */
    private fun assertReset() {
        assertTrue(assertNotNull(TcpSegment.parse(lastToApp())).has(TcpFlags.RST))
        assertTrue(connector.targets.isEmpty(), "nada por el proxy")
    }

    @Test
    fun `without rules a profile with a VPN sends names and connections through it as with rules`() = runTest(UnconfinedTestDispatcher()) {
        connect(allThroughVpn)

        assertEquals(1, attempts)
        val config = assertNotNull(platformTunnel.config)
        assertTrue(config.routes.any { it.contains(VPN_DNS) }, "la red de la VPN entra en la interfaz")
        askDns("www.google.com")
        val query = assertNotNull(Ipv4Packet.parse(session.sent.single()))
        assertEquals(VPN_DNS, query.destination, "el DNS se pregunta a la VPN")
        fromVpn(vpnDnsAnswer("www.google.com", "142.250.1.1"))
        val answer = UdpDatagram.parse(lastToApp())!!.payload
        assertEquals("142.250.1.1", formatIpv4(answer.readInt(answer.size - 4)), "la app recibe la IP real")

        send(buildUdpPacket(app, parseIpv4("142.250.1.1")!!, 50001, 443, ByteArray(1200)))
        send(syn(parseIpv4("8.8.8.8")!!))

        assertEquals(PROTOCOL_UDP, Ipv4Packet.parse(session.sent[1])!!.protocol, "el UDP sigue pasando")
        assertEquals(PROTOCOL_TCP, Ipv4Packet.parse(session.sent[2])!!.protocol, "y una IP sin nombre también va por la VPN")
        assertTrue(connector.targets.isEmpty())
    }

    private fun TestScope.assertStartsWithVpnDown(settings: AppSettings) {
        results += VpnConnectResult.Failed(TunnelFailure.VpnServerUnreachable)
        connect(allThroughVpn, settings = settings)

        assertNotNull(platformTunnel.config)
        assertEquals(TunnelState.Connected("p1", vpnDown = true, vpnBlocked = !settings.vpnFallbackToProxy), stateStore.state.value)
    }

    @Test
    fun `without rules and the VPN down at start the tunnel starts and says so`() = runTest(UnconfinedTestDispatcher()) {
        assertStartsWithVpnDown(AppSettings())
    }

    @Test
    fun `without rules and the VPN down at start the tunnel starts and says so with the kill switch too`() =
        runTest(UnconfinedTestDispatcher()) {
            assertStartsWithVpnDown(killSwitch)
        }

    @Test
    fun `without rules and the VPN down at start its traffic goes through the proxy`() = runTest(UnconfinedTestDispatcher()) {
        results += VpnConnectResult.Failed(TunnelFailure.VpnServerUnreachable)
        connect(allThroughVpn)
        val server = parseIpv4("8.8.8.8")!!

        send(syn(server))

        assertAnsweredByProxyStack(server)
    }

    @Test
    fun `without rules and the VPN down at start the kill switch blocks its traffic`() = runTest(UnconfinedTestDispatcher()) {
        results += VpnConnectResult.Failed(TunnelFailure.VpnServerUnreachable)
        connect(allThroughVpn, settings = killSwitch)

        send(syn(parseIpv4("8.8.8.8")!!))
        assertReset()
        val written = tun.written.size
        askDns("www.google.com")
        send(buildUdpPacket(app, parseIpv4("8.8.4.4")!!, 50001, 443, ByteArray(100)))

        assertEquals(written, tun.written.size, "ni DNS falso ni respuesta al UDP")
    }

    @Test
    fun `without rules bad VPN credentials fail the tunnel in both modes and no interface is created`() = runTest(UnconfinedTestDispatcher()) {
        for (settings in listOf(AppSettings(), killSwitch)) {
            results.clear()
            results += VpnConnectResult.Failed(TunnelFailure.VpnAuthFailed)
            connect(allThroughVpn, settings = settings)

            assertEquals(TunnelState.Failed(TunnelFailure.VpnAuthFailed), stateStore.state.value)
            assertEquals(null, platformTunnel.config)
        }
    }

    @Test
    fun `with the kill switch what goes abroad is blocked while the VPN is down and resumes when it comes back`() =
        runTest(UnconfinedTestDispatcher()) {
            connect(settings = killSwitch)
            askDns("www.netflix.com")
            fromVpn(vpnDnsAnswer("www.netflix.com", "52.1.2.3"))
            val server = parseIpv4("52.1.2.3")!!

            session.fromServer.close()
            runCurrent()
            assertEquals(TunnelState.Connected("p1", vpnDown = true, vpnBlocked = true), stateStore.state.value)
            send(syn(server))
            assertReset()
            val written = tun.written.size
            askDns("www.netflix.com", port = 41001)
            assertEquals(written, tun.written.size, "su DNS no se contesta: un DNS falso lo llevaría al proxy")
            // Lo que va por el proxy por las reglas sigue igual.
            send(syn(parseIpv4("1.2.3.4")!!, sourcePort = 50010))
            assertAnsweredByProxyStack(parseIpv4("1.2.3.4")!!)

            advanceTimeBy(6.seconds)
            runCurrent()
            assertEquals(TunnelState.Connected("p1"), stateStore.state.value)
            send(syn(server, sourcePort = 50020))
            assertEquals(server, Ipv4Packet.parse(session.sent.last())!!.destination, "vuelve a salir por la VPN")
        }

    @Test
    fun `with the kill switch a session that fails to write blocks instead of using the proxy`() = runTest(UnconfinedTestDispatcher()) {
        connect(settings = killSwitch)
        askDns("www.netflix.com")
        fromVpn(vpnDnsAnswer("www.netflix.com", "52.1.2.3"))

        session.broken = true
        send(syn(parseIpv4("52.1.2.3")!!))

        assertReset()
        assertFalse(tun.closed)
    }

    @Test
    fun `stopping the tunnel closes the VPN`() = runTest(UnconfinedTestDispatcher()) {
        val job = connect()
        val current = session

        job.cancel()
        runCurrent()

        assertTrue(current.closed)
        assertTrue(tun.closed)
        assertEquals(TunnelState.Disconnected, stateStore.state.value)
    }

    private val appRules = RoutingRules(
        enabled = true,
        rules = listOf(
            RouteRule(RuleKind.APP, "com.netflix.mediaclient", RouteExit.VPN),
            RouteRule(RuleKind.APP, "com.tiktok", RouteExit.BLOCK),
            RouteRule(RuleKind.APP, "cu.uci.correo", RouteExit.DIRECT),
        ),
    )

    @Test
    fun `an app that goes abroad has its fake address resolved by the VPN and its connection translated both ways`() =
        runTest(UnconfinedTestDispatcher()) {
            connect(profile.copy(routing = appRules))
            val fake = fakeAddressOf("www.netflix.com")
            appsByPort[50000] = listOf("com.netflix.mediaclient")

            // El primer SYN dispara la resolución por la VPN y se descarta: la app lo reintentará.
            send(syn(fake, sourcePort = 50000))
            val query = assertNotNull(Ipv4Packet.parse(session.sent.single()))
            val queryDns = UdpDatagram.parse(query)!!
            assertEquals(VPN_DNS, query.destination)
            assertEquals(53, queryDns.destinationPort)
            assertTrue(connector.targets.isEmpty(), "ni por el proxy")
            fromVpn(vpnDnsAnswer("www.netflix.com", "52.1.2.3", port = queryDns.sourcePort, id = queryDns.payload.readU16(0)))
            assertTrue(tun.written.size == 1, "la respuesta a la resolución propia no llega a las apps")

            // El reintento sale ya hacia la IP real.
            send(syn(fake, sourcePort = 50000))
            val out = assertNotNull(Ipv4Packet.parse(session.sent.last()))
            assertEquals(VPN_ADDRESS, out.source)
            assertEquals("52.1.2.3", formatIpv4(out.destination))
            assertValidChecksums(session.sent.last())

            // Y la respuesta vuelve con la dirección inventada, que es a la que la app conectó.
            fromVpn(buildTcpPacket(parseIpv4("52.1.2.3")!!, VPN_ADDRESS, 443, 50000, 7000, 101, TcpFlags.SYN or TcpFlags.ACK, 65535))
            val back = lastToApp()
            assertEquals(fake, back.source)
            assertEquals(app, back.destination)
            assertValidChecksums(tun.written.last())
        }

    @Test
    fun `other apps going to the same name still use the proxy`() = runTest(UnconfinedTestDispatcher()) {
        connect(profile.copy(routing = appRules))
        val fake = fakeAddressOf("www.netflix.com")
        appsByPort[50001] = listOf("com.android.chrome")

        send(syn(fake, sourcePort = 50001))

        assertTrue(session.sent.isEmpty())
        assertAnsweredByProxyStack(fake)
    }

    @Test
    fun `a blocked app is refused at once`() = runTest(UnconfinedTestDispatcher()) {
        connect(profile.copy(routing = appRules))
        val fake = fakeAddressOf("www.tiktok.com")
        appsByPort[50002] = listOf("com.tiktok")

        send(syn(fake, sourcePort = 50002))

        assertTrue(assertNotNull(TcpSegment.parse(lastToApp())).has(TcpFlags.RST))
        assertTrue(connector.targets.isEmpty())
    }

    @Test
    fun `a name the VPN cannot resolve sends the app's connection through the proxy`() = runTest(UnconfinedTestDispatcher()) {
        connect(profile.copy(routing = appRules))
        val fake = fakeAddressOf("nada.invalid")
        appsByPort[50003] = listOf("com.netflix.mediaclient")

        send(syn(fake, sourcePort = 50003))
        val query = UdpDatagram.parse(assertNotNull(Ipv4Packet.parse(session.sent.single())))!!
        fromVpn(vpnDnsAnswer("nada.invalid", null, port = query.sourcePort, id = query.payload.readU16(0)))
        send(syn(fake, sourcePort = 50003))

        assertEquals(1, session.sent.size, "solo la consulta")
        assertAnsweredByProxyStack(fake)
        // Que salga por el proxy en vez de por Otro País tiene que verse en el registro y en la interfaz, no pasar en silencio.
        assertTrue(logger.entries.any { (level, message) -> level == LogLevel.WARN && "nada.invalid" in message && "proxy" in message })
        assertEquals(listOf("nada.invalid"), (stateStore.state.value as TunnelState.Connected).viaProxy)
    }

    @Test
    fun `the names that go through the proxy are listed once and cleared when the VPN comes back`() = runTest(UnconfinedTestDispatcher()) {
        connect(profile.copy(routing = appRules))
        appsByPort[50003] = listOf("com.netflix.mediaclient")
        appsByPort[50004] = listOf("com.netflix.mediaclient")

        // El mismo nombre dos veces: tras la primera queda como no resoluble y no se vuelve a preguntar ni a apuntar.
        val fake = fakeAddressOf("nada.invalid")
        send(syn(fake, sourcePort = 50003))
        val query = UdpDatagram.parse(assertNotNull(Ipv4Packet.parse(session.sent.single())))!!
        fromVpn(vpnDnsAnswer("nada.invalid", null, port = query.sourcePort, id = query.payload.readU16(0)))
        send(syn(fake, sourcePort = 50004))
        assertEquals(listOf("nada.invalid"), (stateStore.state.value as TunnelState.Connected).viaProxy)

        // La VPN se cae y vuelve: se reintenta todo, así que la lista empieza de cero.
        session.fromServer.close()
        runCurrent()
        advanceTimeBy(6.seconds)
        runCurrent()
        assertEquals(TunnelState.Connected("p1"), stateStore.state.value)
    }

    private val netflixApp = listOf("com.netflix.mediaclient")

    /**
     * Una app con regla «Otro País» va a [name], cuyo DNS de la VPN dice que no existe ([answered]) o no contesta. Devuelve
     * la dirección inventada, tras el segundo SYN (el primero dispara la resolución y se descarta).
     */
    private fun TestScope.connectToUnresolvable(settings: AppSettings, answered: Boolean, name: String = "nada.invalid"): Int {
        connect(profile.copy(routing = appRules), settings = settings)
        val fake = fakeAddressOf(name)
        appsByPort[50003] = netflixApp
        send(syn(fake, sourcePort = 50003))
        val query = UdpDatagram.parse(assertNotNull(Ipv4Packet.parse(session.sent.single())))!!
        if (answered) {
            fromVpn(vpnDnsAnswer(name, null, port = query.sourcePort, id = query.payload.readU16(0)))
        } else {
            advanceTimeBy(6.seconds)
            runCurrent()
        }
        send(syn(fake, sourcePort = 50003))
        return fake
    }

    private fun assertBlockedWithoutProxy(name: String = "nada.invalid") {
        assertTrue(assertNotNull(TcpSegment.parse(lastToApp())).has(TcpFlags.RST), "RST como una regla «Bloquear»")
        assertTrue(connector.targets.isEmpty(), "nada por el proxy")
        assertEquals(emptyList(), (stateStore.state.value as TunnelState.Connected).viaProxy, "no se dice que sale por el proxy")
        assertTrue(logger.entries.any { (level, message) -> level == LogLevel.WARN && name in message && "se bloquean" in message })
    }

    @Test
    fun `with the kill switch a name the VPN says does not exist is blocked and never goes through the proxy`() =
        runTest(UnconfinedTestDispatcher()) {
            val fake = connectToUnresolvable(killSwitch, answered = true)

            assertBlockedWithoutProxy()
            assertEquals(1, session.sent.size, "solo la consulta")
            send(buildUdpPacket(app, fake, 50005, 443, ByteArray(100)).also { appsByPort[50005] = netflixApp })
            assertEquals(1, Ipv4Packet.parse(tun.written.last())!!.protocol, "el UDP recibe un ICMP de puerto inalcanzable")
        }

    @Test
    fun `with the kill switch a name the VPN's DNS does not answer is blocked and never goes through the proxy`() =
        runTest(UnconfinedTestDispatcher()) {
            connectToUnresolvable(killSwitch, answered = false)

            assertBlockedWithoutProxy()
        }

    @Test
    fun `a name the VPN's DNS does not answer goes through the proxy as before with the fallback on`() =
        runTest(UnconfinedTestDispatcher()) {
            val fake = connectToUnresolvable(AppSettings(), answered = false)

            assertAnsweredByProxyStack(fake)
            assertEquals(listOf("nada.invalid"), (stateStore.state.value as TunnelState.Connected).viaProxy)
        }

    @Test
    fun `with the fallback on a name without address stays on the proxy until the VPN reconnects`() = runTest(UnconfinedTestDispatcher()) {
        val fake = connectToUnresolvable(AppSettings(), answered = true)
        advanceTimeBy(120.seconds)
        runCurrent()

        send(syn(fake, sourcePort = 50003))

        assertEquals(1, session.sent.size, "no se vuelve a preguntar")
        assertAnsweredByProxyStack(fake)
    }

    @Test
    fun `with the kill switch a name without address is asked again after a minute`() = runTest(UnconfinedTestDispatcher()) {
        val fake = connectToUnresolvable(killSwitch, answered = true)

        advanceTimeBy(58.seconds)
        runCurrent()
        send(syn(fake, sourcePort = 50003))
        assertBlockedWithoutProxy()
        assertEquals(1, session.sent.size, "aún no se vuelve a preguntar")

        advanceTimeBy(3.seconds)
        runCurrent()
        val written = tun.written.size
        send(syn(fake, sourcePort = 50003))
        assertEquals(2, session.sent.size, "se pregunta otra vez al DNS de la VPN")
        assertEquals(written, tun.written.size, "y mientras tanto el SYN se descarta")
    }

    @Test
    fun `with the kill switch a name the DNS did not answer is asked again after ten seconds`() = runTest(UnconfinedTestDispatcher()) {
        val fake = connectToUnresolvable(killSwitch, answered = false)

        advanceTimeBy(8.seconds)
        runCurrent()
        send(syn(fake, sourcePort = 50003))
        assertBlockedWithoutProxy()
        assertEquals(1, session.sent.size)

        advanceTimeBy(3.seconds)
        runCurrent()
        send(syn(fake, sourcePort = 50003))
        assertEquals(2, session.sent.size, "se pregunta otra vez al DNS de la VPN")
        assertTrue(connector.targets.isEmpty())
    }

    @Test
    fun `direct apps are left out of the interface`() = runTest(UnconfinedTestDispatcher()) {
        connect(profile.copy(routing = appRules))

        assertEquals(listOf("cu.uci.correo"), assertNotNull(platformTunnel.config).excludedApps)
    }
}
