package org.uci.proxy.core.ovpn

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import io.ktor.network.selector.SelectorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.put
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.fakes.ConsoleLogger
import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.net.KtorTcpConnector
import org.uci.proxy.core.platform.JavaSecureRandomBytes
import org.uci.proxy.core.platform.JvmPlatformInfo
import org.uci.proxy.core.port.OvpnAccess
import org.uci.proxy.core.port.OvpnCatalog
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnFile
import org.uci.proxy.core.port.OvpnLoginResult
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.OvpnSession
import org.uci.proxy.core.proxy.HttpConnectConnector
import org.uci.proxy.core.proxy.NtlmAuthScheme
import org.uci.proxy.core.proxy.ProxyConnectors
import org.uci.proxy.core.vpn.LocalProxyGateway
import org.uci.proxy.core.vpn.ProxyDialer
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Con un navegador de verdad, que se abre en la pantalla. Solo corre si `LOGIN_BROWSER` dice cuál: su ruta, o `auto` para el
 * que encontraría la app. La web es local; con `LOGIN_PROTON=1` se abre además la de Proton, sin escribir nada en ella: hay
 * medio minuto para mirarla y cerrar la ventana.
 */
class DesktopLoginLiveTest {
    private object NoCatalog : OvpnCatalog {
        override suspend fun servers(session: OvpnSession?, route: OvpnRoute): OvpnFetch<List<OvpnServer>> = error("no se usa")

        override suspend fun credentials(session: OvpnSession?, route: OvpnRoute): OvpnFetch<OvpnCredentials> = error("no se usa")

        override suspend fun download(server: OvpnServer, session: OvpnSession?, route: OvpnRoute): OvpnFetch<OvpnFile> = error("no se usa")
    }

    private val executable = when (val wanted = System.getenv("LOGIN_BROWSER")) {
        "auto" -> findLoginBrowser(JvmPlatformInfo.fromSystemProperties().kind) ?: error("No hay navegador")
        else -> wanted
    }

    /** La web de prueba: entra sola a los dos segundos y completa el segundo factor a los cuatro. */
    private class Site(dir: Path) : AutoCloseable {
        val requests = CopyOnWriteArrayList<String>()
        private val threads = Executors.newCachedThreadPool()
        private val stun = DatagramSocket().apply { soTimeout = 1 }

        @Volatile
        var valid = false
        private val keys = KeyStore.getInstance("PKCS12").apply {
            val file = dir.resolve("web.p12")
            val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString()
            val made = ProcessBuilder(
                keytool, "-genkeypair", "-alias", "web", "-keyalg", "RSA", "-dname", "CN=$HOST", "-ext", "SAN=dns:$HOST",
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", PASSWORD,
            ).inheritIO().start().waitFor()
            check(made == 0) { "keytool falló" }
            Files.newInputStream(file).use { load(it, PASSWORD.toCharArray()) }
        }

        /** Para que el navegador acepte este certificado y ninguno más. */
        val pin: String = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(keys.getCertificate("web").publicKey.encoded))

