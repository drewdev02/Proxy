package org.uci.proxy.profile

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.data.StoredOvpnAccountStore
import org.uci.proxy.core.fakes.InMemoryKeyValueStore
import org.uci.proxy.core.fakes.InMemorySecretStore
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.OvpnAccess
import org.uci.proxy.core.port.OvpnAccountStore
import org.uci.proxy.core.port.OvpnCatalog
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnFile
import org.uci.proxy.core.port.OvpnLogin
import org.uci.proxy.core.port.OvpnLoginResult
import org.uci.proxy.core.port.OvpnProvider
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.OvpnSession

internal const val SESSION_VALUE = "galleta-secreta"
internal const val VPN_PASSWORD = "clave-vpn-secreta"

internal val freeServer = OvpnServer("s1", "NL-FREE#1", "NL", "Ámsterdam", tier = 0, load = 20)
internal val paidServer = OvpnServer("s2", "ES#7", "ES", "Madrid", tier = 2, load = 40)

/** Un `.ovpn` inventado que el cliente entiende. */
internal val validOvpn = "client\ndev tun\nproto tcp\nremote 192.0.2.10 443\nauth-user-pass\n" +
    "<ca>\n-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n</ca>\n" +
    "<tls-crypt>\n-----BEGIN OpenVPN Static key V1-----\n" +
    (0 until 16).joinToString("\n") { "00112233445566778899aabbccddeeff" } +
    "\n-----END OpenVPN Static key V1-----\n</tls-crypt>\n"

/** La cuenta de cada proveedor en los almacenes de verdad, sobre memoria: lo que ven varios editores seguidos. */
internal class OvpnStorage(logger: Logger) {
    val cache = InMemoryKeyValueStore()
    val secrets = InMemorySecretStore()
    private var saves = 0
    val store: OvpnAccountStore =
        StoredOvpnAccountStore(lazyOf(cache), secrets, ids = { "marca-${++saves}" }, AppDispatchers(UnconfinedTestDispatcher()), logger)

    val isEmpty: Boolean get() = cache.values.isEmpty() && secrets.secrets.isEmpty()
}

internal class TestProvider(override val id: String, override val name: String, override val access: OvpnAccess) : OvpnProvider

/** Un catálogo que contesta lo que diga la prueba y anota lo que se le pide. */
internal class FakeOvpnCatalog : OvpnCatalog {
    var servers: () -> OvpnFetch<List<OvpnServer>> = { OvpnFetch.Success(listOf(freeServer, paidServer)) }
    var credentials: (OvpnSession?) -> OvpnFetch<OvpnCredentials> = { OvpnFetch.Success(OvpnCredentials("usuario-vpn", VPN_PASSWORD, maxTier = 0)) }
    var file: () -> OvpnFetch<OvpnFile> = { OvpnFetch.Success(OvpnFile("nl.ovpn", validOvpn, usernameSuffix = null)) }
    var closed: () -> OvpnFetch<Unit> = { OvpnFetch.Success(Unit) }

    /** Con ellas, la petición queda en curso hasta completarlas. */
    var serversGate: CompletableDeferred<Unit>? = null
    var downloadGate: CompletableDeferred<Unit>? = null
    var signOutGate: CompletableDeferred<Unit>? = null

    val calls = mutableListOf<String>()
    val routes = mutableListOf<OvpnRoute>()
    val signedOut = mutableListOf<OvpnSession>()
    val downloads = mutableListOf<Pair<OvpnServer, OvpnSession?>>()

    override suspend fun servers(session: OvpnSession?, route: OvpnRoute): OvpnFetch<List<OvpnServer>> {
        calls += "servers"
        routes += route
        serversGate?.await()
        return servers()
    }

    override suspend fun credentials(session: OvpnSession?, route: OvpnRoute): OvpnFetch<OvpnCredentials> {
        calls += "credentials"
        return credentials(session)
    }

    override suspend fun download(server: OvpnServer, session: OvpnSession?, route: OvpnRoute): OvpnFetch<OvpnFile> {
        downloads += server to session
        downloadGate?.await()
        return file()
    }

    override suspend fun signOut(session: OvpnSession, route: OvpnRoute): OvpnFetch<Unit> {
        signOutGate?.await()
        signedOut += session
        return closed()
    }
}

/**
 * Un navegador que ofrece [candidates] por orden hasta que se acepta una. Si ninguna vale, termina como [otherwise]; con
 * [gate], espera antes a que se complete.
 */
internal class FakeOvpnLogin(
    override val available: Boolean = true,
    var candidates: List<OvpnSession> = listOf(OvpnSession(mapOf("AUTH" to SESSION_VALUE))),
    var otherwise: OvpnLoginResult = OvpnLoginResult.Cancelled,
    var gate: CompletableDeferred<Unit>? = null,
) : OvpnLogin {
    var logins = 0

    override suspend fun signIn(
        access: OvpnAccess.BrowserLogin,
        route: OvpnRoute,
        accept: suspend (OvpnSession) -> Boolean,
    ): OvpnLoginResult {
        logins++
        candidates.forEach { if (accept(it)) return OvpnLoginResult.SignedIn(it) }
        gate?.await()
        return otherwise
    }
}
