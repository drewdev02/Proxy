package org.uci.proxy.di

import kotlinx.coroutines.Dispatchers
import org.koin.dsl.bind
import org.koin.dsl.module
import org.uci.proxy.common.SystemSettings
import org.uci.proxy.core.platform.AndroidTunnelController
import org.uci.proxy.core.port.OvpnLogin
import org.uci.proxy.core.port.QuotaNotifier
import org.uci.proxy.core.port.TunnelControl
import org.uci.proxy.i18n.AndroidLanguageSetting
import org.uci.proxy.i18n.AppLanguageSetting
import org.uci.proxy.ovpn.AndroidOvpnLogin
import org.uci.proxy.quota.AndroidQuotaNotifier
import org.uci.proxy.settings.AndroidSystemSettings
import org.uci.proxy.vpn.ProxyVpnService

/** Lo que solo puede enlazarse aquí porque nombra clases de la app, como el servicio de VPN. */
val androidAppModule = module {
    single<TunnelControl> {
        AndroidTunnelController(
            context = get(),
            serviceClass = ProxyVpnService::class.java,
            localNetworkPermission = get(),
            vpnConsent = get(),
            stateStore = get(),
        )
    }
    single<QuotaNotifier> { AndroidQuotaNotifier(get()) }
    single<AppLanguageSetting> { AndroidLanguageSetting(get(), get()) }
    // También con su clase: la pantalla del inicio de sesión busca en él el que está en curso.
    single { AndroidOvpnLogin(get(), get(), get(), get(), main = Dispatchers.Main.immediate) } bind OvpnLogin::class
    single<SystemSettings> { AndroidSystemSettings(get()) }
}
