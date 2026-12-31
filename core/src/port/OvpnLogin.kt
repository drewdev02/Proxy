package org.uci.proxy.core.port

/** Abre la web de un servicio para que la persona inicie sesión en ella y entrega la sesión resultante. */
interface OvpnLogin {
    /** Si esta plataforma sabe hacerlo; si no, queda importar el archivo a mano. */
    val available: Boolean

    /**
     * Muestra la web de [access] saliendo por [route]. Tener cookies no quiere decir que se haya iniciado sesión: cada
     * sesión posible se pasa a [accept] y solo termina con la que acepte. Al volver, el navegador ya no guarda nada de la
     * cuenta; cerrar la sesión en el servicio le toca a quien llama, con [OvpnCatalog.signOut].
     */
    suspend fun signIn(access: OvpnAccess.BrowserLogin, route: OvpnRoute, accept: suspend (OvpnSession) -> Boolean): OvpnLoginResult

    /** Para las plataformas sin login. */
    object None : OvpnLogin {
        override val available = false

        override suspend fun signIn(
            access: OvpnAccess.BrowserLogin,
            route: OvpnRoute,
            accept: suspend (OvpnSession) -> Boolean,
        ): OvpnLoginResult = OvpnLoginResult.Failed("Sin login en esta plataforma")
    }
}

/** Cómo terminó el inicio de sesión. */
sealed interface OvpnLoginResult {
    class SignedIn(val session: OvpnSession) : OvpnLoginResult {
        override fun toString() = "SignedIn(oculto)"
    }

    /** La persona cerró la web sin terminar. */
    data object Cancelled : OvpnLoginResult

    /** No se pudo mostrar la web; [message] es el detalle para el registro y nunca lleva secretos. */
    data class Failed(val message: String) : OvpnLoginResult
}
