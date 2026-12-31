package org.uci.proxy.ovpn

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.uci.proxy.core.fakes.InMemoryKeyValueStore
import org.uci.proxy.core.fakes.RecordingLogger
import org.uci.proxy.core.model.NetFailure
import org.uci.proxy.core.ovpn.OvpnProviders
import org.uci.proxy.core.port.KeyValueStore
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.OvpnAccess
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnFile
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.OvpnSession
import org.uci.proxy.di.appModules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sin red y con datos inventados. */
class ProtonOvpnProviderTest {
    private val overrides = module {
        single<Logger> { RecordingLogger() }
        single<KeyValueStore> { InMemoryKeyValueStore() }
    }
    private val koin = koinApplication { modules(appModules + overrides) }.koin
    private val requests = mutableListOf<HttpRequestData>()
    private val session = OvpnSession(mapOf("AUTH-uid1" to "valor"))
    private val server = OvpnServer("a+b/c==", "US-FREE#46", "US")
    private val key = (0 until 16).joinToString("\n") { "00112233445566778899aabbccddeeff" }

    private val ovpn = "# Please use \"ana123+b:0\"\nclient\ndev tun\nproto tcp\nremote 192.0.2.10 443\nauth-user-pass\n" +
        "<ca>\n-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n</ca>\n" +
        "<tls-crypt>\n-----BEGIN OpenVPN Static key V1-----\n$key\n-----END OpenVPN Static key V1-----\n</tls-crypt>\n"

    private fun provider(engine: () -> MockEngine) =
        ProtonOvpnProvider(OvpnHttp(koin.get(), koin.get()) { HttpClient(engine()) { ovpnDefaults() } })

    private fun answering(body: String, status: HttpStatusCode = HttpStatusCode.OK, location: String? = null) = provider {
        MockEngine { request ->
            requests += request
            respond(body, status, if (location == null) headersOf() else headersOf(HttpHeaders.Location, location))
        }
    }

    @Test
    fun `Proton is registered and asks to sign in with a browser`() {
        val proton = koin.get<OvpnProviders>().all.single { it.id == "proton" }

        assertIs<OvpnAccess.BrowserLogin>(proton.access)
    }

    @Test
    fun `the list is asked with the session`() = runTest {
        val result = answering("""{"LogicalServers":[{"ID":"a","Name":"NL#1","ExitCountry":"NL"}]}""").servers(session, OvpnRoute.Direct)

        assertEquals(OvpnFetch.Success(listOf(OvpnServer("a", "NL#1", "NL"))), result)
        val request = requests.single()
        assertEquals("https://account.protonvpn.com/api/vpn/v1/logicals", request.url.toString())
        assertEquals("AUTH-uid1=valor", request.headers[HttpHeaders.Cookie])
        assertEquals("uid1", request.headers["x-pm-uid"])
        assertEquals("Other", request.headers["x-pm-appversion"])
    }

    @Test
    fun `the credentials are asked with the session`() = runTest {
        val result = answering("""{"VPN":{"Name":"ana123","Password":"inventada","MaxTier":0}}""").credentials(session, OvpnRoute.Direct)

        assertEquals("ana123", assertIs<OvpnFetch.Success<OvpnCredentials>>(result).value.username)
        assertEquals("/api/vpn/v2", requests.single().url.encodedPath)
        assertEquals("uid1", requests.single().headers["x-pm-uid"])
    }

    @Test
    fun `a download without a session sends no session headers and encodes the id`() = runTest {
        val result = answering(ovpn).download(server, session = null, OvpnRoute.Direct)

        assertEquals(ovpn, assertIs<OvpnFetch.Success<OvpnFile>>(result).value.text)
        val request = requests.single()
        assertEquals("/api/vpn/v1/config", request.url.encodedPath)
        assertEquals("LogicalID=a%2Bb%2Fc%3D%3D&Country=US&Platform=Linux&Protocol=tcp", request.url.encodedQuery)
        assertNull(request.headers[HttpHeaders.Cookie])
        assertNull(request.headers["x-pm-uid"])
    }

