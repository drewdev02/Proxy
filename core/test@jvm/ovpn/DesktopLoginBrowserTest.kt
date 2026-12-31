package org.uci.proxy.core.ovpn

import io.ktor.network.selector.SelectorManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.fakes.FakeProxyConnector
import org.uci.proxy.core.fakes.FakeTunnelConnection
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
import org.uci.proxy.core.vpn.LocalProxyGateway
import org.uci.proxy.core.vpn.ProxyDialer
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** El navegador del escritorio con un proceso y una conexión de mentira: no hace falta ninguno instalado. */
class DesktopLoginBrowserTest {
    private class FakeProcess : BrowserProcess {
        private val exit = CompletableDeferred<Unit>()
        var stops = 0
        override val id = ProcessId(4_000_000_000, 1)
        override val isAlive get() = !exit.isCompleted

        override suspend fun awaitExit() = exit.await()

        override fun stop(graceMs: Long) {
            stops++
            exit()
        }

        fun exit() {
            exit.complete(Unit)
        }
    }

    /** Un navegador que contesta a cada orden con [reply] y recuerda lo que se le pidió. */
    private inner class FakeCdp : CdpTransport {
        override val messages = Channel<String>(Channel.UNLIMITED)
        val sent = CopyOnWriteArrayList<JsonObject>()
        var reply: suspend (method: String, params: JsonObject) -> String? = { _, _ -> null }

        override suspend fun send(text: String) {
            val message = Json.parseToJsonElement(text).jsonObject
            sent += message
            val method = message.getValue("method").jsonPrimitive.content
            val id = message.getValue("id")
            if (method == "Target.setDiscoverTargets") {
                event("Target.targetCreated", """{"targetInfo":{"targetId":"trabajador","type":"service_worker","url":""}}""")
                event("Target.targetCreated", """{"targetInfo":{"targetId":"T1","type":"page","url":"about:blank"}}""")
            }
            val result = reply(method, message.getValue("params").jsonObject) ?: when (method) {
                "Target.attachToTarget" -> """"result":{"sessionId":"S1"}"""
                "Network.getCookies" -> """"result":{"cookies":[$cookies]}"""
                else -> """"result":{}"""
            }
            messages.trySend("""{"id":$id,$result}""")
        }

        fun event(method: String, params: String) {
            messages.trySend("""{"method":"$method","params":$params,"sessionId":"S1"}""")
        }

        fun methods() = sent.map { it.getValue("method").jsonPrimitive.content }

        fun params(method: String) = sent.first { it.getValue("method").jsonPrimitive.content == method }.getValue("params").jsonObject

        override fun close() {
            messages.close()
        }
    }

    private object NoCatalog : OvpnCatalog {
        override suspend fun servers(session: OvpnSession?, route: OvpnRoute): OvpnFetch<List<OvpnServer>> = error("no se usa")

        override suspend fun credentials(session: OvpnSession?, route: OvpnRoute): OvpnFetch<OvpnCredentials> = error("no se usa")

        override suspend fun download(server: OvpnServer, session: OvpnSession?, route: OvpnRoute): OvpnFetch<OvpnFile> = error("no se usa")
    }

    private val base = Files.createTempDirectory("login")
    private val selector = SelectorManager(Dispatchers.IO)
    private val logger = RecordingLogger()
    private val connector = FakeProxyConnector { ProxyConnectResult.Connected(FakeTunnelConnection().also { it.end() }) }
    private val gateway = LocalProxyGateway(
        ProxyDialer(ProxyConnectors(listOf(connector)), logger),
        selector,
        random = { ByteArray(it) { 7 } },
        logger,
        AppDispatchers(Dispatchers.IO),
    )
    private val access = OvpnAccess.BrowserLogin("https://login.example.org/login", COOKIES_URL, NoCatalog)
    private val profile = OvpnRoute.Profile(
        ProxyProfile("p1", "UCI", "proxy.example.org", 3128, ProxyProtocol.HTTP, "ana"),
        "clave",
        AppSettings(nameByIp = false),
    )

