package org.uci.proxy.ovpn

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin

/** Ktor no admite HTTPS por un proxy HTTP con Darwin. Hoy no se echa en falta: iOS no tiene cliente OpenVPN. */
internal actual fun ovpnHttpClient(proxy: LocalProxy?): HttpClient {
    if (proxy != null) throw UnsupportedOperationException("iOS aún no puede salir por el proxy del perfil")
    return HttpClient(Darwin) {
        ovpnDefaults()
        engine {
            configureSession {
                HTTPCookieStorage = null
                URLCache = null
            }
        }
    }
}
