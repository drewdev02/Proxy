package org.uci.proxy.core.vpn.tailscale

import io.ktor.network.selector.SelectorManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.uci.proxy.core.fakes.RecordingLogger
import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.ProxyProfile
import org.uci.proxy.core.model.ProxyProtocol
import org.uci.proxy.core.proxy.ProxyConnectResult
import org.uci.proxy.core.proxy.ProxyConnector
import org.uci.proxy.core.proxy.ProxyConnectors
import org.uci.proxy.core.proxy.ProxyFailure
import org.uci.proxy.core.proxy.ProxyTarget
import org.uci.proxy.core.vpn.ExitContext
import org.uci.proxy.core.vpn.ProxyDialResult
import org.uci.proxy.core.vpn.ProxyDialer
import java.net.InetAddress
import java.net.Socket
import java.util.Base64
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Lo que el proxy local cuenta para explicar un fallo de Tailscale. La librería abre muchas conexiones a la vez y el
 * vigilante del puente lee las cuentas desde otro hilo: ninguna puede perderse.
 */
class LocalConnectProxyTest {
    private val selector = SelectorManager(Dispatchers.IO)
    private val profile = ProxyProfile("p1", "UCI", "proxy.uci.cu", 3128, ProxyProtocol.HTTP, "andrey")

    @AfterTest
    fun closeSelector() = selector.close()

    /** Un proxy del perfil que rechaza siempre las credenciales. */
    private val rejecting = object : ProxyConnector {
        override val protocol = ProxyProtocol.HTTP

        override suspend fun connect(profile: ProxyProfile, password: String, target: ProxyTarget) =
            ProxyConnectResult.Failed(ProxyFailure.AuthRejected)
    }

    @Test
    fun `every rejection of the credentials is counted when many connections fail at once`() = runBlocking {
        val dialer = ProxyDialer(ProxyConnectors(listOf(rejecting)), RecordingLogger())
        val proxy = LocalConnectProxy(
            selector,
            dialer.session(ExitContext(profile, "secreta", AppSettings(nameByIp = false))),
            RecordingLogger(),
            random = { ByteArray(it) { 3 } },
            context = Dispatchers.IO,
        )
        proxy.start()
        val auth = Base64.getEncoder().encodeToString("ts:${proxy.token}".toByteArray())
        // Los clientes, con sus lecturas que bloquean, en hilos propios: en los de Dispatchers.IO dejarían sin hilos al proxy.
        val clients = Executors.newFixedThreadPool(CLIENT_THREADS).asCoroutineDispatcher()
        try {
            coroutineScope {
                repeat(CLIENTS) {
                    launch(clients) {
                        Socket(InetAddress.getLoopbackAddress(), proxy.port).use { socket ->
                            socket.soTimeout = 10_000
                            socket.getOutputStream().write(
                                "CONNECT example.org:443 HTTP/1.1\r\nProxy-Authorization: Basic $auth\r\n\r\n".toByteArray(),
                            )
                            // Contesta 403 y cierra; para entonces ya contó el rechazo.
                            val reply = socket.getInputStream().readBytes().decodeToString()
                            assertTrue(reply.startsWith("HTTP/1.1 403"), "cada cliente recibe el rechazo, no un cierre a secas: «$reply»")
                        }
                    }
                }
            }
        } finally {
            clients.close()
            proxy.close()
        }

        assertEquals(CLIENTS, proxy.authFailures)
        assertEquals(ProxyDialResult.Reason.PROXY_AUTH, proxy.worstFailure)
        assertEquals(0, proxy.connected)
    }

    private companion object {
        const val CLIENTS = 200
        const val CLIENT_THREADS = 32
    }
}
