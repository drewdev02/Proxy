package org.uci.proxy.core.di

import kotlinx.coroutines.test.runTest
import org.koin.core.Koin
import org.koin.core.KoinApplication
import org.koin.core.module.Module
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.uci.proxy.core.engine.PublicRoutes
import org.uci.proxy.core.engine.TunnelRunner
import org.uci.proxy.core.fakes.InMemoryKeyValueStore
import org.uci.proxy.core.fakes.InMemorySecretStore
import org.uci.proxy.core.model.CountryEngineKind
import org.uci.proxy.core.packet.Ipv4Route
import org.uci.proxy.core.port.KeyValueStore
import org.uci.proxy.core.port.NameServiceReporter
import org.uci.proxy.core.port.NameServiceStatusRepository
import org.uci.proxy.core.port.OvpnAccount
import org.uci.proxy.core.port.OvpnAccountStore
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.SecretStore
import org.uci.proxy.core.proxy.HttpConnectConnector
import org.uci.proxy.core.proxy.ProxyConnectors
import org.uci.proxy.core.proxy.Socks5Connector
import org.uci.proxy.core.traffic.TrafficStore
import org.uci.proxy.core.vpn.CountryEngineCatalog
import org.uci.proxy.core.vpn.CountryEngines
import org.uci.proxy.core.vpn.EngineCatalog
import org.uci.proxy.core.vpn.OpenVpnEngine
import org.uci.proxy.core.vpn.ProxyDialer
import org.uci.proxy.core.vpn.tailscale.TailscaleBridge
import org.uci.proxy.core.vpn.tailscale.TailscaleEngine
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * El grafo de un proceso que ejecuta el túnel (Android, el motor de escritorio): core y túnel juntos. Cada pieza que
 * comparten se crea una sola vez.
 */
class CoreGraphTest {
    /** Una librería de Tailscale que dice estar, para que el motor se ofrezca; nunca se llama. */
    private object PresentBridge : TailscaleBridge by TailscaleBridge.Unavailable {
        override val isAvailable = true
    }

    private val apps = mutableListOf<KoinApplication>()

    // Koin guarda los singletons dentro de cada `module`, y los módulos son globales: sin cerrar, una prueba vería los
    // objetos que creó la anterior.
    @AfterTest
    fun closeKoin() = apps.forEach { it.close() }

    private fun graph(vararg extra: Module): Koin = koinApplication {
        modules(
            listOf(
                platformModule,
                coreModule,
                tunnelModule,
                module {
                    // Nada de disco ni llavero reales.
                    single<KeyValueStore> { InMemoryKeyValueStore() }
                    single<SecretStore> { InMemorySecretStore() }
                    single<TailscaleBridge> { PresentBridge }
                },
            ) + extra,
        )
    }.also { apps += it }.koin

    @Test
    fun `the catalog and the tunnel share one Tailscale engine`() {
        val koin = graph()
        val engine = koin.get<TailscaleEngine>()

        assertSame(engine, (koin.get<CountryEngineCatalog>() as EngineCatalog).tailscale)
        assertSame(engine, koin.get<CountryEngines>()[CountryEngineKind.TAILSCALE])
        assertEquals(listOf(CountryEngineKind.OPENVPN, CountryEngineKind.TAILSCALE), koin.get<CountryEngineCatalog>().available)
    }

    @Test
    fun `provider accounts do not go to the settings file`() = runTest {
        val cache = InMemoryKeyValueStore()
        val koin = graph(module { single<KeyValueStore>(CACHE_STORE) { cache } })
        val account = OvpnAccount(OvpnCredentials("u", "p", 0), listOf(OvpnServer("1", "NL#1", "NL")), Instant.fromEpochMilliseconds(0))

        assertTrue(koin.get<OvpnAccountStore>().save("vpn", account))

        assertEquals(1, cache.values.size)
        assertTrue((koin.get<KeyValueStore>() as InMemoryKeyValueStore).values.isEmpty())
    }

    @Test
    fun `every country engine dials through the same ProxyDialer`() {
        val koin = graph()
        val dialer = koin.get<ProxyDialer>()

        assertSame(dialer, koin.get<TailscaleEngine>().dialer)
        assertSame(dialer, koin.get<OpenVpnEngine>().dialer)
    }

    @Test
    fun `the proxy connectors are registered once, HTTP before SOCKS5`() {
        val koin = graph()
        val connectors = koin.get<ProxyConnectors>()

        assertEquals(listOf(koin.get<HttpConnectConnector>(), koin.get<Socks5Connector>()), connectors.all)
        assertSame(connectors, koin.get<ProxyConnectors>())
    }

    @Test
    fun `by default the dialer reports name services to this process's repository`() {
        val koin = graph()

        assertSame(koin.get<NameServiceStatusRepository>(), koin.get<ProxyDialer>().reporter)
    }

    @Test
    fun `a replaced reporter (the desktop engine's forwarder) reaches the dialer`() {
        val forwarder = NameServiceReporter { _, _ -> }
        val koin = graph(module { single<NameServiceReporter> { forwarder } })

        assertSame(forwarder, koin.get<ProxyDialer>().reporter)
    }

    @Test
    fun `the tunnel runner publishes to the shared traffic store and routes all public IPv4 by default`() {
        val koin = graph()
        val runner = koin.get<TunnelRunner>()

        assertSame(koin.get<TrafficStore>(), runner.traffic)
        assertEquals(PublicRoutes.All, runner.publicRoutes)
    }

    @Test
    fun `replaced public routes (the desktop engine's --routes) reach the same tunnel runner`() {
        val routes = PublicRoutes(listOf(Ipv4Route.parse("192.0.2.0/24")))
        val koin = graph(module { single { routes } })
        val runner = koin.get<TunnelRunner>()

        assertEquals(routes, runner.publicRoutes)
        assertSame(koin.get<TrafficStore>(), runner.traffic)
    }
}
