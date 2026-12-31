package org.uci.proxy.core.ovpn

import io.ktor.network.selector.SelectorManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.fakes.FakeProxyConnector
import org.uci.proxy.core.fakes.RecordingLogger
import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.port.OvpnAccess
import org.uci.proxy.core.port.OvpnCatalog
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnFile
import org.uci.proxy.core.port.OvpnLoginResult
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.OvpnSession
import org.uci.proxy.core.proxy.ProxyConnectResult
import org.uci.proxy.core.proxy.ProxyConnectors
import org.uci.proxy.core.proxy.ProxyFailure
import org.uci.proxy.core.vpn.LocalProxyGateway
import org.uci.proxy.core.vpn.ProxyDialer
import org.uci.proxy.core.vpn.tailscale.LocalConnectProxy
import java.net.InetAddress
import java.net.Socket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Cuándo se pregunta si hay sesión y cómo termina, con un navegador de mentira. */
class WebLoginTest {
    private class FakeBrowser(override val canUseProxy: Boolean = true) : LoginBrowser {
        val steps = mutableListOf<String>()
        val end = CompletableDeferred<OvpnLoginResult>()
        var header: String? = null
        var failOn: String? = null
        var onProxy: suspend (LocalConnectProxy) -> Unit = {}
        override val page = MutableStateFlow(0)

        private fun step(name: String) {
            steps += name
            if (failOn == name) error("secreto en el mensaje")
        }

        override suspend fun clear() = step("clear")

        override suspend fun useProxy(proxy: LocalConnectProxy) {
            step("proxy")
            onProxy(proxy)
        }

        override suspend fun stopUsingProxy() = step("noProxy")

        override suspend fun open(url: String) = step("open")

        override suspend fun close() = step("close")

        override suspend fun awaitEnd() = end.await()

        override suspend fun cookies(url: String) = header.takeIf { url == COOKIES_URL }
    }

    /** Un [accept] que recuerda cuándo se le preguntó y falla si se le pregunta dos veces a la vez. */
    private class Asked(private val scope: TestScope, private val valid: () -> Boolean) {
        val times = mutableListOf<Long>()
        private var busy = false

        suspend fun accept(@Suppress("unused") session: OvpnSession): Boolean {
            assertFalse(busy, "dos preguntas a la vez")
            busy = true
            times += scope.testScheduler.currentTime
            delay(2.seconds)
            busy = false
            return valid()
        }
    }

    private object NoCatalog : OvpnCatalog {
        override suspend fun servers(session: OvpnSession?, route: OvpnRoute): OvpnFetch<List<OvpnServer>> = error("no se usa")

        override suspend fun credentials(session: OvpnSession?, route: OvpnRoute): OvpnFetch<OvpnCredentials> = error("no se usa")

        override suspend fun download(server: OvpnServer, session: OvpnSession?, route: OvpnRoute): OvpnFetch<OvpnFile> = error("no se usa")
    }

    private val selector = SelectorManager(Dispatchers.IO)
    private val logger = RecordingLogger()
    private val connector = FakeProxyConnector { ProxyConnectResult.Failed(ProxyFailure.AuthRejected) }
    private val gateway = LocalProxyGateway(
        ProxyDialer(ProxyConnectors(listOf(connector)), logger),
        selector,
        random = { ByteArray(it) { 7 } },
        logger,
        AppDispatchers(Dispatchers.IO),
    )
    private val browser = FakeBrowser()
    private val access = OvpnAccess.BrowserLogin("https://login.example.org/login", COOKIES_URL, NoCatalog)
    private val profile = OvpnRoute.Profile(
        ProxyProfile("p1", "UCI", "proxy.example.org", 3128, ProxyProtocol.HTTP, "ana"),
        "clave",
        AppSettings(nameByIp = false),
    )

    @AfterTest
    fun closeSelector() = selector.close()

    private fun CoroutineScope.signIn(route: OvpnRoute = OvpnRoute.Direct, accept: suspend (OvpnSession) -> Boolean): Deferred<OvpnLoginResult> =
        async { WebLogin(gateway, browser, logger).run(access, route, accept) }

