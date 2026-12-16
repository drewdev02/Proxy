package org.uci.proxy.core.proxy

import org.uci.proxy.core.model.ProxyProtocol

/**
 * Los conectores de proxy de la app, uno por protocolo, en orden de preferencia. Quien abre conexiones por el proxy de un
 * perfil elige de aquí el de su protocolo.
 */
class ProxyConnectors(val all: List<ProxyConnector>) {
    /** El conector de [protocol], o null si la app no tiene ninguno para él. */
    fun forProtocol(protocol: ProxyProtocol): ProxyConnector? = all.firstOrNull { it.protocol == protocol }
}
