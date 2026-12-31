package org.uci.proxy.core.port

import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.NetFailure
import org.uci.proxy.core.model.OvpnConfigError
import org.uci.proxy.core.model.ProxyProfile

/**
 * Un servicio VPN del que se puede obtener un `.ovpn`. No es un motor de «Otro País»: solo consigue el texto del archivo,
 * que sigue el mismo camino que uno elegido a mano. Añadir un servicio es escribir una clase y registrarla en Koin.
 */
interface OvpnProvider {
    /** Fijo y sin espacios, para reconocerlo en el código (`proton`). */
    val id: String

    /** El nombre comercial, para mostrarlo. */
    val name: String

    val access: OvpnAccess
}

/** Cómo se llega a los archivos de un servicio. */
sealed interface OvpnAccess {
    /** La persona baja el archivo en [pageUrl] y lo importa a mano. */
    data class Web(val pageUrl: String) : OvpnAccess

    /** Una API abierta, sin cuenta. */
    class Catalog(val catalog: OvpnCatalog) : OvpnAccess

    /**
     * Una API que pide sesión: la persona la inicia en [loginUrl] con un navegador, y las cookies que ese navegador
     * mandaría a [cookiesUrl] forman la [OvpnSession].
     */
    class BrowserLogin(val loginUrl: String, val cookiesUrl: String, val catalog: OvpnCatalog) : OvpnAccess
}

/**
 * El catálogo de un servicio. Con [OvpnAccess.Catalog] la sesión es siempre null; con [OvpnAccess.BrowserLogin], pedir sin
 * ella algo que la necesita da [OvpnFetch.InvalidSession]. [download] tiene que funcionar sin sesión.
 */
interface OvpnCatalog {
    /** Los servidores que están activos, los más recomendables primero. */
    suspend fun servers(session: OvpnSession?, route: OvpnRoute): OvpnFetch<List<OvpnServer>>

    /** El usuario y la contraseña de OpenVPN, que no son los de la cuenta. */
    suspend fun credentials(session: OvpnSession?, route: OvpnRoute): OvpnFetch<OvpnCredentials>

    /** Baja el `.ovpn` de [server], ya comprobado con `parseOvpn`. */
    suspend fun download(server: OvpnServer, session: OvpnSession?, route: OvpnRoute): OvpnFetch<OvpnFile>

    /** Cierra la sesión en el servicio. Un catálogo sin sesiones no tiene nada que cerrar. */
    suspend fun signOut(session: OvpnSession, route: OvpnRoute): OvpnFetch<Unit> = OvpnFetch.Success(Unit)
}

/** Un servidor del catálogo. */
data class OvpnServer(
    /** Como lo identifica el servicio. */
    val id: String,
    val name: String,
    /** El país de salida, en ISO 3166-1 alfa-2. */
    val country: String,
    val city: String? = null,
    /** El nivel de plan que pide; 0 es gratis. Se compara con [OvpnCredentials.maxTier]. */
    val tier: Int = 0,
    /** Ocupación, de 0 a 100. */
    val load: Int? = null,
)

/** Las credenciales de OpenVPN de una cuenta. */
class OvpnCredentials(
    val username: String,
    val password: String,
    /** Hasta qué [OvpnServer.tier] llega el plan. */
    val maxTier: Int,
) {
    override fun toString() = "OvpnCredentials(oculto)"
}

/** La sesión web de una cuenta: las cookies por nombre. Vive solo en memoria; no se guarda ni se registra. */
class OvpnSession(val cookies: Map<String, String>) {
    override fun toString() = "OvpnSession(oculto)"
}

/** Un `.ovpn` descargado que este cliente puede usar. */
class OvpnFile(
    val fileName: String,
    val text: String,
    /** El usuario de OpenVPN que el archivo dice que hay que usar con este servidor, o null si no lo dice. */
    val username: String?,
) {
    override fun toString() = "OvpnFile($fileName)"
}

/** Por dónde salen las peticiones al servicio. */
sealed interface OvpnRoute {
    /** Por la red del equipo, sin el proxy de ningún perfil. */
    data object Direct : OvpnRoute

    /** Por el proxy de un perfil, con su autenticación: en la UCI no hay otra salida. */
    class Profile(val proxy: ProxyProfile, val password: String, val settings: AppSettings) : OvpnRoute {
        override fun toString() = "Profile(${proxy.id})"
    }
}

/** El resultado de una petición a un proveedor. */
sealed interface OvpnFetch<out T> {
    data class Success<T>(val value: T) : OvpnFetch<T>

    /** No se obtuvo; [message] es el detalle para el registro y nunca lleva secretos. */
    sealed interface Failure : OvpnFetch<Nothing> {
        val message: String
    }

    /** No hay sesión, caducó o no vale: hay que volver a iniciarla. */
    data class InvalidSession(override val message: String) : Failure

    /** El servicio no tiene servidor para lo que se pidió, o no aceptó un parámetro. */
    data class NoServer(override val message: String) : Failure

    /** No se llegó al servicio; [kind] dice por qué. */
    data class Unreachable(val kind: NetFailure, override val message: String) : Failure

    /** El proxy del perfil rechazó su usuario o su contraseña. */
    data class ProxyAuthFailed(override val message: String) : Failure

    /** La política del proxy del perfil no deja llegar al servicio. */
    data class BlockedByProxy(override val message: String) : Failure

    /** El servicio dio un `.ovpn`, pero este cliente no puede usarlo. */
    data class UnusableFile(val error: OvpnConfigError, override val message: String) : Failure

    /** Contestó algo que no se entiende: el servicio cambió o tiene un problema. */
    data class UnexpectedAnswer(override val message: String) : Failure
}
