package org.uci.proxy.core.port

import kotlin.time.Instant

/**
 * Las cuentas de los proveedores de `.ovpn` entre arranques, por [OvpnProvider.id]. Ninguna función lanza: un fallo se
 * registra sin secretos y quien llama sigue sin lo guardado. La [OvpnSession] no se guarda nunca.
 */
interface OvpnAccountStore {
    /** La cuenta guardada, sin mirar su antigüedad; null si no hay, no se pudo leer o le falta una parte. */
    suspend fun load(providerId: String): OvpnAccount?

    /** Sustituye la cuenta guardada. Si no se puede, false y no queda ninguna. */
    suspend fun save(providerId: String, account: OvpnAccount): Boolean

    /** Borra las credenciales y el listado; false si algo pudo quedar. */
    suspend fun delete(providerId: String): Boolean
}

/** Lo que se obtuvo de un proveedor: las credenciales y los servidores a los que llegan. */
class OvpnAccount(
    val credentials: OvpnCredentials,
    val servers: List<OvpnServer>,
    /** Cuándo se obtuvo. */
    val savedAt: Instant,
) {
    override fun toString() = "OvpnAccount(${servers.size} servidores, $savedAt)"
}
