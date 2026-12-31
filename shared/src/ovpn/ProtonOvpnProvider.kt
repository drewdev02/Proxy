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

    override suspend fun signOut(session: OvpnSession, route: OvpnRoute) =
        signedIn(session, route, ProtonApi.SESSION, HttpMethod.Delete, read = ProtonApi::signedOut)

    /** Con sesión, el archivo dice además qué usuario usar con ese servidor. */
    override suspend fun download(server: OvpnServer, session: OvpnSession?, route: OvpnRoute) =
        if (session == null) {
            http.fetch(route, { config(server) }) { status, body -> ProtonApi.file(server, status, body) }
        } else {
            signedIn(session, route, ProtonApi.CONFIG, address = { config(server) }) { status, body -> ProtonApi.file(server, status, body) }
        }

    private fun HttpRequestBuilder.config(server: OvpnServer) {
        url(ProtonApi.BASE_URL + ProtonApi.CONFIG)
        ProtonApi.configParameters(server).forEach { (name, value) -> parameter(name, value) }
    }

    private suspend fun <T> signedIn(
        session: OvpnSession?,
        route: OvpnRoute,
        path: String,
        method: HttpMethod = HttpMethod.Get,
        // No `build`: lo taparía el método de HttpRequestBuilder.
        address: HttpRequestBuilder.() -> Unit = { url(ProtonApi.BASE_URL + path) },
        read: (Int, String) -> OvpnFetch<T>,
    ): OvpnFetch<T> {
        val headers = session?.let(ProtonApi::sessionHeaders) ?: return OvpnFetch.InvalidSession("Sin una sesión de Proton que sirva")
        return http.fetch(
            route,
            {
                this.method = method
                address()
                headers.forEach { (name, value) -> header(name, value) }
            },
            read,
        )
    }
}
