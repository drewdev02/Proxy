package org.uci.proxy.core.ovpn

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnFile
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.OvpnSession
import org.uci.proxy.core.vpn.OvpnConfigException
import org.uci.proxy.core.vpn.parseOvpn

/**
 * Lo propio de la API web de Proton VPN: rutas, cabeceras y lectura de las respuestas. No está documentada (comprobada a
 * mano el 2026-12-31), así que puede cambiar sin aviso. El cliente HTTP está en `shared`.
 *
 * `PUT vpn/v1/settings/reset` no se usa nunca: regenera las credenciales y deja sin conexión los perfiles ya creados.
 */
object ProtonApi {
    const val BASE_URL = "https://account.protonvpn.com/api/"
    const val LOGIN_URL = "https://account.protonvpn.com/login"

    const val SERVERS = "vpn/v1/logicals"
    const val ACCOUNT = "vpn/v2"
    const val CONFIG = "vpn/v1/config"
    const val SESSION = "core/v4/auth"

    private const val AUTH_COOKIE = "AUTH-"
    private const val ACTIVE = 1
    private const val NO_SERVER_CODE = 2001
    private const val MAX_ERROR_LENGTH = 200

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    /** Los parámetros de [CONFIG], sin codificar. TCP, porque por un proxy no pasa otra cosa. */
    fun configParameters(server: OvpnServer): Map<String, String> =
        mapOf("LogicalID" to server.id, "Country" to server.country, "Platform" to "Linux", "Protocol" to "tcp")

    /**
     * Las cabeceras de cada sesión que haya en [session]: una por cookie `AUTH-<UID>` que sirva. Proton da una antes de
     * iniciar sesión y puede quedar junto a la buena; cuál es solo lo dice el servicio. Primero las últimas, porque el
     * navegador las da por antigüedad. Se mira que quepan en una cabecera porque el cliente HTTP, si no, las rechazaría con
     * un error que incluye su valor.
     */
    fun sessionHeaders(session: OvpnSession): List<Map<String, String>> = session.cookies.entries.reversed().mapNotNull { (name, value) ->
        val uid = name.removePrefix(AUTH_COOKIE)
        if (!name.startsWith(AUTH_COOKIE) || !isCookieSafe(uid) || !isCookieSafe(value)) return@mapNotNull null
        mapOf(
            "Cookie" to "$name=$value",
            "x-pm-uid" to uid,
            // Obligatoria. «Other» es un valor admitido: no hace falta hacerse pasar por una app oficial.
            "x-pm-appversion" to "Other",
        )
    }

    fun servers(status: Int, body: String): OvpnFetch<List<OvpnServer>> = accountAnswer(status, body) {
        val list = json.decodeFromString<LogicalsReply>(body).servers
        val usable = list.filter { it.id.isNotBlank() && it.exitCountry.isNotBlank() }
        if (list.isNotEmpty() && usable.isEmpty()) return@accountAnswer null
        usable.filter { it.status == ACTIVE }
            // Un Score más bajo es mejor.
            .sortedBy { it.score }
            .map { OvpnServer(it.id, it.name.ifBlank { it.exitCountry }, it.exitCountry, it.city, it.tier, it.load) }
    }

    fun credentials(status: Int, body: String): OvpnFetch<OvpnCredentials> = accountAnswer(status, body) {
        val vpn = json.decodeFromString<AccountReply>(body).vpn
        if (vpn.name.isBlank() || vpn.password.isBlank()) null else OvpnCredentials(vpn.name, vpn.password, vpn.maxTier)
    }

    fun signedOut(status: Int, body: String): OvpnFetch<Unit> = accountAnswer(status, body) { }

    /** El `.ovpn` de [server]: solo se da por bueno si [parseOvpn] lo entiende. */
    fun file(server: OvpnServer, status: Int, body: String): OvpnFetch<OvpnFile> = try {
        answer(status, body) {
            // Una página o un JSON no son un perfil que no sirva, sino otra cosa.
            if (body.lineSequence().none { it.trim() == "client" }) return@answer null
            parseOvpn(body)
            OvpnFile(fileName(server), body, usernameSuffix(body))
        }
    } catch (e: OvpnConfigException) {
        OvpnFetch.UnusableFile(e.error, e.error.toString())
    }

