package org.uci.proxy.ovpn

import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.url
import io.ktor.http.HttpMethod
import org.uci.proxy.core.ovpn.ProtonApi
import org.uci.proxy.core.port.OvpnAccess
import org.uci.proxy.core.port.OvpnCatalog
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnProvider
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.OvpnSession

/** Proton VPN, con la misma API que usa su página web ([ProtonApi]). */
class ProtonOvpnProvider(private val http: OvpnHttp) :
    OvpnProvider,
    OvpnCatalog {
    override val id = "proton"
    override val name = "Proton VPN"
    override val access = OvpnAccess.BrowserLogin(ProtonApi.LOGIN_URL, cookiesUrl = ProtonApi.BASE_URL, catalog = this)

    override suspend fun servers(session: OvpnSession?, route: OvpnRoute) =
        signedIn(session, route, ProtonApi.SERVERS, read = ProtonApi::servers)

    override suspend fun credentials(session: OvpnSession?, route: OvpnRoute) =
        signedIn(session, route, ProtonApi.ACCOUNT, read = ProtonApi::credentials)

    /**
     * Cierra todas las sesiones, también la que Proton da antes de iniciarla. Que una ya no valga no es un fallo si se
     * cerró otra; cualquier otro fallo se devuelve, después de intentarlas todas.
     */
    override suspend fun signOut(session: OvpnSession, route: OvpnRoute): OvpnFetch<Unit> {
        val results = ProtonApi.sessionHeaders(session).map { headers ->
            http.fetch(
                route,
                {
                    method = HttpMethod.Delete
                    url(ProtonApi.BASE_URL + ProtonApi.SESSION)
                    session(headers)
                },
                ProtonApi::signedOut,
            )
        }
        return results.firstOrNull { it is OvpnFetch.Failure && it !is OvpnFetch.InvalidSession }
            ?: results.firstOrNull { it is OvpnFetch.Success }
            ?: results.firstOrNull()
            ?: NO_SESSION
    }

    /**
     * Con sesión, el archivo dice además qué usuario usar con ese servidor. Proton lo da también a una sesión sin iniciar,
     * pero sin ese usuario: si falta, se prueba con las demás.
     */
    override suspend fun download(server: OvpnServer, session: OvpnSession?, route: OvpnRoute) =
        if (session == null) {
            http.fetch(route, { config(server) }) { status, body -> ProtonApi.file(server, status, body) }
        } else {
            signedIn(session, route, ProtonApi.CONFIG, address = { config(server) }, complete = { it.username != null }) { status, body -> ProtonApi.file(server, status, body) }
        }

    private fun HttpRequestBuilder.config(server: OvpnServer) {
        url(ProtonApi.BASE_URL + ProtonApi.CONFIG)
        ProtonApi.configParameters(server).forEach { (name, value) -> parameter(name, value) }
    }

    private fun HttpRequestBuilder.session(headers: Map<String, String>) = headers.forEach { (name, value) -> header(name, value) }

    /**
     * Pide [path] con cada sesión que traiga [session], de una en una, hasta la primera que valga. Solo se pasa a la
     * siguiente si Proton rechazó la sesión, o si lo que dio no está [complete]; cualquier otro fallo se devuelve tal cual.
     */
    private suspend fun <T> signedIn(
        session: OvpnSession?,
        route: OvpnRoute,
        path: String,
        // No `build`: lo taparía el método de HttpRequestBuilder.
        address: HttpRequestBuilder.() -> Unit = { url(ProtonApi.BASE_URL + path) },
        complete: (T) -> Boolean = { true },
        read: (Int, String) -> OvpnFetch<T>,
    ): OvpnFetch<T> {
        var incomplete: OvpnFetch<T>? = null
        var rejected: OvpnFetch<T> = NO_SESSION
        for (headers in session?.let(ProtonApi::sessionHeaders).orEmpty().take(MAX_SESSIONS)) {
            val result = http.fetch(
                route,
                {
                    address()
                    session(headers)
                },
                read,
            )
            when {
                result is OvpnFetch.InvalidSession -> rejected = result
                result is OvpnFetch.Success && !complete(result.value) -> incomplete = incomplete ?: result
                // Con un resultado incompleto en la mano, un fallo posterior no lo estropea.
                else -> return if (result is OvpnFetch.Success) result else incomplete ?: result
            }
        }
        return incomplete ?: rejected
    }

    private companion object {
        /** Cuántas sesiones se prueban como mucho: lo normal son una o dos, y Proton limita las peticiones. */
        const val MAX_SESSIONS = 4
        val NO_SESSION = OvpnFetch.InvalidSession("Sin una sesión de Proton que sirva")
    }
}