    private val process = FakeProcess()
    private val cdp = FakeCdp()
    private var cookies = ""
    private var command = emptyList<String>()

    /** Lo que hace el navegador al arrancar: por defecto, atender en un puerto. */
    private var onStart: (Path) -> Unit = { Files.writeString(it.resolve("DevToolsActivePort"), "5555\n/devtools/browser/abc") }

    @AfterTest
    fun cleanUp() {
        selector.close()
        base.toFile().deleteRecursively()
    }

    private fun CoroutineScope.signIn(
        dispatcher: CoroutineDispatcher,
        route: OvpnRoute = OvpnRoute.Direct,
        accept: suspend (OvpnSession) -> Boolean,
    ): Deferred<OvpnLoginResult> {
        val browser = DesktopLoginBrowser(
            "navegador",
            LoginProfileDirs(base),
            dispatcher,
            start = { arguments ->
                command = arguments
                onStart(Path.of(arguments.first { it.startsWith("--user-data-dir=") }.substringAfter('=')))
                process
            },
            connect = { port, path ->
                assertEquals(5555 to "/devtools/browser/abc", port to path)
                cdp
            },
        )
        return async { WebLogin(gateway, browser, logger).run(access, route, accept) }
    }

    private fun TestScope.signIn(accept: suspend (OvpnSession) -> Boolean) = signIn(StandardTestDispatcher(testScheduler), accept = accept)

    /** Ni proceso ni archivos, acabe como acabe. */
    private fun assertCleaned() {
        assertFalse(process.isAlive)
        assertEquals(emptyList(), Files.list(base).use { it.toList() })
    }

    private fun cookie(name: String, value: String) = """{"name":"$name","value":"$value","domain":"login.example.org","path":"/api/","httpOnly":true}"""

    @Test
    fun `it opens the login and ends with the accepted cookies`() = runTest {
        val login = signIn { it.cookies["AUTH-uid"] == "va=lor==" }
        delay(2.seconds)
        assertTrue(login.isActive)
        cookies = cookie("Tag", "x") + "," + cookie("AUTH-uid", "va=lor==")

        val session = assertIs<OvpnLoginResult.SignedIn>(login.await()).session

        assertEquals(mapOf("Tag" to "x", "AUTH-uid" to "va=lor=="), session.cookies)
        assertEquals("https://login.example.org/login", cdp.params("Page.navigate").text("url"))
        assertEquals("T1", cdp.params("Target.attachToTarget").text("targetId"))
        assertEquals("""{"urls":["$COOKIES_URL"]}""", cdp.params("Network.getCookies").toString())
        assertContains(cdp.methods(), "Browser.close")
        // Nada de leer la página, su tráfico ni inyectar código.
        val used = setOf("Target.setDiscoverTargets", "Target.attachToTarget", "Page.navigate", "Network.getCookies", "Browser.close")
        assertEquals(used, cdp.methods().toSet())
        assertTrue(logger.entries.none { "va=lor" in it.second })
        assertCleaned()
    }

    @Test
    fun `a change of page asks again`() = runTest {
        cookies = cookie("AUTH-uid", "v")
        var secondFactor = false
        var asked = 0
        val login = signIn {
            asked++
            secondFactor
        }
        delay(600.seconds)
        val before = asked

        secondFactor = true
        cdp.event("Target.targetInfoChanged", """{"targetInfo":{"targetId":"T1","type":"page","url":"https://login.example.org/dentro"}}""")

        assertIs<OvpnLoginResult.SignedIn>(login.await())
        assertEquals(before + 1, asked)
    }

    @Test
    fun `closing the window cancels even if the program stays open`() = runTest {
        val login = signIn { false }
        delay(1.seconds)
        cdp.event("Target.targetDestroyed", """{"targetId":"otra"}""")
        delay(1.seconds)
        assertTrue(login.isActive)

        cdp.event("Target.targetDestroyed", """{"targetId":"T1"}""")

        assertEquals(OvpnLoginResult.Cancelled, login.await())
        assertEquals(1, process.stops)
        assertCleaned()
    }

