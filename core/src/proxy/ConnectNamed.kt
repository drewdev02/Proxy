package org.uci.proxy.core.proxy

import kotlinx.coroutines.withTimeoutOrNull
import org.uci.proxy.core.model.ProxyProfile
import kotlin.time.Duration

/**
 * Pide [target] al proxy con cada nombre que propone [namer], en orden, cada intento con su [timeout].
 *
 * El Squid de la UCI rechaza los `CONNECT` a una IP pública escrita tal cual: se prueba por nombre, con cada servicio
 * activo por orden, y solo si todos se rechazan (y así se pidió) con la IP. Solo un rechazo del proxy justifica probar el
 * nombre siguiente; un tiempo agotado o un fallo de red terminan ahí. Al [namer] se le dice qué intento funcionó y cuáles
 * se rechazaron.
 *
 * @param onAttempt se llama antes de cada intento, para el registro.
 * @return el resultado del último intento, o null si se agotó su tiempo.
 */
suspend fun connectNamed(
    connector: ProxyConnector,
    profile: ProxyProfile,
    password: String,
    target: ProxyTarget,
    namer: IpNamer,
    timeout: Duration,
    onAttempt: (NameAttempt) -> Unit = {},
): ProxyConnectResult? {
    var result: ProxyConnectResult? = null
    for (attempt in namer.attempts(target.host)) {
        onAttempt(attempt)
        result = withTimeoutOrNull(timeout) { connector.connect(profile, password, target.copy(host = attempt.host)) }
        if (result is ProxyConnectResult.Connected) {
            namer.succeeded(attempt)
            break
        }
        if ((result as? ProxyConnectResult.Failed)?.failure !is ProxyFailure.Refused) break
        namer.refused(attempt)
    }
    return result
}
