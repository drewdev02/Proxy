package org.uci.proxy.ovpn

import io.ktor.client.request.parameter
import io.ktor.client.request.url
import kotlinx.coroutines.runBlocking
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.uci.proxy.core.fakes.ConsoleLogger
import org.uci.proxy.core.fakes.InMemoryKeyValueStore
import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.ovpn.ProtonApi
import org.uci.proxy.core.port.KeyValueStore
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.di.appModules
import kotlin.test.Test
import kotlin.test.assertIs

/**
 * Una descarga anónima y real de Proton a través de un proxy con NTLM:
 *
 *     python3 tools/test_proxy.py --auth ntlm --upstream
 *     PROXYUCI_PROTON_PROXY=127.0.0.1:3128 PROXYUCI_PROTON_USER=andrey PROXYUCI_PROTON_PASSWORD=secreta7 ./kotlin test -m shared -p jvm
 *
 * Sin esas variables (el CI) no hace nada.
 */
class ProtonLiveTest {
    @Test
    fun `the real service gives a file without a session through the proxy`() {
        val (host, port) = (System.getenv("PROXYUCI_PROTON_PROXY") ?: return).split(':')
        val profile = ProxyProfile("p1", "Pruebas", host, port.toInt(), ProxyProtocol.HTTP, System.getenv("PROXYUCI_PROTON_USER").orEmpty())
        val route = OvpnRoute.Profile(profile, System.getenv("PROXYUCI_PROTON_PASSWORD").orEmpty(), AppSettings())
        val overrides = module {
            single<Logger> { ConsoleLogger() }
            single<KeyValueStore> { InMemoryKeyValueStore() }
        }
        val koin = koinApplication { modules(appModules + overrides) }.koin

        // Sin LogicalID, que solo se conoce con sesión: Proton elige un servidor gratuito del país.
        val result = runBlocking {
            koin.get<OvpnHttp>().fetch(
                route,
                {
                    url(ProtonApi.BASE_URL + ProtonApi.CONFIG)
                    parameter("Country", "US")
                    parameter("Platform", "Linux")
                    parameter("Protocol", "tcp")
                },
                { status, body -> ProtonApi.file(OvpnServer("", "US", "US"), status, body) },
            )
        }

        println("Proton: $result")
        assertIs<OvpnFetch.Success<*>>(result)
    }
}
