package org.uci.proxy.core.engine

import org.uci.proxy.core.packet.Ipv4Route
import org.uci.proxy.core.packet.NON_PUBLIC_RANGES
import org.uci.proxy.core.packet.routesExcluding

/**
 * Los destinos de Internet que entran en el túnel.
 *
 * Es un valor inyectable para que un proceso pueda acotarlos (el motor de escritorio con `--routes`, en las pruebas)
 * sin dejar de construir el túnel con el resto del grafo.
 */
data class PublicRoutes(val routes: List<Ipv4Route>) {
    companion object {
        /** Todo el IPv4 público: las redes privadas quedan fuera para que la red local y el propio proxy se alcancen directamente. */
        val All = PublicRoutes(routesExcluding(NON_PUBLIC_RANGES))
    }
}