    @Test
    fun `quitting the browser cancels`() = runTest {
        val login = signIn { false }
        delay(1.seconds)

        cdp.close()
        delay(1.seconds)
        process.exit()

        assertEquals(OvpnLoginResult.Cancelled, login.await())
        assertCleaned()
    }

    @Test
    fun `losing the connection with the browser fails`() = runTest {
        val login = signIn { false }
        delay(1.seconds)

        cdp.close()

        assertIs<OvpnLoginResult.Failed>(login.await())
        assertCleaned()
    }

    @Test
    fun `cancelling closes the browser`() = runTest {
        cookies = cookie("AUTH-uid", "v")
        val login = signIn { awaitCancellation() }
        delay(3.seconds)

        login.cancelAndJoin()

        assertContains(cdp.methods(), "Browser.close")
        assertCleaned()
    }

    @Test
    fun `cancelling while it starts closes the browser`() = runTest {
        onStart = {}
        val login = signIn { true }
        delay(3.seconds)

        login.cancelAndJoin()

        assertEquals(1, process.stops)
        assertCleaned()
    }

    @Test
    fun `a browser that dies or never answers at startup fails`() = runTest {
        onStart = {}
        assertIs<OvpnLoginResult.Failed>(signIn { true }.await())
        assertCleaned()

        onStart = { process.exit() }
        assertIs<OvpnLoginResult.Failed>(signIn { true }.await())
        assertCleaned()
    }

    @Test
    fun `a browser that cannot be launched fails without telling its path`() = runTest {
        onStart = { throw IOException("Cannot run program navegador") }

        val result = assertIs<OvpnLoginResult.Failed>(signIn { true }.await())

        assertFalse("navegador" in result.message)
        assertEquals(emptyList(), Files.list(base).use { it.toList() })
    }

    @Test
    fun `a bad certificate is left to the browser`() = runTest {
        cdp.reply = { method, _ -> if (method == "Page.navigate") """"result":{"errorText":"net::ERR_CERT_AUTHORITY_INVALID"}""" else null }
        val login = signIn { false }
        delay(5.seconds)
        assertTrue(login.isActive)
        login.cancelAndJoin()
        assertCleaned()
    }

    @Test
    fun `a network error of the first page fails`() = runTest {
        cdp.reply = { method, _ -> if (method == "Page.navigate") """"result":{"errorText":"net::ERR_NAME_NOT_RESOLVED"}""" else null }

        assertContains(assertIs<OvpnLoginResult.Failed>(signIn { false }.await()).message, "ERR_NAME_NOT_RESOLVED")
        assertCleaned()
    }

    @Test
    fun `an error of the browser does not show what it says`() = runTest {
        cdp.reply = { method, _ -> if (method == "Target.attachToTarget") """"error":{"code":-32000,"message":"AUTH-uid=secreto"}""" else null }

        val result = assertIs<OvpnLoginResult.Failed>(signIn { true }.await())

        assertFalse("secreto" in result.message || logger.entries.any { "secreto" in it.second })
        assertFalse("secreto" in CdpEvent("x", JsonObject(emptyMap()), "secreto").toString())
        assertCleaned()
    }

