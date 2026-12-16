package org.uci.proxy.core.port

import org.uci.proxy.core.model.LocalDnsConfig
import org.uci.proxy.core.model.NetFailure


/** Una conexión TCP abierta. Las implementaciones lanzan [TcpException] ante cualquier fallo de red. */
interface TcpConnection {
    /** Lee hasta [maxBytes]. Devuelve null cuando el otro extremo cerró. */
    suspend fun read(maxBytes: Int = DEFAULT_READ_SIZE): ByteArray?

    suspend fun write(bytes: ByteArray)

    /**
     * Cierra solo el sentido de envío: el otro extremo ve el fin de los datos, pero aún puede responder.
     * Hace falta para retransmitir fielmente un cierre a medias de la app.
     */
    suspend fun shutdownOutput()

    fun close()

    companion object {
        const val DEFAULT_READ_SIZE = 8192
    }
}

fun interface TcpConnector {
    /** @throws TcpException si no se puede resolver el nombre o establecer la conexión. */
    suspend fun connect(host: String, port: Int): TcpConnection
}

/** Un fallo de red. El mensaje es para el registro; [kind] es lo que la interfaz cuenta. */
class TcpException(val kind: NetFailure, message: String, cause: Throwable? = null) : Exception(message, cause)

/** Bytes aleatorios de calidad criptográfica, del generador del sistema. */
fun interface RandomBytes {
    fun next(size: Int): ByteArray
}

/** Lee el DNS de la red real. Cada plataforma lo hace a su manera; si no puede, devuelve [LocalDnsConfig.NONE]. */
fun interface LocalDnsSource {
    suspend fun read(): LocalDnsConfig

    companion object {
        val None = LocalDnsSource { LocalDnsConfig.NONE }
    }
}

/** Manda una consulta DNS por UDP a un servidor y espera su respuesta. */
fun interface DnsTransport {
    /** @return la respuesta, o null si no llegó a tiempo o falló el envío. */
    suspend fun exchange(server: String, query: ByteArray, timeoutMs: Long): ByteArray?

    companion object {
        /** Sin forma de consultar: nunca hay respuesta. */
        val None = DnsTransport { _, _, _ -> null }
    }
}
