package org.uci.proxy.core.net

import org.uci.proxy.core.model.NetFailure
import org.uci.proxy.core.port.TcpException

/**
 * Clasifica una excepción de la librería de red. Cada plataforma lanza tipos distintos (las de `java.net` en JVM y
 * Android, errores POSIX en iOS), así que se mira el nombre de la clase y el mensaje de cada causa.
 */
fun classifyNetworkError(error: Throwable): NetFailure {
    for (cause in generateSequence(error) { it.cause }.take(MAX_CAUSES)) {
        if (cause is TcpException) return cause.kind
        val name = cause::class.simpleName.orEmpty()
        val message = cause.message.orEmpty().lowercase()
        fun says(vararg words: String) = words.any { it in message }
        when {
            name == "UnknownHostException" || name == "UnresolvedAddressException" ||
                says("nodename nor servname", "no address associated", "unable to resolve", "name or service not known", "unknown host") ->
                return NetFailure.NAME_NOT_FOUND
            says("network is unreachable", "enetunreach", "network is down", "enetdown") -> return NetFailure.NO_NETWORK
            name == "NoRouteToHostException" || says("no route to host", "host is unreachable", "ehostunreach") -> return NetFailure.NO_ROUTE
            says("connection refused", "econnrefused") -> return NetFailure.REFUSED
            name.contains("Timeout") || says("timed out", "etimedout", "timeout") -> return NetFailure.TIMEOUT
            says("connection reset", "econnreset", "broken pipe", "epipe") -> return NetFailure.RESET
            name == "ConnectException" -> return NetFailure.REFUSED
        }
    }
    return NetFailure.OTHER
}

private const val MAX_CAUSES = 8