    private fun assertCleaned() = assertEquals(listOf("clear", "open", "close", "clear"), browser.steps)

    @Test
    fun `without cookies nobody is asked`() = runTest {
        val asked = Asked(this) { true }
        val login = signIn(accept = asked::accept)
        delay(10.minutes)
        browser.page.value++
        delay(10.minutes)

        assertTrue(asked.times.isEmpty())
        login.cancelAndJoin()
    }

    @Test
    fun `a cookie is not a session until it is accepted`() = runTest {
        browser.header = "AUTH-uid=previa"
        val login = signIn { it.cookies["AUTH-uid"] == "buena" }
        delay(1.minutes)
        assertTrue(login.isActive)

        browser.header = "otra=1; AUTH-uid=buena"

        val session = assertIs<OvpnLoginResult.SignedIn>(login.await()).session
        assertEquals(mapOf("otra" to "1", "AUTH-uid" to "buena"), session.cookies)
        assertCleaned()
    }

    @Test
    fun `the same cookies are asked again after navigating`() = runTest {
        browser.header = "AUTH-uid=v"
        var secondFactor = false
        val asked = Asked(this) { secondFactor }
        val login = signIn(accept = asked::accept)
        delay(20.minutes)
        val before = asked.times.size

        secondFactor = true
        browser.page.value++

        assertIs<OvpnLoginResult.SignedIn>(login.await())
        assertEquals(before + 1, asked.times.size)
    }

    @Test
    fun `the same cookies are asked again a few times without navigating`() = runTest {
        browser.header = "AUTH-uid=v"
        val asked = Asked(this) { false }
        val login = signIn(accept = asked::accept)
        delay(24.minutes)

        assertEquals(4, asked.times.size)
        val gaps = asked.times.zipWithNext { a, b -> b - a }
        assertEquals(gaps.sorted(), gaps, "cada vez más separadas")
        login.cancelAndJoin()
    }

    @Test
    fun `a page that never stops changing does not flood the service`() = runTest {
        browser.header = "AUTH-uid=v"
        val asked = Asked(this) { false }
        val login = signIn(accept = asked::accept)
        repeat(3600) {
            delay(1.seconds)
            browser.page.value++
            browser.header = "AUTH-uid=v; contador=$it"
        }

        assertTrue(asked.times.zipWithNext().all { (a, b) -> b - a >= 5_000 })
        assertTrue(asked.times.size < 140, "${asked.times.size} preguntas en una hora")
        login.cancelAndJoin()
    }

    @Test
    fun `closing the page cancels even while asking`() = runTest {
        browser.header = "AUTH-uid=v"
        val login = signIn { awaitCancellation() }
        runCurrent()

        browser.end.complete(OvpnLoginResult.Cancelled)

        assertEquals(OvpnLoginResult.Cancelled, login.await())
        assertCleaned()
    }

    @Test
    fun `cancelling the caller closes the page and clears it`() = runTest {
        val login = signIn { false }
        runCurrent()

        login.cancelAndJoin()

        assertTrue(login.isCancelled)
        assertCleaned()
    }

    @Test
    fun `a page that cannot be shown fails and is cleared`() = runTest {
        browser.end.complete(OvpnLoginResult.Failed("x"))

        assertEquals(OvpnLoginResult.Failed("x"), signIn { false }.await())
        assertCleaned()
    }

    @Test
    fun `failing to ask does not lose the login and its message is not logged`() = runTest {
        browser.header = "AUTH-uid=v"
        var online = false
        val login = signIn { if (online) true else error("AUTH-uid=v") }
        delay(1.seconds)

        online = true

        assertIs<OvpnLoginResult.SignedIn>(login.await())
        assertTrue(logger.entries.isNotEmpty() && logger.entries.none { "AUTH" in it.second })
        assertCleaned()
    }

    @Test
    fun `an exception of the browser fails without its message and is cleared`() = runTest {
        browser.failOn = "open"

        val result = assertIs<OvpnLoginResult.Failed>(signIn { true }.await())

        assertFalse("secreto" in result.message)
        assertCleaned()
    }

