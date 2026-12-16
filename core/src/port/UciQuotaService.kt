package org.uci.proxy.core.port

import org.uci.proxy.core.model.NetFailure

/** El resultado de una consulta. */
sealed interface QuotaFetch {
    data class Success(val assignedMb: Long, val usedMb: Double, val level: String) : QuotaFetch

    /** No se obtuvo la cuota; [message] es el detalle para el registro. */
    sealed interface Failure : QuotaFetch {
        val message: String
    }

    /** El servicio rechazó el usuario o la contraseña. */
    data class WrongCredentials(override val message: String) : Failure

    /** No se llegó al servicio; [kind] dice por qué (fuera de la red de la UCI, sin red, sin respuesta a tiempo…). */
    data class Unreachable(val kind: NetFailure, override val message: String) : Failure

    /** El certificado del servicio no se pudo verificar: quizá es de una autoridad interna de la UCI. */
    data class UntrustedCertificate(override val message: String) : Failure

    /** Contestó algo que no se entiende: el servicio cambió. */
    data class ServiceChanged(override val message: String) : Failure
}

/** Pregunta la cuota de una cuenta de la UCI. */
fun interface UciQuotaService {
    suspend fun fetch(account: String, password: String, url: String, verifyCertificate: Boolean): QuotaFetch
}
