package org.uci.proxy.core.windows

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.di.coreModule
import org.uci.proxy.core.di.platformModule
import org.uci.proxy.core.di.tunnelModule
import org.uci.proxy.core.engine.PublicRoutes
import org.uci.proxy.core.engine.TunnelRunner
import org.uci.proxy.core.engine.TunnelStateStore
import org.uci.proxy.core.fakes.fakeEngines
import org.uci.proxy.core.model.CountryExit
import org.uci.proxy.core.model.CountryExitSecrets
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.model.RouteExit
import org.uci.proxy.core.model.RouteRule
import org.uci.proxy.core.model.RoutingRules
import org.uci.proxy.core.model.RuleKind
import org.uci.proxy.core.model.TunnelState
import org.uci.proxy.core.packet.Ipv4Route
import org.uci.proxy.core.platform.ProcessCommandRunner
import org.uci.proxy.core.platform.windows.JnaWintunOpener
import org.uci.proxy.core.platform.windows.ResourceWintunDllLocator
import org.uci.proxy.core.platform.windows.WinNetwork
import org.uci.proxy.core.platform.windows.WinPlatformTunnel
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.vpn.CountryExitStart
import org.uci.proxy.core.vpn.VpnConnectResult
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
/**
 * Las reglas de salida con el túnel de verdad en Windows. Va en su propia clase porque el CI la ejecuta en otro proceso
 * después de [WindowsTunnelE2ETest]: Windows no deja crear el adaptador por segunda vez dentro del mismo proceso
 * (error 52), y en la app cada conexión arranca su propio proceso de motor. Solo corre con [ENABLE] a «1».
 */
