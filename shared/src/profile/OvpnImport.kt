package org.uci.proxy.profile

import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnServer

/** Un proveedor de `.ovpn` tal como se ofrece en el editor. */
data class OvpnSource(
    val id: String,
    /** El nombre comercial, para mostrarlo. */
    val name: String,
    /** La página donde la persona baja el archivo, si el servicio no deja obtenerlo desde la app. */
    val pageUrl: String? = null,
    /** Si pide iniciar sesión con una cuenta de la persona, que queda guardada en el dispositivo. */
    val hasAccount: Boolean = false,
)

/**
 * En qué punto está la obtención de un `.ovpn` de un proveedor. Es lo que ve la interfaz: la sesión y las credenciales
 * no pasan por aquí ([OvpnImporter]).
 */
sealed interface OvpnImport {
    data object Idle : OvpnImport

    /** Iniciando sesión o pidiendo los servidores. */
    data class Loading(val source: OvpnSource) : OvpnImport

    /** Eligiendo entre [servers], los más recomendables primero. */
    data class Choosing(
        val source: OvpnSource,
        val servers: List<OvpnServer>,
        /** El servidor cuyo archivo se está bajando. */
        val downloading: OvpnServer? = null,
        /** Pidiendo la lista otra vez; mientras tanto se ve la anterior. */
        val refreshing: Boolean = false,
        /** Por qué falló lo último que se pidió desde la lista, que sigue valiendo. */
        val failure: OvpnImportFailure? = null,
    ) : OvpnImport {
        val isBusy: Boolean get() = downloading != null || refreshing
    }

    data class Failed(val source: OvpnSource, val failure: OvpnImportFailure) : OvpnImport
}

/** Qué falló con un proveedor. */
sealed interface OvpnImportFailure {
    /** La persona no concedió el acceso a la red local, donde está el proxy. */
    data object LocalNetworkDenied : OvpnImportFailure

    /** No se pudo mostrar la web para iniciar sesión. */
    data object LoginFailed : OvpnImportFailure

    /** El plan de la cuenta no llega a ningún servidor. */
    data object NoServersInPlan : OvpnImportFailure

    /** No se pudo borrar del dispositivo la cuenta guardada. */
    data object ForgetFailed : OvpnImportFailure

    data class Fetch(val failure: OvpnFetch.Failure) : OvpnImportFailure
}
