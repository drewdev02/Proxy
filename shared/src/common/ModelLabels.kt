package org.uci.proxy.common

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.core.model.CountryEngineKind
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.model.RouteExit
import org.uci.proxy.resources.Res
import org.uci.proxy.resources.routing_exit_block
import org.uci.proxy.resources.routing_exit_direct
import org.uci.proxy.resources.routing_exit_proxy
import org.uci.proxy.resources.routing_exit_vpn
import org.uci.proxy.ui.components.UciTone

// Cómo se nombran y se pintan los modelos del núcleo en toda la interfaz.

/** El nombre de cada salida, el mismo en toda la app. */
internal val RouteExit.label: String
    @Composable get() = stringResource(
        when (this) {
            RouteExit.PROXY -> Res.string.routing_exit_proxy
            RouteExit.VPN -> Res.string.routing_exit_vpn
            RouteExit.DIRECT -> Res.string.routing_exit_direct
            RouteExit.BLOCK -> Res.string.routing_exit_block
        },
    )

/** El color de cada salida, el mismo en toda la app. */
internal val RouteExit.tone: UciTone
    get() = when (this) {
        RouteExit.PROXY -> UciTone.Active
        RouteExit.VPN -> UciTone.Routing
        RouteExit.DIRECT -> UciTone.Neutral
        RouteExit.BLOCK -> UciTone.Danger
    }

/** El nombre del protocolo, igual en todos los idiomas. */
internal val ProxyProtocol.label: String
    get() = when (this) {
        ProxyProtocol.HTTP -> "HTTP"
        ProxyProtocol.SOCKS5 -> "SOCKS5"
    }

/** El nombre del motor: es una marca, no se traduce. */
internal val CountryEngineKind.label: String
    get() = when (this) {
        CountryEngineKind.OPENVPN -> "OpenVPN"
        CountryEngineKind.TAILSCALE -> "Tailscale"
    }
