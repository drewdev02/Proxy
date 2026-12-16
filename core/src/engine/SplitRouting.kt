package org.uci.proxy.core.engine

import org.uci.proxy.core.routing.RuleSet

/**
 * Lo que el motor necesita para repartir las conexiones entre el proxy, la VPN y el bloqueo.
 */
class SplitRouting(val rules: RuleSet, val link: VpnLink) {
    /** Si lo que va por la VPN sale por el proxy mientras está caída; si no, se bloquea. Lo decide el enlace. */
    val fallbackToProxy: Boolean get() = link.fallbackToProxy
}