        private val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, PASSWORD.toCharArray()) }
            httpsConfigurator = HttpsConfigurator(SSLContext.getInstance("TLS").apply { init(factory.keyManagers, null, null) })
            // Una conexión que el navegador deje a medias no puede parar a las demás.
            executor = threads
            createContext("/", ::answer)
            start()
        }
        val port: Int get() = server.address.port

        private fun answer(exchange: HttpExchange) = exchange.use {
            val path = it.requestURI.toString()
            requests += "$path cookie=${it.requestHeaders.getFirst("Cookie")}"
            if (path == "/api/auth") it.responseHeaders.add("Set-Cookie", "AUTH-uid=va=lor==; Path=/api/; HttpOnly; Secure")
            if (path == "/api/2fa") valid = true
            val body = if (path == "/login") PAGE.replace("STUN", "${lanAddress()}:${stun.localPort}").toByteArray() else "ok".toByteArray()
            it.responseHeaders.add("Content-Type", "text/html")
            it.sendResponseHeaders(200, body.size.toLong())
            it.responseBody.write(body)
        }

        /** Si WebRTC mandó algo por UDP sin pasar por el proxy. */
        fun gotUdp(): Boolean = try {
            stun.receive(DatagramPacket(ByteArray(1500), 1500))
            true
        } catch (_: SocketTimeoutException) {
            false
        }

        private fun lanAddress() = NetworkInterface.networkInterfaces().filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses() }
            .filter { it.address.size == 4 }.findFirst().map(InetAddress::getHostAddress).orElse("127.0.0.1")

        override fun close() {
            server.stop(0)
            threads.shutdownNow()
            stun.close()
        }
    }

    private inner class Stage(private val site: Site, private val base: Path) {
        private val selector = SelectorManager(Dispatchers.IO)
        private val random = JavaSecureRandomBytes()
        private val gateway = LocalProxyGateway(
            ProxyDialer(ProxyConnectors(listOf(HttpConnectConnector(KtorTcpConnector(selector, AppDispatchers(Dispatchers.IO)), listOf(NtlmAuthScheme(random, kotlin.time.Clock.System))))), ConsoleLogger()),
            selector,
            random,
            ConsoleLogger(),
            AppDispatchers(Dispatchers.IO),
        )
        lateinit var process: BrowserProcess
        lateinit var command: List<String>
        var endpoint: Pair<Int, String>? = null

        fun CoroutineScope.signIn(url: String, route: OvpnRoute = OvpnRoute.Direct, accept: suspend (OvpnSession) -> Boolean): Deferred<OvpnLoginResult> {
            val browser = DesktopLoginBrowser(
                executable!!,
                LoginProfileDirs(base),
                Dispatchers.IO,
                start = {
                    command = it
                    JvmBrowserProcess.start(it + "--ignore-certificate-errors-spki-list=${site.pin}").also { started -> process = started }
                },
                connect = { port, path ->
                    endpoint = port to path
                    WebSocketTransport.connect(port, path)
                },
            )
            return async { WebLogin(gateway, browser, ConsoleLogger()).run(OvpnAccess.BrowserLogin(url, url.substringBeforeLast('/') + "/api/", NoCatalog), route, accept) }
        }

        /** Ni procesos con este perfil ni el propio perfil. */
        fun assertCleaned() {
            assertFalse(process.isAlive)
            val dir = command.first { it.startsWith("--user-data-dir=") }.substringAfter('=')
            val left = ProcessHandle.allProcesses().filter { handle -> handle.info().commandLine().map { dir in it }.orElse(false) }.toList()
            assertEquals(emptyList(), left.map { it.pid() })
            assertEquals(emptyList(), Files.list(base).use { it.toList() })
        }
    }

    private fun live(block: suspend CoroutineScope.(Site, Stage) -> Unit) {
        if (executable == null) return
        val keys = Files.createTempDirectory("web")
        val base = Files.createTempDirectory("perfiles")
        try {
            Site(keys).use { site -> runBlocking { block(site, Stage(site, base)) } }
        } finally {
            keys.toFile().deleteRecursively()
            base.toFile().deleteRecursively()
        }
    }

    @Test
    fun `it signs in without a proxy`() = live { site, stage ->
        val seen = CopyOnWriteArrayList<Set<String>>()
        val result = withTimeout(60.seconds) {
            with(stage) {
                signIn("https://$HOST:${site.port}/login") {
                    seen += it.cookies.keys
                    site.valid
                }.await()
            }
        }

        assertEquals(mapOf("AUTH-uid" to "va=lor=="), assertIs<OvpnLoginResult.SignedIn>(result).session.cookies)
        assertTrue(seen.size >= 2, "la cookie estaba antes de valer: $seen")
        println("Peticiones: ${site.requests}\nWebRTC por UDP sin proxy: ${site.gotUdp()}")
        stage.assertCleaned()
    }

    @Test
    fun `it signs in through the NTLM proxy and by no other way`() = live { site, stage ->
        withNtlmProxy(site.port) { port ->
            // Nadie escucha en el puerto de esta dirección: solo se llega si el proxy la lleva a la web de prueba.
            val url = "https://$HOST:${freePort()}/login"
            val good = OvpnRoute.Profile(ProxyProfile("p", "p", "127.0.0.1", port, ProxyProtocol.HTTP, "andrey"), "secreta7", AppSettings())
            val result = withTimeout(30.seconds) { with(stage) { signIn(url, good) { site.valid }.await() } }

            assertIs<OvpnLoginResult.SignedIn>(result, "$result")
            assertFalse(site.gotUdp(), "WebRTC salió sin pasar por el proxy")
            stage.assertCleaned()

            val bad = OvpnRoute.Profile(good.proxy, "mala", AppSettings())
            val failure = assertIs<OvpnLoginResult.Failed>(withTimeout(60.seconds) { with(stage) { signIn(url, bad) { true }.await() } })
            assertContains(failure.message, "rechazó sus credenciales")
            stage.assertCleaned()
        }
    }

    @Test
    fun `closing the page or cancelling closes the browser`() = live { site, stage ->
        with(stage) {
            val closed = signIn("https://$HOST:${site.port}/login") { false }
            delay(6.seconds)
            val (port, path) = endpoint!!
            val other = CdpClient(WebSocketTransport.connect(port, path), this@live)
            other.call("Target.setDiscoverTargets") { put("discover", true) }
            var target: String? = null
            for (event in other.events) {
                val info = event.params["targetInfo"] as? kotlinx.serialization.json.JsonObject ?: continue
                if (info.text("type") == "page" && HOST in info.text("url").orEmpty()) {
                    target = info.text("targetId")
                    break
                }
            }
            other.call("Target.closeTarget") { put("targetId", target) }
            assertEquals(OvpnLoginResult.Cancelled, withTimeout(20.seconds) { closed.await() })
            other.close()
            assertCleaned()

            val cancelled = signIn("https://$HOST:${site.port}/login") { false }
            delay(5.seconds)
            withTimeout(20.seconds) { cancelled.cancelAndJoin() }
            assertCleaned()
        }
    }

    @Test
    fun `the page of Proton loads`() {
        if (System.getenv("LOGIN_PROTON") != "1") return
        live { _, stage ->
            with(stage) {
                val names = CopyOnWriteArrayList<Set<String>>()
                val login = signIn(ProtonApi.LOGIN_URL) {
                    names += it.cookies.keys.map { name -> name.substringBefore('-') }.toSet()
                    false
                }
                delay(3.seconds)
                println("PID del navegador: ${process.id.pid}")
                val result = withTimeoutOrNull(40.seconds) { login.await() }
                println("Resultado: $result, cookies: $names")
                login.cancelAndJoin()
                assertTrue(names.any { "AUTH" in it })
                assertCleaned()
            }
        }
    }

    private suspend fun withNtlmProxy(target: Int, block: suspend (Int) -> Unit) {
        val script = listOf("tools/test_proxy.py", "../tools/test_proxy.py").map(::File).first { it.exists() }
        val port = freePort()
        val proxy = ProcessBuilder("python3", script.path, "--port", "$port", "--auth", "ntlm", "--upstream", "--redirect", "127.0.0.1:$target")
            .inheritIO().start()
        try {
            delay(1.seconds)
            block(port)
        } finally {
            proxy.destroy()
        }
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private companion object {
        // Todo lo que acaba en `.localhost` es este equipo para el navegador, sin DNS.
        const val HOST = "login.prueba.localhost"
        const val PASSWORD = "de-prueba"
        const val PAGE = """<!doctype html><title>Prueba</title><h1>Web de prueba</h1><script>
            const pc = new RTCPeerConnection({iceServers: [{urls: 'stun:STUN'}]});
            pc.createDataChannel('x'); pc.createOffer().then(o => pc.setLocalDescription(o));
            fetch('/api/info?webdriver=' + navigator.webdriver);
            setTimeout(() => fetch('/api/auth'), 2000);
            setTimeout(() => fetch('/api/2fa').then(() => history.pushState({}, '', '/dentro')), 4000);
        </script>"""
    }
}
