package org.uci.proxy.core.vpn

import io.ktor.network.selector.SelectorManager
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.RandomBytes
import org.uci.proxy.core.vpn.tailscale.LocalConnectProxy

/**
 * Presta un [LocalConnectProxy] a un cliente HTTP de la app, para que sus peticiones salgan por el proxy de un perfil (con
 * NTLM, que esos clientes no saben hacer). Solo existe mientras dura la petición.
 */
class LocalProxyGateway(
    private val dialer: ProxyDialer,
    private val selector: SelectorManager,
    private val random: RandomBytes,
    private val logger: Logger,
    private val dispatchers: AppDispatchers,
) {
    /** [tag] dice en el registro para quién se abre. */
    suspend fun <T> use(context: ExitContext, tag: String, block: suspend (LocalConnectProxy) -> T): T {
        val proxy = LocalConnectProxy(selector, dialer.session(context), logger, random, dispatchers.background, tag)
        try {
            proxy.start()
            return block(proxy)
        } finally {
            proxy.close()
        }
    }
}
