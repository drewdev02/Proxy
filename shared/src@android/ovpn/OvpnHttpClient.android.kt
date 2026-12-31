package org.uci.proxy.ovpn

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.http.HttpHeaders
import java.net.InetSocketAddress
import java.net.Proxy

internal actual fun ovpnHttpClient(proxy: LocalProxy?): HttpClient = HttpClient(OkHttp) {
    ovpnDefaults()
    if (proxy != null) {
        engine {
            this.proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxy.port))
            // Solo va en el CONNECT, no al servidor. Si ya se mandó y no valió, no se insiste.
            config {
                proxyAuthenticator { _, response ->
                    if (response.request.header(HttpHeaders.ProxyAuthorization) != null) {
                        null
                    } else {
                        response.request.newBuilder().header(HttpHeaders.ProxyAuthorization, proxy.authorization).build()
                    }
                }
            }
        }
    }
}
