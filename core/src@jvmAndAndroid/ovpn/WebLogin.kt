package org.uci.proxy.core.ovpn

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.OvpnAccess
import org.uci.proxy.core.port.OvpnLoginResult
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnSession
import org.uci.proxy.core.vpn.ExitContext
import org.uci.proxy.core.vpn.LocalProxyGateway
import org.uci.proxy.core.vpn.ProxyDialResult
import org.uci.proxy.core.vpn.tailscale.LocalConnectProxy
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** El navegador de un inicio de sesión, tal como lo ve [WebLogin]. Sirve para uno solo. */
interface LoginBrowser {
    /** Si sabe salir por un proxy propio; los WebView antiguos no. */
    val canUseProxy: Boolean

    /** Cambia con cada página cargada y cada cambio de ruta dentro de ella. */
    val page: StateFlow<Int>

    /** Borra todo lo que guarda de cualquier web. */
    suspend fun clear()

    /** Al volver, todo lo que cargue sale por [proxy]. */
    suspend fun useProxy(proxy: LocalConnectProxy)

    suspend fun stopUsingProxy()

    /** Muestra la pantalla y empieza a cargar [url]. */
    suspend fun open(url: String)

    /** Quita la pantalla y destruye la web; también si no llegó a abrirse. */
    suspend fun close()

    /** Espera a que la persona cierre la pantalla o a que la web no se pueda mostrar. */
    suspend fun awaitEnd(): OvpnLoginResult

    /** La cabecera `Cookie` que mandaría a [url], incluidas las `httpOnly`. */
    suspend fun cookies(url: String): String?
}

/**
 * Un inicio de sesión en la web de un proveedor, sin nada de Android: abre la ruta, decide cuándo preguntar si las cookies
 * ya son una sesión y lo limpia todo al acabar, acabe como acabe.
 */
class WebLogin(private val gateway: LocalProxyGateway, private val browser: LoginBrowser, private val logger: Logger) {
    suspend fun run(
        access: OvpnAccess.BrowserLogin,
        route: OvpnRoute,
        accept: suspend (OvpnSession) -> Boolean,
    ): OvpnLoginResult = try {
        when {
            !isHttps(access.loginUrl) || !isHttps(access.cookiesUrl) -> OvpnLoginResult.Failed("La web del proveedor no es https")
            route is OvpnRoute.Profile -> browseThrough(route, access, accept)
            else -> browse(access, accept)
        }
    } catch (e: CancellationException) {
        // Solo es una cancelación si se canceló quien llama; un plazo agotado de dentro es un fallo.
        currentCoroutineContext().ensureActive()
        failure(e)
    } catch (e: Exception) {
        failure(e)
    }

    private suspend fun browseThrough(
        route: OvpnRoute.Profile,
        access: OvpnAccess.BrowserLogin,
        accept: suspend (OvpnSession) -> Boolean,
    ): OvpnLoginResult {
        if (!browser.canUseProxy) return OvpnLoginResult.Failed("El WebView no sabe salir por el proxy del perfil")
        return gateway.use(ExitContext(route.proxy, route.password, route.settings), TAG) { local ->
            try {
                browser.useProxy(local)
                val result = browse(access, accept)
                if (result is OvpnLoginResult.Failed) OvpnLoginResult.Failed(result.message + reason(local.worstFailure)) else result
            } finally {
                // La web ya está destruida: nada suyo puede salir sin proxy.
                always("quitar el proxy del WebView") { browser.stopUsingProxy() }
            }
        }
    }

    private suspend fun browse(access: OvpnAccess.BrowserLogin, accept: suspend (OvpnSession) -> Boolean): OvpnLoginResult = try {
        // Por si el proceso murió a mitad del anterior.
        browser.clear()
        browser.open(access.loginUrl)
        coroutineScope {
            val signedIn = async { awaitSession(access.cookiesUrl, accept) }
            val ended = async { browser.awaitEnd() }
            try {
                select {
                    signedIn.onAwait { OvpnLoginResult.SignedIn(it) }
                    ended.onAwait { it }
                }
            } finally {
                coroutineContext.cancelChildren()
            }
        }
    } finally {
        always("cerrar la web") { browser.close() }
        always("borrar los datos de la web") { browser.clear() }
    }

