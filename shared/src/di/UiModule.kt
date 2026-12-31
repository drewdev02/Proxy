package org.uci.proxy.di

import org.koin.core.module.dsl.factoryOf
import org.koin.core.module.dsl.singleOf
import org.koin.core.module.dsl.viewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.bind
import org.koin.dsl.module
import org.uci.proxy.common.SystemSettings
import org.uci.proxy.connection.ConnectionViewModel
import org.uci.proxy.connection.TunnelShortcuts
import org.uci.proxy.core.data.StoredQuotaStore
import org.uci.proxy.core.ovpn.OvpnProviders
import org.uci.proxy.core.port.OvpnLogin
import org.uci.proxy.core.port.QuotaNotifier
import org.uci.proxy.core.port.QuotaStore
import org.uci.proxy.core.port.UciQuotaService
import org.uci.proxy.core.quota.QuotaMonitor
import org.uci.proxy.core.quota.QuotaTracker
import org.uci.proxy.i18n.AppLanguageSetting
import org.uci.proxy.i18n.StoredLanguageSetting
import org.uci.proxy.logs.LogsViewModel
import org.uci.proxy.navigation.SidebarSettings
import org.uci.proxy.ovpn.OvpnHttp
import org.uci.proxy.ovpn.ProtonOvpnProvider
import org.uci.proxy.profile.OvpnImporter
import org.uci.proxy.profile.ProfileEditorViewModel
import org.uci.proxy.profile.ProfileListViewModel
import org.uci.proxy.quota.HttpUciQuotaService
import org.uci.proxy.settings.SettingsViewModel
import org.uci.proxy.usage.UsageViewModel
import kotlin.time.TimeSource

val uiModule = module {
    // El idioma lo guarda la app; Android 13 o superior lo sustituye por el del sistema.
    single { StoredLanguageSetting(get()) }
    single<AppLanguageSetting> { get<StoredLanguageSetting>() }
    // Android lo sustituye: es la única plataforma donde se puede llevar a sus ajustes.
    single<SystemSettings> { SystemSettings.None }
    // La cuota de la UCI: se consulta en este proceso. Android sustituye el aviso por una notificación.
    single<QuotaStore> { StoredQuotaStore(get()) }
    single<UciQuotaService> { HttpUciQuotaService() }
    single<QuotaNotifier> { QuotaNotifier.None }
    single {
        QuotaMonitor(
            profiles = get(),
            activeProfile = get(),
            tunnel = get(),
            control = get(),
            settings = get(),
            service = get(),
            store = get(),
            notifier = get(),
            clock = get(),
            dispatchers = get(),
            logger = get(),
        )
    } bind QuotaTracker::class
    // Los servicios de los que se puede obtener un .ovpn. Añadir uno es una clase y su línea aquí.
    single { OvpnHttp(get(), get()) }
    singleOf(::ProtonOvpnProvider)
    single { OvpnProviders(listOf(get<ProtonOvpnProvider>())) }
    // Cada plataforma que sabe mostrar la web de un servicio lo sustituye.
    single<OvpnLogin> { OvpnLogin.None }
    // Uno por editor: recuerda las credenciales mientras está abierto.
    factoryOf(::OvpnImporter)
    // Cómo dejó la persona la barra lateral del escritorio (completa, en iconos u oculta, y su ancho).
    single { SidebarSettings(get()) }
    // Conectar y desconectar desde el menú de la app en el escritorio.
    single { TunnelShortcuts(get(), get(), get(), get(), get()) }
    viewModelOf(::ProfileListViewModel)
    viewModel {
        ProfileEditorViewModel(
            repository = get(),
            validator = get(),
            idGenerator = get(),
            proxyTester = get(),
            localNetworkPermission = get(),
            logger = get(),
            catalog = get(),
            settings = get(),
            ovpnImporter = get(),
        )
    }
    viewModelOf(::LogsViewModel)
    viewModelOf(::SettingsViewModel)
    viewModel { UsageViewModel(get(), get(), get(), get()) }
    // El reloj va a mano: iOS no carga el módulo del túnel, que es donde está el TimeSource.
    viewModel { ConnectionViewModel(get(), get(), get(), get(), get(), get(), get(), TimeSource.Monotonic, get(), get()) }
}
