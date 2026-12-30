package org.uci.proxy.core.model

/** Lo que le pasa al proxy con el túnel ya conectado, según cómo le va a cada conexión. */
enum class ProxyProblem {
    /** El proxy rechaza el usuario o la contraseña (por ejemplo, porque se cambió la contraseña). */
    AUTH_REJECTED,

    /** El proxy no responde o no se llega a él. */
    UNREACHABLE,
}

sealed interface TunnelState {
    data object Disconnected : TunnelState

    data class Connecting(val profileId: String) : TunnelState

    /**
     * @param vpnDown con reglas de salida que usan «Otro País»: la VPN no está (no conectó o se cayó), así que lo que iba
     *   por ella sale por el proxy mientras se reintenta.
     * @param viaProxy con la VPN en pie, los nombres que debían salir por ella pero salen por el proxy porque su DNS no
     *   los resolvió (los últimos, sin repetir). Se vacía cuando la VPN vuelve a conectar.
     */
    data class Connected(
        val profileId: String,
        val vpnDown: Boolean = false,
        /** Con [vpnDown]: lo que iba por Otro País se bloquea en vez de salir por el proxy (el ajuste está apagado). */
        val vpnBlocked: Boolean = false,
        val viaProxy: List<String> = emptyList(),
        /** El túnel sigue en pie, pero el proxy está fallando: lo que pasa por él no carga. */
        val proxyProblem: ProxyProblem? = null,
    ) : TunnelState

    data class Failed(val failure: TunnelFailure) : TunnelState
}

/** El perfil con el que el túnel está conectando o conectado, o null si no está en marcha. */
fun TunnelState.profileIdOrNull(): String? = when (this) {
    is TunnelState.Connecting -> profileId
    is TunnelState.Connected -> profileId
    else -> null
}

/** Sin túnel en marcha ni arrancando: desconectado, o tras un fallo. */
val TunnelState.isIdle: Boolean get() = this is TunnelState.Disconnected || this is TunnelState.Failed
