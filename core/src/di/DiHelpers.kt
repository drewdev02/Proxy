package org.uci.proxy.core.di

import org.koin.core.scope.Scope
import org.uci.proxy.core.vpn.OpenVpnCrypto
import org.uci.proxy.core.vpn.UnavailableOpenVpnCrypto
import org.uci.proxy.core.vpn.tailscale.TailscaleBridge

/** Si esta plataforma tiene cliente OpenVPN propio (iOS enlaza la criptografía «no disponible»). */
internal fun Scope.openVpnAvailable(): Boolean = getOrNull<OpenVpnCrypto>().let { it != null && it !is UnavailableOpenVpnCrypto }

/** La librería de Tailscale si la plataforma la enlazó; si no, la que dice que no está. */
internal fun Scope.tailscaleBridge(): TailscaleBridge = getOrNull<TailscaleBridge>() ?: TailscaleBridge.Unavailable
