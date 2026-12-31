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
}