    /**
     * El sufijo del usuario que Proton escribe en un comentario del `.ovpn` (`Please use "<usuario>+b:0"`): elige la IP de
     * salida del servidor. Del usuario no se hace caso: sin sesión es uno de relleno (`vpn_username`). Null si no está.
     */
    fun usernameSuffix(ovpn: String): String? = ovpn.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("#") || it.startsWith(";") }
        .firstNotNullOfOrNull { USERNAME_SUFFIX.find(it)?.groupValues?.get(1) }

    private val USERNAME_SUFFIX = Regex("""Please use "[^"\s+]+(\+[^"\s]+)"""", RegexOption.IGNORE_CASE)

    /** `US-FREE#46` → `proton-US-FREE-46.ovpn`. */
    private fun fileName(server: OvpnServer) =
        "proton-" + server.name.replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-') + ".ovpn"

    /**
     * Lee con [read] una respuesta buena (null si le falta algo) y traduce los errores. El mensaje de la librería de JSON
     * no se usa: cita trozos de la respuesta, que puede llevar la contraseña.
     */
    private fun <T : Any> answer(status: Int, body: String, read: () -> T?): OvpnFetch<T> {
        if (status !in 200..299) return failure(status, body)
        val value = try {
            read()
        } catch (_: IllegalArgumentException) {
            null
        }
        return if (value == null) OvpnFetch.UnexpectedAnswer("No se entiende la respuesta de Proton") else OvpnFetch.Success(value)
    }

    /**
     * [answer] para lo que solo depende de la cuenta: ahí un 403 de Proton es una sesión sin permiso, como la que da antes
     * de iniciarla. Se reconoce por su código en el JSON; el de un proxy o un cortafuegos no lo trae y no dice nada de la
     * sesión. Al bajar un archivo no se aplica: podría ser por el plan.
     */
    private fun <T : Any> accountAnswer(status: Int, body: String, read: () -> T?): OvpnFetch<T> {
        val result = answer(status, body, read)
        return if (status == 403 && result is OvpnFetch.Failure && errorReply(body).code != 0) OvpnFetch.InvalidSession(result.message) else result
    }

    private fun errorReply(body: String): ErrorReply = try {
        json.decodeFromString<ErrorReply>(body)
    } catch (_: IllegalArgumentException) {
        ErrorReply()
    }

    private fun failure(status: Int, body: String): OvpnFetch.Failure {
        val error = errorReply(body)
        val message = "HTTP $status, código ${error.code}: ${error.error.take(MAX_ERROR_LENGTH)}"
        return when {
            status == 401 -> OvpnFetch.InvalidSession(message)
            status == 400 && error.code == NO_SERVER_CODE -> OvpnFetch.NoServer(message)
            else -> OvpnFetch.UnexpectedAnswer(message)
        }
    }

    /** ASCII visible y sin los separadores de las cookies. */
    private fun isCookieSafe(text: String) = text.isNotEmpty() && text.all { it in '!'..'~' && it != ';' && it != ',' }

    // Clases normales y no `data`: su toString no enseña el contenido.
    @Serializable
    private class LogicalsReply(@SerialName("LogicalServers") val servers: List<Logical>)

    @Serializable
    private class Logical(
        @SerialName("ID") val id: String = "",
        @SerialName("Name") val name: String = "",
        @SerialName("ExitCountry") val exitCountry: String = "",
        @SerialName("City") val city: String? = null,
        @SerialName("Tier") val tier: Int = 0,
        @SerialName("Load") val load: Int? = null,
        @SerialName("Score") val score: Double = Double.MAX_VALUE,
        @SerialName("Status") val status: Int = ACTIVE,
    )

    @Serializable
    private class AccountReply(@SerialName("VPN") val vpn: Vpn)

    @Serializable
    private class Vpn(
        @SerialName("Name") val name: String = "",
        @SerialName("Password") val password: String = "",
        @SerialName("MaxTier") val maxTier: Int = 0,
    )

    @Serializable
    private class ErrorReply(@SerialName("Code") val code: Int = 0, @SerialName("Error") val error: String = "")
}
