package org.uci.proxy.ovpn

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.request
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.model.NetFailure
import org.uci.proxy.core.net.classifyNetworkError
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.vpn.ExitContext
import org.uci.proxy.core.vpn.LocalProxyGateway
import org.uci.proxy.core.vpn.ProxyDialResult

/** Un proxy HTTP en 127.0.0.1 que pide `Proxy-Authorization: Bearer <token>`. */
internal class LocalProxy(val port: Int, val token: String) {
    val authorization: String get() = "Bearer $token"
}

/**
 * Un cliente HTTP con el motor de la plataforma y [ovpnDefaults]; con [proxy], todo sale por él. Si la plataforma no sabe
 * hacerlo, falla: nunca sale por otro lado sin decirlo.
 */
internal expect fun ovpnHttpClient(proxy: LocalProxy?): HttpClient

/**
 * Lo común a los clientes HTTP de los proveedores: por qué ruta salen y qué significa cada fallo de red. Cada petición usa
 * un cliente nuevo, sin cookies ni caché. [client] solo cambia en las pruebas.
 */
class OvpnHttp internal constructor(
    private val gateway: LocalProxyGateway,
    private val dispatchers: AppDispatchers,
    private val client: (LocalProxy?) -> HttpClient,
) {
    constructor(gateway: LocalProxyGateway, dispatchers: AppDispatchers) : this(gateway, dispatchers, ::ovpnHttpClient)

    /** Hace la petición [build] por [route] y lee con [read] el código y el cuerpo de la respuesta, sean cuales sean. */
    internal suspend fun <T> fetch(
        route: OvpnRoute,
        build: HttpRequestBuilder.() -> Unit,
        read: (status: Int, body: String) -> OvpnFetch<T>,
    ): OvpnFetch<T> = withContext(dispatchers.background) {
        when (route) {
            OvpnRoute.Direct -> send(null, build, read)
            is OvpnRoute.Profile -> guarded {
                gateway.use(ExitContext(route.proxy, route.password, route.settings), TAG) { local ->
                    val result = send(LocalProxy(local.port, local.token), build, read)
                    // El cliente HTTP solo sabe que no se abrió el túnel; el proxy local sabe por qué.
                    if (result !is OvpnFetch.Unreachable) return@use result
                    when (local.worstFailure) {
                        ProxyDialResult.Reason.PROXY_AUTH -> OvpnFetch.ProxyAuthFailed(result.message)
                        ProxyDialResult.Reason.REFUSED -> OvpnFetch.BlockedByProxy(result.message)
                        ProxyDialResult.Reason.UNREACHABLE, null -> result
                    }
                }
            }
        }
    }

    private suspend fun <T> send(
        proxy: LocalProxy?,
        build: HttpRequestBuilder.() -> Unit,
        read: (Int, String) -> OvpnFetch<T>,
    ): OvpnFetch<T> = guarded {
        val (status, body) = client(proxy).use { http ->
            val response = http.request(build)
            response.status.value to response.bodyAsText()
        }
        read(status, body)
    }

    private suspend fun <T> guarded(block: suspend () -> OvpnFetch<T>): OvpnFetch<T> = try {
        block()
    } catch (e: CancellationException) {
        // El tiempo agotado de Ktor llega así en algunas plataformas: solo es una cancelación si se canceló quien llama.
        currentCoroutineContext().ensureActive()
        OvpnFetch.Unreachable(NetFailure.TIMEOUT, e.message.orEmpty())
    } catch (e: Exception) {
        OvpnFetch.Unreachable(classifyNetworkError(e), e.message ?: e::class.simpleName.orEmpty())
    }

    private companion object {
        const val TAG = "Proveedores"
    }
}

/** Lo común a todos los motores. */
internal fun HttpClientConfig<*>.ovpnDefaults() {
    install(HttpTimeout) {
        // El listado de servidores pesa varios megas, y por el proxy de la UCI va despacio.
        requestTimeoutMillis = 60_000
        connectTimeoutMillis = 25_000
        socketTimeoutMillis = 30_000
    }
    expectSuccess = false
    // Una redirección podría llevar la cookie de la sesión a otro servidor: ninguna se sigue.
    followRedirects = false
}
