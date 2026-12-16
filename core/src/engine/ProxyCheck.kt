package org.uci.proxy.core.engine

import org.uci.proxy.core.model.NetFailure
import org.uci.proxy.core.model.TunnelFailure
import org.uci.proxy.core.proxy.ProxyFailure
import org.uci.proxy.core.proxy.ProxyTestResult

/**
 * Qué impide conectar según la prueba del proxy antes de levantar el túnel: el fallo si el proxy no sirve; null si funciona
 * o si solo rechazó el destino de prueba (su política puede bloquearlo y aun así el proxy funciona).
 */
internal fun ProxyTestResult.blockingFailure(): TunnelFailure? = when (this) {
    ProxyTestResult.Success -> null
    ProxyTestResult.Timeout -> TunnelFailure.ProxyUnreachable(NetFailure.TIMEOUT)
    is ProxyTestResult.Failure -> when (val failure = failure) {
        ProxyFailure.AuthRequired -> TunnelFailure.ProxyAuthRequired
        ProxyFailure.AuthRejected -> TunnelFailure.ProxyAuthFailed
        is ProxyFailure.UnsupportedAuth -> TunnelFailure.ProxyAuthUnsupported(failure.schemes)
        is ProxyFailure.Refused -> null
        is ProxyFailure.Unreachable ->
            if (failure.kind == NetFailure.NO_NETWORK) TunnelFailure.NoNetwork else TunnelFailure.ProxyUnreachable(failure.kind)
        is ProxyFailure.ProtocolError -> TunnelFailure.ProxyProtocolMismatch(failure.issue)
    }
}