    /** Lo que haría el navegador al abrir la dirección: conectar con el proxy, que le pide autenticación. */
    private suspend fun loadThroughProxy(): String {
        val port = command.first { it.startsWith("--proxy-server=") }.substringAfterLast(':')
        cdp.event("Fetch.authRequired", """{"requestId":"web","authChallenge":{"source":"Server","origin":"http://127.0.0.1:$port","scheme":"basic","realm":"tsbridge"}}""")
        cdp.event("Fetch.authRequired", """{"requestId":"ajeno","authChallenge":{"source":"Proxy","origin":"http://proxy.example.org:3128","scheme":"basic","realm":"tsbridge"}}""")
        cdp.event("Fetch.authRequired", """{"requestId":"local","authChallenge":{"source":"Proxy","origin":"http://127.0.0.1:$port","scheme":"basic","realm":"tsbridge"}}""")
        val answers = withTimeout(10.seconds) {
            while (answers().size < 3) delay(20)
            answers()
        }
        val auth = answers.getValue("local").run { Base64.getEncoder().encodeToString("${text("username")}:${text("password")}".toByteArray()) }
        return Socket(InetAddress.getLoopbackAddress(), port.toInt()).use {
            it.soTimeout = 10_000
            it.getOutputStream().write("CONNECT login.example.org:443 HTTP/1.1\r\nProxy-Authorization: Basic $auth\r\n\r\n".toByteArray())
            it.getInputStream().bufferedReader().readLine()
        }
    }

    private fun answers() = cdp.sent.filter { it.getValue("method").jsonPrimitive.content == "Fetch.continueWithAuth" }
        .map { it.getValue("params").jsonObject }
        .associate { it.text("requestId") to it.getValue("authChallengeResponse").jsonObject }

    @Test
    fun `only the local proxy gets the token and it is not in the command line`() = runBlocking {
        cookies = cookie("AUTH-uid", "v")
        val loaded = CompletableDeferred<String>()
        cdp.reply = { method, _ ->
            if (method == "Page.navigate") loaded.complete(loadThroughProxy())
            null
        }
        val login = signIn(Dispatchers.IO, profile) { loaded.isCompleted }

        assertIs<OvpnLoginResult.SignedIn>(withTimeout(30.seconds) { login.await() })

        assertContains(loaded.await(), "200")
        val answers = answers()
        assertEquals(listOf("Default", "CancelAuth", "ProvideCredentials"), listOf("web", "ajeno", "local").map { answers.getValue(it).text("response") })
        val token = answers.getValue("local").text("password")!!
        assertTrue(answers.filterKeys { it != "local" }.values.none { token in it.toString() })
        assertTrue(command.none { token in it || "clave" in it })
        assertTrue(logger.entries.none { token in it.second })
        assertEquals("true", cdp.params("Fetch.enable").text("handleAuthRequests"))
        assertCleaned()
    }

    @Test
    fun `a browser that ignores the proxy fails`() = runBlocking {
        val result = withTimeout(30.seconds) { signIn(Dispatchers.IO, profile) { false }.await() }

        assertContains(assertIs<OvpnLoginResult.Failed>(result).message, "no usó el proxy")
        assertCleaned()
    }

    @Test
    fun `without a browser it is not available and with two at once the second fails`() = runTest {
        val dispatchers = AppDispatchers(StandardTestDispatcher(testScheduler))
        val none = DesktopOvpnLogin(gateway, logger, dispatchers, findBrowser = { null }, browser = { error("no se abre nada") })
        assertFalse(none.available)
        assertIs<OvpnLoginResult.Failed>(none.signIn(access, OvpnRoute.Direct) { true })

        val login = DesktopOvpnLogin(gateway, logger, dispatchers, findBrowser = { "navegador" }) { executable ->
            DesktopLoginBrowser(executable, LoginProfileDirs(base), dispatchers.background, start = {
                onStart(Path.of(it.first { a -> a.startsWith("--user-data-dir=") }.substringAfter('=')))
                process
            }, connect = { _, _ -> cdp })
        }
        assertTrue(login.available)
        val first = async { login.signIn(access, OvpnRoute.Direct) { false } }
        delay(1.seconds)
        assertIs<OvpnLoginResult.Failed>(login.signIn(access, OvpnRoute.Direct) { true })
        assertTrue(first.isActive)
        first.cancelAndJoin()
        assertCleaned()
    }

    private companion object {
        const val COOKIES_URL = "https://login.example.org/api/"
    }
}