    @Test
    fun `a download with a session sends it and brings the user name`() = runTest {
        val result = answering(ovpn).download(server, session, OvpnRoute.Direct)

        assertEquals("ana123+b:0", assertIs<OvpnFetch.Success<OvpnFile>>(result).value.username)
        assertEquals("AUTH-uid1=valor", requests.single().headers[HttpHeaders.Cookie])
        assertEquals("US", requests.single().url.parameters["Country"])
    }

    @Test
    fun `signing out closes the session in the service`() = runTest {
        assertEquals(OvpnFetch.Success(Unit), answering("""{"Code":1000}""").signOut(session, OvpnRoute.Direct))

        assertEquals(HttpMethod.Delete, requests.single().method)
        assertEquals("/api/core/v4/auth", requests.single().url.encodedPath)
    }

    @Test
    fun `without a usable session nothing is asked`() = runTest {
        val provider = answering("{}")

        assertIs<OvpnFetch.InvalidSession>(provider.servers(null, OvpnRoute.Direct))
        assertIs<OvpnFetch.InvalidSession>(provider.credentials(OvpnSession(emptyMap()), OvpnRoute.Direct))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `the errors of the service keep their meaning`() = runTest {
        assertIs<OvpnFetch.InvalidSession>(answering("""{"Code":401,"Error":"x"}""", HttpStatusCode.Unauthorized).servers(session, OvpnRoute.Direct))
        assertIs<OvpnFetch.NoServer>(answering("""{"Code":2001,"Error":"x"}""", HttpStatusCode.BadRequest).download(server, null, OvpnRoute.Direct))
        assertIs<OvpnFetch.UnexpectedAnswer>(answering("""{"LogicalServers":[""").servers(session, OvpnRoute.Direct))
    }

    @Test
    fun `a redirect is not followed`() = runTest {
        val result = answering("", HttpStatusCode.Found, location = "https://example.org/").servers(session, OvpnRoute.Direct)

        assertIs<OvpnFetch.UnexpectedAnswer>(result)
        assertEquals("account.protonvpn.com", requests.single().url.host)
    }

    @Test
    fun `a network failure means unreachable`() = runTest {
        val failing = provider { MockEngine { throw RuntimeException("connection refused") } }

        assertEquals(OvpnFetch.Unreachable(NetFailure.REFUSED, "connection refused"), failing.servers(session, OvpnRoute.Direct))
    }

    @Test
    fun `cancelling who asks is not a failure`() = runTest {
        var result: OvpnFetch<*>? = null
        val job = launch { result = provider { MockEngine { awaitCancellation() } }.servers(session, OvpnRoute.Direct) }
        testScheduler.runCurrent()
        job.cancelAndJoin()

        assertNull(result)
    }

    // Dos sesiones: la que Proton da antes de iniciar sesión y la buena.

    private val account = """{"VPN":{"Name":"ana123","Password":"inventada","MaxTier":0}}"""
    private val forbidden = HttpStatusCode.Forbidden to """{"Code":9999,"Error":"Sin permiso"}"""
    private val unauthorized = HttpStatusCode.Unauthorized to """{"Code":401,"Error":"Sin iniciar"}"""

    private fun sessions(vararg uids: String) = OvpnSession(uids.associate { "AUTH-$it" to "valor-$it" })

    /** Contesta a cada sesión, por su uid, con lo que diga [answers]. */
    private fun answeringEach(vararg answers: Pair<String, Pair<HttpStatusCode, String>>) = provider {
        MockEngine { request ->
            requests += request
            val (status, body) = answers.toMap().getValue(request.headers["x-pm-uid"]!!)
            respond(body, status)
        }
    }

    private fun askedUids() = requests.map { it.headers["x-pm-uid"] }

    @Test
    fun `the good session is found whatever the order and however the other is rejected`() = runTest {
        for (rejection in listOf(unauthorized, forbidden)) {
            for (session in listOf(sessions("vieja", "buena"), sessions("buena", "vieja"))) {
                val provider = answeringEach("vieja" to rejection, "buena" to (HttpStatusCode.OK to account))

                assertEquals("ana123", assertIs<OvpnFetch.Success<OvpnCredentials>>(provider.credentials(session, OvpnRoute.Direct)).value.username)
                assertEquals("AUTH-buena=valor-buena", requests.last().headers[HttpHeaders.Cookie])
            }
        }
    }

    @Test
    fun `the list also tries every session`() = runTest {
        val provider = answeringEach("buena" to (HttpStatusCode.OK to """{"LogicalServers":[]}"""), "vieja" to unauthorized)

        assertEquals(OvpnFetch.Success(emptyList()), provider.servers(sessions("buena", "vieja"), OvpnRoute.Direct))
        assertEquals(listOf<String?>("vieja", "buena"), askedUids())
    }

    @Test
    fun `if no session works it is invalid and nothing of them is shown`() = runTest {
        val session = sessions("una", "otra")
        val result = answeringEach("una" to unauthorized, "otra" to forbidden).credentials(session, OvpnRoute.Direct)

        assertIs<OvpnFetch.InvalidSession>(result)
        assertEquals(2, requests.size)
        assertTrue(listOf("una", "otra", "valor", "AUTH").none { it in "$result $session" }, result.toString())
    }

    @Test
    fun `only a few sessions are tried`() = runTest {
        val uids = (1..20).map { "u$it" }
        val provider = answeringEach(*uids.map { it to unauthorized }.toTypedArray())

        assertIs<OvpnFetch.InvalidSession>(provider.credentials(sessions(*uids.toTypedArray()), OvpnRoute.Direct))
        assertEquals(listOf<String?>("u20", "u19", "u18", "u17"), askedUids())
    }

    @Test
    fun `another failure does not try the next session`() = runTest {
        val broken = answeringEach("a" to unauthorized, "b" to (HttpStatusCode.ServiceUnavailable to ""))
        assertIs<OvpnFetch.UnexpectedAnswer>(broken.credentials(sessions("a", "b"), OvpnRoute.Direct))
        assertEquals(1, requests.size)

        // El 403 de un proxy o un cortafuegos no lleva el código de Proton.
        requests.clear()
        val blocked = answeringEach("a" to unauthorized, "b" to (HttpStatusCode.Forbidden to "<html></html>"))
        assertIs<OvpnFetch.UnexpectedAnswer>(blocked.credentials(sessions("a", "b"), OvpnRoute.Direct))
        assertEquals(1, requests.size)

        var tries = 0
        val offline = provider {
            MockEngine {
                tries++
                throw RuntimeException("connection refused")
            }
        }
        assertIs<OvpnFetch.Unreachable>(offline.credentials(sessions("a", "b"), OvpnRoute.Direct))
        assertEquals(1, tries)
    }

    @Test
    fun `the download prefers the session that brings the user name`() = runTest {
        val anonymous = HttpStatusCode.OK to ovpn.substringAfter('\n')
        val both = answeringEach("buena" to (HttpStatusCode.OK to ovpn), "vieja" to anonymous)
        assertEquals("ana123+b:0", assertIs<OvpnFetch.Success<OvpnFile>>(both.download(server, sessions("buena", "vieja"), OvpnRoute.Direct)).value.username)

        // Si ninguna lo trae, el archivo sigue valiendo.
        val none = answeringEach("caducada" to unauthorized, "vieja" to anonymous)
        assertNull(assertIs<OvpnFetch.Success<OvpnFile>>(none.download(server, sessions("caducada", "vieja"), OvpnRoute.Direct)).value.username)
    }

    @Test
    fun `signing out closes every session even if one is no longer valid`() = runTest {
        for (rejection in listOf(unauthorized, forbidden)) {
            requests.clear()
            val provider = answeringEach("buena" to (HttpStatusCode.OK to """{"Code":1000}"""), "vieja" to rejection)

            assertEquals(OvpnFetch.Success(Unit), provider.signOut(sessions("buena", "vieja"), OvpnRoute.Direct))
            assertEquals(listOf<String?>("vieja", "buena"), askedUids())
            assertTrue(requests.all { it.method == HttpMethod.Delete })
        }
    }

    @Test
    fun `signing out tells a real failure after trying them all`() = runTest {
        val provider = answeringEach("a" to (HttpStatusCode.OK to """{"Code":1000}"""), "b" to (HttpStatusCode.ServiceUnavailable to ""))

        assertIs<OvpnFetch.UnexpectedAnswer>(provider.signOut(sessions("a", "b"), OvpnRoute.Direct))
        assertEquals(2, requests.size)
        assertIs<OvpnFetch.InvalidSession>(provider.signOut(OvpnSession(emptyMap()), OvpnRoute.Direct))
    }
}
