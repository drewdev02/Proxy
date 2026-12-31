package org.uci.proxy.ovpn

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.ovpn.WebLogin
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.OvpnAccess
import org.uci.proxy.core.port.OvpnLogin
import org.uci.proxy.core.port.OvpnLoginResult
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnSession
import org.uci.proxy.core.vpn.LocalProxyGateway
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Inicia sesión en la web de un proveedor dentro de un WebView. Cuándo termina lo decide [WebLogin]; la web es de
 * [WebViewLoginBrowser] y no de [OvpnLoginActivity], que solo la enseña: así recrear la pantalla no pierde nada.
 *
 * @param main el hilo principal, el único que puede tocar un WebView.
 */
class AndroidOvpnLogin(
    private val context: Context,
    private val gateway: LocalProxyGateway,
    private val logger: Logger,
    private val dispatchers: AppDispatchers,
    private val main: CoroutineDispatcher,
) : OvpnLogin {
    private val active = AtomicReference<WebViewLoginBrowser?>()

    override val available: Boolean get() = context.packageManager.hasSystemFeature(PackageManager.FEATURE_WEBVIEW)

    override suspend fun signIn(
        access: OvpnAccess.BrowserLogin,
        route: OvpnRoute,
        accept: suspend (OvpnSession) -> Boolean,
    ): OvpnLoginResult {
        if (!available) return OvpnLoginResult.Failed("Este equipo no tiene WebView")
        val browser = WebViewLoginBrowser(context, access.loginUrl, main, dispatchers.background)
        if (!active.compareAndSet(null, browser)) return OvpnLoginResult.Failed("Ya hay un inicio de sesión abierto")
        // El proxy local no puede correr en el hilo principal, pero `accept` es de quien llama y se queda en el suyo.
        val caller = currentCoroutineContext()[ContinuationInterceptor] ?: EmptyCoroutineContext
        try {
            return withContext(dispatchers.background) {
                WebLogin(gateway, browser, logger).run(access, route) { session -> withContext(caller) { accept(session) } }
            }
        } finally {
            active.set(null)
        }
    }

    /** El inicio de sesión en curso [id], o null si ya terminó o el proceso es otro. */
    internal fun browser(id: String?): WebViewLoginBrowser? = active.get()?.takeIf { it.id == id }
}
