package org.uci.proxy.ovpn

import kotlinx.coroutines.runBlocking
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.uci.proxy.core.fakes.InMemoryKeyValueStore
import org.uci.proxy.core.fakes.RecordingLogger
import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.port.KeyValueStore
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.di.appModules
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** El cliente HTTP real de la plataforma saliendo por el proxy de un perfil: uno local que nunca abre el túnel. */
class OvpnProxyRouteTest {
    private val overrides = module {
        single<Logger> { RecordingLogger() }
        single<KeyValueStore> { InMemoryKeyValueStore() }
    }
    private val provider = koinApplication { modules(appModules + overrides) }.koin.get<ProtonOvpnProvider>()
    private val asked = CopyOnWriteArrayList<String>()

    private fun download(proxyPort: Int): OvpnFetch<*> {
        val profile = ProxyProfile("p1", "Pruebas", "127.0.0.1", proxyPort, ProxyProtocol.HTTP, "ana")
        return runBlocking {
            provider.download(OvpnServer("a", "US-FREE#1", "US"), session = null, OvpnRoute.Profile(profile, "inventada", AppSettings()))
        }
    }

    /** Pide el archivo por un proxy que contesta siempre [reply]. */
    private fun downloadAnswering(reply: String): OvpnFetch<*> = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { server ->
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        client.use {
                            val lines = generateSequence(it.getInputStream().bufferedReader()::readLine).takeWhile(String::isNotEmpty).toList()
                            asked += lines.first()
                            it.getOutputStream().write("HTTP/1.1 $reply\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                    }
                }
            }
        }
        download(server.localPort)
    }

    @Test
    fun `rejected credentials of the profile are told apart`() {
        assertIs<OvpnFetch.ProxyAuthFailed>(downloadAnswering("407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"x\""))
        // Llegó hasta el proxy del perfil: el cliente HTTP se autenticó en el proxy local.
        assertEquals("CONNECT account.protonvpn.com:443 HTTP/1.1", asked.first())
    }

    @Test
    fun `a site blocked by the policy of the proxy is told apart`() {
        assertIs<OvpnFetch.BlockedByProxy>(downloadAnswering("403 Forbidden"))
    }

    @Test
    fun `a proxy that cannot be reached is unreachable`() {
        val closed = ServerSocket(0).use { it.localPort }

        assertIs<OvpnFetch.Unreachable>(download(closed))
    }
}