    @Test
    fun `it does not open what it could not clear`() = runTest {
        browser.failOn = "clear"

        assertIs<OvpnLoginResult.Failed>(signIn { true }.await())
        assertFalse("open" in browser.steps)
    }

    @Test
    fun `failing to close does not prevent clearing nor removing the proxy`() = runBlocking {
        browser.failOn = "close"
        browser.end.complete(OvpnLoginResult.Cancelled)

        assertEquals(OvpnLoginResult.Cancelled, signIn(profile) { false }.await())
        assertEquals(listOf("proxy", "clear", "open", "close", "clear", "noProxy"), browser.steps)
        assertTrue(logger.entries.none { "secreto" in it.second })
    }

    @Test
    fun `an old WebView fails with a profile instead of going out another way`() = runTest {
        val old = FakeBrowser(canUseProxy = false)

        val result = WebLogin(gateway, old, logger).run(access, profile) { true }

        assertIs<OvpnLoginResult.Failed>(result)
        assertTrue(old.steps.isEmpty())
    }

    @Test
    fun `a proxy that cannot be set never opens the page`() = runBlocking {
        browser.failOn = "proxy"

        assertIs<OvpnLoginResult.Failed>(signIn(profile) { true }.await())
        assertEquals(listOf("proxy", "noProxy"), browser.steps)
    }

    @Test
    fun `without a profile the proxy is not touched`() = runTest {
        browser.header = "AUTH-uid=v"

        assertIs<OvpnLoginResult.SignedIn>(signIn { true }.await())
        assertCleaned()
    }

    @Test
    fun `the failure tells what the proxy of the profile answered`() = runBlocking {
        var port = 0
        browser.onProxy = { local ->
            port = local.port
            // Lo que haría el WebView, con el usuario y el token de la dirección.
            val auth = java.util.Base64.getEncoder().encodeToString(java.net.URI(local.url).userInfo.toByteArray())
            withTimeout(10.seconds) {
                async(Dispatchers.IO) {
                    Socket(InetAddress.getLoopbackAddress(), local.port).use {
                        it.getOutputStream().write("CONNECT login.example.org:443 HTTP/1.1\r\nProxy-Authorization: Basic $auth\r\n\r\n".toByteArray())
                        it.getInputStream().readBytes()
                    }
                }.await()
            }
            browser.end.complete(OvpnLoginResult.Failed("No cargó"))
        }

        val result = assertIs<OvpnLoginResult.Failed>(signIn(profile) { true }.await())

        assertTrue("rechazó sus credenciales" in result.message, result.message)
        // El selector de Ktor suelta el puerto en su siguiente vuelta, poco después de cerrar.
        val closed = withTimeoutOrNull(5.seconds) {
            while (runCatching { Socket(InetAddress.getLoopbackAddress(), port).close() }.isSuccess) delay(50)
        }
        assertTrue(closed != null, "el proxy local sigue abierto")
    }

    @Test
    fun `only https is opened`() = runTest {
        val plain = OvpnAccess.BrowserLogin("http://login.example.org/", COOKIES_URL, NoCatalog)

        assertIs<OvpnLoginResult.Failed>(WebLogin(gateway, browser, logger).run(plain, OvpnRoute.Direct) { true })
        assertTrue(browser.steps.isEmpty())
    }

    @Test
    fun `the cookie header is read by name`() {
        assertEquals(emptyMap(), parseCookieHeader(null))
        assertEquals(emptyMap(), parseCookieHeader(""))
        assertEquals(emptyMap(), parseCookieHeader(" ; sin valor;=x"))
        assertEquals(mapOf("a" to "b=c==", "d" to "", "e" to "f"), parseCookieHeader("a=b=c==; d=;e=f"))
        assertEquals(mapOf("a" to "ruta larga"), parseCookieHeader("a=ruta larga; a=raíz"))
    }

    private companion object {
        const val COOKIES_URL = "https://login.example.org/api/"
    }
}
