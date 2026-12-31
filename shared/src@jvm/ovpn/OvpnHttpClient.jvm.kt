package org.uci.proxy.ovpn

import io.ktor.client.HttpClient
import io.ktor.client.engine.ProxyBuilder
import io.ktor.client.engine.http
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders

// La cabecera va en cada petición, como pide Ktor; Java la pasa al CONNECT.
internal actual fun ovpnHttpClient(proxy: LocalProxy?): HttpClient = HttpClient(Java) {
    ovpnDefaults()
    if (proxy != null) {
        engine { this.proxy = ProxyBuilder.http("http://127.0.0.1:${proxy.port}") }
        defaultRequest { header(HttpHeaders.ProxyAuthorization, proxy.authorization) }
    }
}
