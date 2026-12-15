package org.uci.proxy.core.platform

import org.uci.proxy.core.packet.parseIpv4
import org.uci.proxy.core.port.TunConfig

/**
 * Si el proxy cae dentro de lo que se enruta al túnel, le pone una ruta propia por la red real con [addHostRoute].
 *
 * @param gateway la puerta de enlace real del equipo, leída antes de abrir el túnel.
 * @param toException el fallo de red de la plataforma, si no hay puerta de enlace.
 * @return la dirección del proxy si se le puso ruta (hay que quitarla al cerrar), o null si no hizo falta.
 */
inline fun addProxyBypassIfNeeded(
    config: TunConfig,
    gateway: String?,
    toException: (String) -> Exception,
    addHostRoute: (address: String, gateway: String) -> Unit,
): String? {
    val proxy = parseIpv4(config.proxyAddress) ?: return null
    if (config.routes.none { it.contains(proxy) }) return null
    if (gateway == null) throw toException("No hay puerta de enlace para alcanzar el proxy")
    addHostRoute(config.proxyAddress, gateway)
    return config.proxyAddress
}