    /**
     * Pregunta a [accept] por las cookies de [url] hasta que valgan. Las mismas cookies pueden pasar a valer al completar el
     * segundo factor, así que se repite la pregunta con cada página nueva y, si no hay cambios, unas pocas veces más cada
     * vez más separadas. Siempre de una en una y con un hueco entre ellas, mayor si ya van muchas: el servicio puede limitarlas.
     */
    private suspend fun awaitSession(url: String, accept: suspend (OvpnSession) -> Boolean): OvpnSession {
        var asked = 0
        while (true) {
            val seen = Seen(browser.page.value, parseCookieHeader(browser.cookies(url)))
            if (seen.cookies.isEmpty()) {
                awaitChange(url, seen, limit = null)
                continue
            }
            for (wait in RETRY_WAITS + null) {
                val session = OvpnSession(seen.cookies)
                if (isAccepted(session, accept)) return session
                asked++
                delay(if (asked < MANY) MIN_GAP else LONG_GAP)
                if (awaitChange(url, seen, wait)) break
            }
        }
    }

    /** Un fallo al preguntar no termina el inicio: en segundo plano, con la app del segundo factor abierta, puede no haber red. */
    private suspend fun isAccepted(session: OvpnSession, accept: suspend (OvpnSession) -> Boolean): Boolean = try {
        accept(session)
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive()
        false
    } catch (e: Exception) {
        logger.log(LogLevel.WARN, TAG, "No se pudo comprobar la sesión: ${e::class.simpleName}")
        false
    }

    /** Espera a que cambien la página o las cookies respecto a [seen]. False si pasó [limit] sin cambios. */
    private suspend fun awaitChange(url: String, seen: Seen, limit: Duration?): Boolean {
        // El WebView no avisa de los cambios de cookies; leerlas es barato.
        suspend fun poll() {
            while (browser.page.value == seen.page && parseCookieHeader(browser.cookies(url)) == seen.cookies) delay(POLL)
        }
        if (limit == null) {
            poll()
            return true
        }
        return withTimeoutOrNull(limit) { poll() } != null
    }

    /** Un paso del final, que se da también al cancelar y no impide los siguientes ni cambia el resultado. */
    private suspend fun always(what: String, step: suspend () -> Unit) = withContext(NonCancellable) {
        try {
            step()
        } catch (e: Exception) {
            logger.log(LogLevel.WARN, TAG, "No se pudo $what: ${e::class.simpleName}")
        }
    }

    // Solo la clase: el mensaje de una excepción ajena podría citar una dirección o una cookie.
    private fun failure(e: Exception) = OvpnLoginResult.Failed("No se pudo mostrar la web: ${e::class.simpleName}")

    private fun reason(worst: ProxyDialResult.Reason?) = when (worst) {
        ProxyDialResult.Reason.PROXY_AUTH -> " (el proxy del perfil rechazó sus credenciales)"
        ProxyDialResult.Reason.REFUSED -> " (el proxy del perfil no deja llegar)"
        ProxyDialResult.Reason.UNREACHABLE -> " (no se llegó por el proxy del perfil)"
        null -> ""
    }

    private fun isHttps(url: String) = url.startsWith("https://")

    // Clase normal: su toString no enseña las cookies.
    private class Seen(val page: Int, val cookies: Map<String, String>)

    private companion object {
        const val TAG = "Proveedores"
        val POLL = 1.seconds
        val MIN_GAP = 3.seconds

        /** Lo que se espera a un cambio, tras el hueco, antes de cada repetición. Agotadas, solo pregunta si algo cambia. */
        val RETRY_WAITS = listOf(5.seconds, 15.seconds, 30.seconds)

        /** A partir de cuántas preguntas se separan más. */
        const val MANY = 20
        val LONG_GAP = 30.seconds
    }
}

/**
 * Las cookies de una cabecera `Cookie` (`a=1; b=2`), por nombre. Si un nombre se repite vale la primera, que es la de la
 * ruta más concreta.
 */
fun parseCookieHeader(header: String?): Map<String, String> = buildMap {
    header.orEmpty().split(';').forEach { pair ->
        val name = pair.substringBefore('=', missingDelimiterValue = "").trim()
        if (name.isNotEmpty() && name !in this) put(name, pair.substringAfter('=').trim())
    }
}