class WindowsSplitTunnelE2ETest {
    /**
     * Las reglas de salida con el adaptador real: un dominio por «Otro País» (una VPN de bucle local, ver
     * [LoopbackVpnSession]), otro bloqueado, un rango directo fuera del adaptador y el resto por el proxy NTLM.
     */
    @Test
    fun `exit rules split a real Wintun tunnel between the proxy, the VPN, a block and a direct range`() {
        if (System.getenv(ENABLE) != "1") {
            println("E2E-WINDOWS: omitida (falta $ENABLE=1)")
            return
        }
        val proxyPort = WindowsE2E.proxyPort
        val originPort = WindowsE2E.originPort
        val expectedSha = WindowsE2E.expectedSha
        assertTrue(WindowsE2E.canConnect(proxyPort), "el proxy de pruebas no escucha en 127.0.0.1:$proxyPort")
        assertTrue(WindowsE2E.canConnect(originPort), "el origen de pruebas no escucha en 127.0.0.1:$originPort")

        val overrides = module {
            single<Logger> { WindowsE2E.PrintLogger() }
            single { PublicRoutes(listOf(Ipv4Route.parse("192.0.2.0/24"))) }
        }
        val koin = startKoin { modules(platformModule, coreModule, tunnelModule, overrides) }.koin
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dispatchers = koin.get<AppDispatchers>()
            val stateStore = koin.get<TunnelStateStore>()
            val vpn = LoopbackVpnSession(scope, originPort, koin.get())
            // La VPN de mentira necesita el ámbito de la prueba: su motor se enlaza ya con Koin arrancado.
            koin.loadModules(listOf(module { single { fakeEngines { _, _ -> VpnConnectResult.Connected(vpn) } } }), allowOverride = true)
            val runner = koin.get<TunnelRunner>()
            val tunnel = WinPlatformTunnel(
                network = WinNetwork(ProcessCommandRunner()),
                wintunOpener = JnaWintunOpener(ResourceWintunDllLocator(nativeDirectory())),
                ioDispatcher = dispatchers.background,
                logger = koin.get(),
            )
            val rules = RoutingRules(
                enabled = true,
                defaultExit = RouteExit.PROXY,
                rules = listOf(
                    RouteRule(RuleKind.DOMAIN, "vpn.test", RouteExit.VPN),
                    RouteRule(RuleKind.DOMAIN, "blocked.test", RouteExit.BLOCK),
                    RouteRule(RuleKind.IP, DIRECT_IP, RouteExit.DIRECT),
                ),
            )
            val profile = ProxyProfile("e2e", "E2E", "127.0.0.1", proxyPort, ProxyProtocol.HTTP, "andrey", CountryExit.OpenVpn("bucle.ovpn", "x"), rules)

            val session = scope.launch { runner.run(tunnel, profile, "secreta7", vpn = CountryExitStart(profile.countryExit!!, CountryExitSecrets.OpenVpn("", "y"))) }
            val state = runBlocking {
                withTimeout(90.seconds) { stateStore.state.first { it is TunnelState.Connected || it is TunnelState.Failed } }
            }
            assertEquals(TunnelState.Connected("e2e"), state, "el túnel con reglas no conectó, o sin la VPN")

            // 1. Sin regla: dirección inventada y descarga íntegra por el proxy NTLM.
            val (name, address) = WindowsE2E.resolveOrDiagnose()
            assertTrue(address.hostAddress.startsWith("10."), "$name resolvió a ${address.hostAddress}")
            assertEquals(expectedSha, WindowsE2E.sha256(WindowsE2E.download("http://$name:$originPort/big.bin")), "descarga por el proxy")
            assertEquals(0, vpn.accepted.get(), "lo que no tiene regla no pasa por la VPN")

            // 2. Con regla «Otro País»: el DNS de la VPN da la IP real y la descarga va por la VPN.
            val vpnName = "big${System.nanoTime()}.vpn.test"
            val vpnAddress = InetAddress.getByName(vpnName)
            println("E2E-WINDOWS: $vpnName resolvió a ${vpnAddress.hostAddress} (DNS de la VPN: ${vpn.dnsQueries.get()} consultas)")
            assertEquals(LoopbackVpnSession.SERVER, vpnAddress.hostAddress, "el nombre se resolvió por el DNS de la VPN")
            assertEquals(expectedSha, WindowsE2E.sha256(WindowsE2E.download("http://$vpnName:$originPort/big.bin")), "descarga por la VPN")
            assertTrue(vpn.accepted.get() >= 1, "la descarga entró por la VPN")

            // 3. Bloqueado: la conexión se rechaza al instante.
            val blockedName = "x${System.nanoTime()}.blocked.test"
            val started = System.nanoTime()
            val refused = try {
                Socket().use { it.connect(InetSocketAddress(blockedName, originPort), 10_000) }
                false
            } catch (_: IOException) {
                true
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue(refused, "$blockedName no debería conectar")
            assertTrue(elapsedMs < 5_000, "el bloqueo debería ser inmediato, tardó $elapsedMs ms")

            // 4. El rango directo no va por el adaptador; el resto de 192.0.2.0/24 sí.
            val directInterface = WindowsE2E.routeInterface(DIRECT_IP)
            val tunnelInterface = WindowsE2E.routeInterface(LoopbackVpnSession.SERVER)
            println("E2E-WINDOWS: $DIRECT_IP por «$directInterface», ${LoopbackVpnSession.SERVER} por «$tunnelInterface»")
            assertEquals(WinPlatformTunnel.ADAPTER_NAME, tunnelInterface)
            assertTrue(directInterface != WinPlatformTunnel.ADAPTER_NAME, "$DIRECT_IP no debería ir por el adaptador")

            runBlocking { session.cancelAndJoin() }
            assertFalse(WindowsE2E.adapterExists(), "el adaptador sigue existiendo tras parar el túnel")
            println("E2E-DIAG [adaptadores tras parar]\n" + WindowsE2E.allAdapters())
            println("E2E-WINDOWS: reglas ok")
        } finally {
            scope.cancel()
            stopKoin()
        }
    }

    private fun nativeDirectory(): Path =
        Path.of(System.getenv("ProgramData") ?: "C:\\ProgramData", "ProxyUCI", "native-e2e")

    private companion object {
        const val ENABLE = "PROXYUCI_E2E_WINDOWS"

        // Dentro de 192.0.2.0/24, que es lo único que la prueba mete en el túnel.
        const val DIRECT_IP = "192.0.2.200"
    }
}
