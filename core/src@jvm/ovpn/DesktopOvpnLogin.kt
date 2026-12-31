package org.uci.proxy.core.ovpn

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.OvpnAccess
import org.uci.proxy.core.port.OvpnLogin
import org.uci.proxy.core.port.OvpnLoginResult
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnSession
import org.uci.proxy.core.port.PlatformKind
import org.uci.proxy.core.vpn.LocalProxyGateway
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Inicia sesión en la web de un proveedor con el Chrome, Edge o Chromium que la persona ya tenga ([DesktopLoginBrowser]).
 * Cuándo termina lo decide [WebLogin].
 */
class DesktopOvpnLogin internal constructor(
    private val gateway: LocalProxyGateway,
    private val logger: Logger,
    private val dispatchers: AppDispatchers,
    private val findBrowser: () -> String?,
    private val browser: (executable: String) -> LoginBrowser,
) : OvpnLogin {
    private constructor(
        platform: PlatformKind,
        gateway: LocalProxyGateway,
        logger: Logger,
        dispatchers: AppDispatchers,
        profiles: LoginProfileDirs,
    ) : this(gateway, logger, dispatchers, { findLoginBrowser(platform) }, { DesktopLoginBrowser(it, profiles, dispatchers.background) })

    constructor(platform: PlatformKind, gateway: LocalProxyGateway, logger: Logger, dispatchers: AppDispatchers) :
        this(platform, gateway, logger, dispatchers, LoginProfileDirs())

    private val busy = AtomicBoolean()

    // Se mira cada vez: se puede instalar un navegador con la app abierta.
    override val available: Boolean get() = findBrowser() != null

    override suspend fun signIn(
        access: OvpnAccess.BrowserLogin,
        route: OvpnRoute,
        accept: suspend (OvpnSession) -> Boolean,
    ): OvpnLoginResult {
        val executable = findBrowser() ?: return OvpnLoginResult.Failed("No hay ningún navegador compatible")
        if (!busy.compareAndSet(false, true)) return OvpnLoginResult.Failed("Ya hay un inicio de sesión abierto")
        // `accept` es de quien llama y se queda en su contexto.
        val caller = currentCoroutineContext()[ContinuationInterceptor] ?: EmptyCoroutineContext
        try {
            return withContext(dispatchers.background) {
                WebLogin(gateway, browser(executable), logger).run(access, route) { session -> withContext(caller) { accept(session) } }
            }
        } finally {
            busy.set(false)
        }
    }
}
