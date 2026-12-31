package org.uci.proxy.core.ovpn

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.uci.proxy.core.port.OvpnLoginResult
import org.uci.proxy.core.vpn.tailscale.LocalConnectProxy
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * El navegador de la persona, en un proceso y con un perfil temporal propios, manejado por CDP. Del protocolo solo se usa lo
 * imprescindible: abrir la dirección, saber que la página cambió o se cerró, leer las cookies de una dirección y contestar al
 * proxy local.
 */
internal class DesktopLoginBrowser(
    private val executable: String,
    private val profiles: LoginProfileDirs,
    private val background: CoroutineDispatcher,
    private val start: (List<String>) -> BrowserProcess = JvmBrowserProcess::start,
    private val connect: suspend (port: Int, path: String) -> CdpTransport = WebSocketTransport::connect,
) : LoginBrowser {
    override val canUseProxy = true

    private val pages = MutableStateFlow(0)
    override val page: StateFlow<Int> = pages.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + background)
    private val end = CompletableDeferred<OvpnLoginResult>()
    private val firstPage = CompletableDeferred<String>()

    @Volatile private var proxy: LocalConnectProxy? = null

    @Volatile private var profile: Path? = null

    @Volatile private var process: BrowserProcess? = null

    @Volatile private var client: CdpClient? = null

    @Volatile private var session: String? = null

    /** Si la app se cierra a mitad, nadie más llegará a cerrar el navegador. */
    private val onAppExit = Thread {
        process?.stop(graceMs = 0)
        profile?.let(profiles::delete)
    }

    /** El perfil es nuevo en cada inicio, así que no hay nada que vaciar: se borra el propio y los que dejó una app muerta. */
    override suspend fun clear() = withContext(background) {
        profile?.let { dir -> if (!profiles.delete(dir)) throw IOException("El perfil temporal sigue en uso") }
        profile = null
        profiles.deleteOrphans()
    }

    override suspend fun useProxy(proxy: LocalConnectProxy) {
        this.proxy = proxy
    }

    override suspend fun stopUsingProxy() {
        proxy = null
    }

    override suspend fun open(url: String) = withContext(background) {
        val proxy = proxy
        val dir = profiles.create().also { profile = it }
        Files.createDirectory(dir.resolve("Default"))
        Files.writeString(dir.resolve("Default/Preferences"), loginBrowserPreferences(throughProxy = proxy != null))
        Runtime.getRuntime().addShutdownHook(onAppExit)
        val process = start(loginBrowserCommand(executable, dir, proxy?.port)).also { process = it }
        profiles.usedBy(dir, process.id)

        val (port, path) = withTimeoutOrNull(START_TIMEOUT) { awaitEndpoint(dir, process) }
            ?: return@withContext fail("El navegador no arrancó")
        val client = CdpClient(connect(port, path), scope).also { client = it }
        scope.launch { listen(client, process) }
        client.call("Target.setDiscoverTargets") { put("discover", true) }
        val target = withTimeoutOrNull(START_TIMEOUT) { firstPage.await() } ?: return@withContext fail("El navegador no abrió ninguna ventana")
        val session = client.call("Target.attachToTarget") {
            put("targetId", target)
            put("flatten", true)
        }.text("sessionId").also { session = it }
        if (proxy != null) {
            client.call("Fetch.enable", session) {
                // El navegador solo avisa de la autenticación de lo que intercepta: basta con la primera petición, porque
                // luego recuerda la del proxy. `navigate` lo apaga en cuanto carga.
                putJsonArray("patterns") { addJsonObject { put("urlPattern", url.replace(WILDCARD) { "\\${it.value}" }) } }
                put("handleAuthRequests", true)
            }
        }
        // Puede tardar mucho por el proxy, y mientras tanto la persona puede cerrar la ventana.
        scope.launch { navigate(client, session, url, proxy) }
        Unit
    }

    override suspend fun close() = withContext(background) {
        end.complete(OvpnLoginResult.Cancelled)
        process?.let { running ->
            // Cerrarlo por las buenas le deja recoger lo suyo; si no contesta, se mata.
            val asked = client?.let { client ->
                withTimeoutOrNull(CLOSE_TIMEOUT) {
                    try {
                        client.call("Browser.close")
                    } catch (_: CdpException) {
                        // Se cerró antes de contestar, o ya estaba cerrado.
                    }
                }
            }
            running.stop(graceMs = if (asked == null) 0 else EXIT_GRACE_MS)
        }
        client?.close()
        scope.cancel()
        try {
            Runtime.getRuntime().removeShutdownHook(onAppExit)
        } catch (_: IllegalStateException) {
            // La app ya se está cerrando.
        }
        Unit
    }

    override suspend fun awaitEnd(): OvpnLoginResult = end.await()

    override suspend fun cookies(url: String): String? {
        val client = client ?: return null
        val reply = withTimeoutOrNull(COOKIES_TIMEOUT) {
            try {
                client.call("Network.getCookies", session) { putJsonArray("urls") { add(url) } }
            } catch (_: CdpException) {
                null
            }
        }
        return (reply?.get("cookies") as? JsonArray)?.filterIsInstance<JsonObject>()
            ?.joinToString("; ") { "${it.text("name")}=${it.text("value")}" }
    }

    /** El puerto y la ruta que el navegador escribe en su perfil cuando ya atiende. Null si terminó antes. */
    private suspend fun awaitEndpoint(dir: Path, process: BrowserProcess): Pair<Int, String>? {
        while (process.isAlive) {
            val lines = try {
                Files.readAllLines(dir.resolve("DevToolsActivePort"))
            } catch (_: IOException) {
                emptyList()
            }
            val port = lines.getOrNull(0)?.toIntOrNull()
            val path = lines.getOrNull(1)
            if (port != null && port in 1..65535 && path != null && path.startsWith("/devtools/browser/")) return port to path
            delay(POLL)
        }
        return null
    }

    private suspend fun listen(client: CdpClient, process: BrowserProcess) {
        for (event in client.events) {
            val target = event.params["targetInfo"] as? JsonObject
            when (event.method) {
                "Target.targetCreated" -> if (target?.text("type") == "page") target.text("targetId")?.let(firstPage::complete)
                "Target.targetInfoChanged" -> if (target?.text("type") == "page") pages.update { it + 1 }
                // En macOS el programa sigue abierto sin ventanas, así que lo que cuenta es la página.
                "Target.targetDestroyed" -> if (firstPage.isCompleted && event.params.text("targetId") == firstPage.await()) end.complete(OvpnLoginResult.Cancelled)
                "Fetch.requestPaused" -> scope.launch { fetch(client, "Fetch.continueRequest", event) }
                "Fetch.authRequired" -> scope.launch { answer(client, event) }
            }
        }
        // Sin conexión ya no se puede leer nada. Lo normal es que se cerrara el navegador entero.
        withTimeoutOrNull(EXIT_GRACE_MS.milliseconds) { process.awaitExit() } ?: return fail("Se perdió la conexión con el navegador")
        end.complete(OvpnLoginResult.Cancelled)
    }

    /** El usuario y el token son solo para el proxy local. A una web le contesta la persona, en el diálogo del navegador. */
    private suspend fun answer(client: CdpClient, event: CdpEvent) {
        val challenge = event.params["authChallenge"] as? JsonObject
        val fromProxy = challenge?.text("source") == "Proxy"
        val local = proxy?.takeIf { fromProxy && isLocal(challenge.text("origin"), it.port) }
        fetch(client, "Fetch.continueWithAuth", event) {
            putJsonObject("authChallengeResponse") {
                if (local != null) {
                    put("response", "ProvideCredentials")
                    val userInfo = URI(local.url).userInfo
                    put("username", userInfo.substringBefore(':'))
                    put("password", userInfo.substringAfter(':'))
                } else {
                    put("response", if (fromProxy) "CancelAuth" else "Default")
                }
            }
        }
    }

    /** Contesta a la petición detenida de [event]. */
    private suspend fun fetch(client: CdpClient, method: String, event: CdpEvent, params: JsonObjectBuilder.() -> Unit = {}) {
        try {
            client.call(method, event.sessionId) {
                put("requestId", event.params.text("requestId"))
                params()
            }
        } catch (_: CdpException) {
            // La petición ya no existe, o se cerró el navegador.
        }
    }

    private fun isLocal(origin: String?, port: Int): Boolean = origin?.removeSuffix("/") == "http://127.0.0.1:$port"

    private suspend fun navigate(client: CdpClient, session: String?, url: String, proxy: LocalConnectProxy?) {
        val error = try {
            val result = client.call("Page.navigate", session) { put("url", url) }
            if (proxy != null) client.call("Fetch.disable", session)
            result.text("errorText")
        } catch (_: CdpException) {
            // El navegador se cerró; lo cuenta `listen`.
            return
        }
        when {
            // De un certificado no válido avisa el propio navegador, y decide la persona.
            error != null && error != "net::ERR_ABORTED" && !error.startsWith("net::ERR_CERT_") -> fail("No cargó la web: $error")
            // Una política de la organización puede imponer otro proxy, o ninguno, por encima de los argumentos.
            proxy != null && proxy.connected == 0 -> fail("El navegador no usó el proxy del perfil")
        }
    }

    private fun fail(message: String) {
        end.complete(OvpnLoginResult.Failed(message))
    }

    private companion object {

        /** Lo que en un patrón de CDP no es literal. */
        val WILDCARD = Regex("""[*?\\]""")
        val START_TIMEOUT = 30.seconds
        val COOKIES_TIMEOUT = 5.seconds
        val CLOSE_TIMEOUT = 2.seconds
        val POLL = 100.milliseconds
        const val EXIT_GRACE_MS = 5_000L
    }
}
