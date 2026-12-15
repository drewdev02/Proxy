package org.uci.proxy

import org.koin.core.module.Module
import org.koin.dsl.module
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.engine.PublicRoutes
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.packet.Ipv4Route
import org.uci.proxy.core.platform.ProcessCommandRunner
import org.uci.proxy.core.platform.macos.JnaUtunOpener
import org.uci.proxy.core.platform.macos.MacNetwork
import org.uci.proxy.core.platform.macos.MacPlatformTunnel
import org.uci.proxy.core.platform.windows.JnaWintunOpener
import org.uci.proxy.core.platform.windows.ResourceWintunDllLocator
import org.uci.proxy.core.platform.windows.WinNetwork
import org.uci.proxy.core.platform.windows.WinPlatformTunnel
import org.uci.proxy.core.platform.windows.WindowsProtectedDirectory
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.NameServiceReporter
import org.uci.proxy.core.port.PlatformInfo
import org.uci.proxy.core.port.PlatformKind
import org.uci.proxy.core.port.PlatformTunnel
import org.uci.proxy.core.vpn.tailscale.NativeTailscaleBridge
import org.uci.proxy.core.vpn.tailscale.TailscaleBridge
import org.uci.proxy.core.vpn.tailscale.desktopResourceDir
import org.uci.proxy.core.vpn.tailscale.fromResource
import kotlin.io.path.Path

/**
 * Lo propio del proceso motor, encima de los módulos del túnel: la interfaz de red de cada sistema (utun en macOS,
 * Wintun en Windows), el reenvío de los servicios de nombres a la ventana, las rutas de prueba de `--routes` si las hay
 * y, en Windows, dónde se extrae la librería de Tailscale.
 *
 * @param dnsDomains los dominios cuyo DNS captura el túnel en macOS.
 */
internal fun engineProcessModule(nameForwarder: NameServiceReporter, testRoutes: List<Ipv4Route>?, dnsDomains: List<String>): Module = module {
    single<NameServiceReporter> { nameForwarder }
    if (testRoutes != null) single { PublicRoutes(testRoutes) }
    single<PlatformTunnel> {
        when (val kind = get<PlatformInfo>().kind) {
            PlatformKind.MACOS -> MacPlatformTunnel(
                network = MacNetwork(ProcessCommandRunner()),
                utunOpener = JnaUtunOpener(),
                ioDispatcher = get<AppDispatchers>().background,
                logger = get(),
                dnsDomains = dnsDomains,
            )
            PlatformKind.WINDOWS -> WinPlatformTunnel(
                network = WinNetwork(ProcessCommandRunner()),
                wintunOpener = JnaWintunOpener(ResourceWintunDllLocator(windowsNativeDirectory(), prepareRoot = WindowsProtectedDirectory::prepare)),
                ioDispatcher = get<AppDispatchers>().background,
                logger = get(),
            )
            else -> error("El motor no está disponible en ${kind.displayName}")
        }
    }
    single<TailscaleBridge> {
        val (dir, file) = NativeTailscaleBridge.desktopResourceDir() ?: return@single TailscaleBridge.Unavailable
        when (get<PlatformInfo>().kind) {
            // El motor corre con privilegios: en Windows la librería se extrae, como wintun.dll, bajo ProgramData y no en
            // la carpeta temporal del usuario.
            PlatformKind.WINDOWS ->
                NativeTailscaleBridge.fromResource(dir, file, root = windowsNativeDirectory(), prepareRoot = WindowsProtectedDirectory::prepare)
            // En macOS, como en la ventana (platformModule).
            else -> NativeTailscaleBridge.fromResource(dir, file, onLoadError = { get<Logger>().log(LogLevel.WARN, "Tailscale", it) })
        }
    }
}

/**
 * Carpeta donde el motor elevado extrae `wintun.dll`. Está bajo `ProgramData` y no bajo el perfil del
 * usuario: el motor carga esa DLL con privilegios de Administrador, así que no debe salir de un
 * lugar donde un proceso sin privilegios pueda sustituirla. Antes de usarla se protege con
 * [WindowsProtectedDirectory]: un usuario normal puede crear carpetas en `ProgramData`.
 */
private fun windowsNativeDirectory() =
    Path(System.getenv("ProgramData") ?: "C:\\ProgramData").resolve("ProxyUCI").resolve("native")
