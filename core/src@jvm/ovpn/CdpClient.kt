package org.uci.proxy.core.ovpn

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Por donde van los mensajes de texto con el navegador. [messages] se cierra con la conexión. */
internal interface CdpTransport {
    val messages: ReceiveChannel<String>

    suspend fun send(text: String)

    fun close()
}

/** Una orden que no se pudo completar. Lleva solo su nombre: la respuesta podría citar una dirección o una cookie. */
internal class CdpException(method: String, code: Int?) : Exception(if (code == null) "$method: conexión cerrada" else "$method: error $code")

/** Un aviso del navegador. Clase normal: su toString no enseña el contenido. */
internal class CdpEvent(val method: String, val params: JsonObject, val sessionId: String?)

/** Lo justo del protocolo de depuración de Chromium (CDP): órdenes con respuesta, y avisos. */
internal class CdpClient(private val transport: CdpTransport, scope: CoroutineScope) {
    private val nextId = AtomicInteger()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject?>>()
    private val received = Channel<CdpEvent>(Channel.UNLIMITED)

    /** En orden, para un solo lector. Se cierra con la conexión. */
    val events: ReceiveChannel<CdpEvent> get() = received

    @Volatile
    private var closed = false

    init {
        scope.launch {
            try {
                for (text in transport.messages) receive(text)
            } finally {
                closed = true
                pending.values.forEach { it.complete(null) }
                received.close()
            }
        }
    }

    suspend fun call(method: String, sessionId: String? = null, params: JsonObjectBuilder.() -> Unit = {}): JsonObject {
        val id = nextId.incrementAndGet()
        val reply = CompletableDeferred<JsonObject?>()
        pending[id] = reply
        try {
            // Se mira después de apuntarse: si se cierra entre medias, quien cierra ya la ve.
            if (closed) throw CdpException(method, null)
            transport.send(
                buildJsonObject {
                    put("id", id)
                    put("method", method)
                    if (sessionId != null) put("sessionId", sessionId)
                    put("params", buildJsonObject(params))
                }.toString(),
            )
            val message = reply.await() ?: throw CdpException(method, null)
            (message["error"] as? JsonObject)?.let { throw CdpException(method, (it["code"] as? JsonPrimitive)?.intOrNull ?: 0) }
            return message["result"] as? JsonObject ?: JsonObject(emptyMap())
        } finally {
            pending -= id
        }
    }

    fun close() = transport.close()

    private fun receive(text: String) {
        val message = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return
        val id = (message["id"] as? JsonPrimitive)?.intOrNull
        if (id != null) {
            pending[id]?.complete(message)
        } else {
            val method = message.text("method") ?: return
            received.trySend(CdpEvent(method, message["params"] as? JsonObject ?: JsonObject(emptyMap()), message.text("sessionId")))
        }
    }
}

internal fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

/** El WebSocket del JDK, que no manda la cabecera `Origin`: con ella, el navegador rechazaría la conexión. */
internal class WebSocketTransport private constructor(private val http: HttpClient) : CdpTransport {
    private val incoming = Channel<String>(Channel.UNLIMITED)
    override val messages: ReceiveChannel<String> get() = incoming
    private val sending = Mutex()
    private lateinit var socket: WebSocket

    // El JDK no admite dos envíos a la vez, ni siquiera si se dejó de esperar al primero.
    override suspend fun send(text: String) = withContext(NonCancellable) {
        sending.withLock {
            try {
                socket.sendText(text, true).await()
            } catch (_: Exception) {
                // La conexión se cerró: quien espera la respuesta se entera por `messages`.
                incoming.close()
            }
            Unit
        }
    }

    override fun close() {
        incoming.close()
        if (::socket.isInitialized) socket.abort()
        http.shutdownNow()
    }

    private inner class Listener : WebSocket.Listener {
        private val partial = StringBuilder()

        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            partial.append(data)
            if (last) {
                incoming.trySend(partial.toString())
                partial.clear()
            }
            webSocket.request(1)
            return null
        }

        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
            incoming.close()
            return null
        }

        override fun onError(webSocket: WebSocket, error: Throwable) {
            incoming.close()
        }
    }

    companion object {
        suspend fun connect(port: Int, path: String): CdpTransport {
            val http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(10)).build()
            val transport = WebSocketTransport(http)
            try {
                transport.socket = http.newWebSocketBuilder().buildAsync(URI("ws://127.0.0.1:$port$path"), transport.Listener()).await()
            } catch (e: Exception) {
                transport.close()
                throw e
            }
            return transport
        }
    }
}
