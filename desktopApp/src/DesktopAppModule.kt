package org.uci.proxy

import org.jetbrains.compose.resources.getString
import org.koin.core.module.dsl.onClose
import org.koin.core.module.dsl.withOptions
import org.koin.dsl.bind
import org.koin.dsl.binds
import org.koin.dsl.module
import org.uci.proxy.core.ovpn.DesktopOvpnLogin
import org.uci.proxy.core.port.NameServiceStatusRepository
import org.uci.proxy.core.port.OvpnLogin
import org.uci.proxy.core.port.PlatformInfo
import org.uci.proxy.core.port.PlatformKind
import org.uci.proxy.core.port.QuotaNotifier
import org.uci.proxy.core.port.TunnelControl
import org.uci.proxy.core.port.TunnelMonitor
import org.uci.proxy.desktop.DesktopTunnelController
import org.uci.proxy.desktop.EngineLauncher
import org.uci.proxy.desktop.MacElevatedEngineLauncher
import org.uci.proxy.desktop.WindowsElevatedEngineLauncher
import org.uci.proxy.resources.Res
import org.uci.proxy.resources.connection_admin_prompt

/** Clase principal del programa: el motor es este mismo programa relanzado con privilegios. */
internal const val MAIN_CLASS = "org.uci.proxy.MainKt"

/**
 * Lo que solo puede enlazarse aquí porque depende de cómo se lanza la app de escritorio.
 * En macOS y Windows sustituye el túnel "no disponible" por el que arranca el motor con privilegios.
 */
fun desktopAppModule(platformInfo: PlatformInfo) = module {
    // Las notificaciones del sistema (TrayIcon.kt): también las alertas de la cuota, que en el resto solo salían en la app.
    single { DesktopNotices() } bind QuotaNotifier::class
    single<OvpnLogin> { DesktopOvpnLogin(platformInfo.kind, get(), get(), get()) }
    val launcher: EngineLauncher? = when (platformInfo.kind) {
        // Los recursos leen el idioma de Locale.getDefault(), que la app cambia al elegir otro en Ajustes.
        PlatformKind.MACOS -> MacElevatedEngineLauncher.forCurrentProcess(MAIN_CLASS) { getString(Res.string.connection_admin_prompt) }
        PlatformKind.WINDOWS -> WindowsElevatedEngineLauncher.forCurrentProcess(MAIN_CLASS)
        else -> null
    }
    if (launcher != null) {
        single {
            DesktopTunnelController(
                profiles = get(),
                launcher = launcher,
                randomBytes = get(),
                dispatchers = get(),
                logger = get(),
                logBuffer = get(),
                settings = get(),
                nameStatus = get<NameServiceStatusRepository>(),
                stateDirectories = get(),
                traffic = get(),
            )
        } withOptions { onClose { it?.close() } } binds arrayOf(TunnelControl::class, TunnelMonitor::class)
    }
}
