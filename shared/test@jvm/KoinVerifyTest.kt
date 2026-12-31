package org.uci.proxy

import kotlinx.coroutines.CoroutineDispatcher
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.verify.definition
import org.koin.test.verify.injectedParameters
import org.koin.test.verify.verify
import org.uci.proxy.core.di.coreModule
import org.uci.proxy.core.di.platformModule
import org.uci.proxy.core.di.tunnelModule
import org.uci.proxy.core.engine.PublicRoutes
import org.uci.proxy.core.ovpn.OvpnProviders
import org.uci.proxy.core.proxy.ConnectingProxyTester
import org.uci.proxy.core.proxy.HttpConnectConnector
import org.uci.proxy.core.proxy.ProxyConnectors
import org.uci.proxy.core.proxy.ProxyTarget
import org.uci.proxy.core.vpn.CountryEngines
import org.uci.proxy.core.vpn.OpenVpnClient
import org.uci.proxy.core.vpn.OpenVpnEngine
import org.uci.proxy.di.appModules
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.TimeSource

/** Comprobación estática del grafo: detecta constructores con dependencias sin enlazar. */
class KoinVerifyTest {
    @Test
    fun `app modules have no missing definitions`() = verify(appModules)

    /** Lo que arranca el proceso del túnel: la app de Android, y en escritorio el proceso `--engine` (sin su módulo propio). */
    @Test
    fun `tunnel processes have no missing definitions`() {
        verify(appModules + tunnelModule)
        verify(listOf(platformModule, coreModule, tunnelModule))
    }

    @OptIn(KoinExperimentalAPI::class)
    private fun verify(modules: List<Module>) {
        module { includes(modules) }.verify(
            // Parámetros que los módulos pasan a mano al construir, no tipos que Koin deba resolver.
            extraTypes = listOf(CoroutineDispatcher::class, Function1::class, Duration::class, Int::class, TimeSource::class),
            injections = injectedParameters(
                definition<HttpConnectConnector>(List::class),
                definition<ConnectingProxyTester>(ProxyTarget::class, Duration::class),
                definition<ProxyConnectors>(List::class),
                definition<OpenVpnEngine>(OpenVpnClient::class),
                definition<CountryEngines>(List::class),
                definition<PublicRoutes>(List::class),
                definition<OvpnProviders>(List::class),
            ),
        )
    }
}
