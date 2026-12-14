package org.uci.proxy

import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.concurrent.thread

/**
 * Que la app de escritorio solo corra una vez. Abrir el `.exe` dos veces daría dos ventanas y dos motores peleándose por
 * el túnel; con esto, la segunda vez le pide a la primera que se muestre y se cierra.
 *
 * La primera toma un candado sobre `instance.lock` en [dir] (el sistema lo suelta solo si el proceso muere) y escucha en
 * un puerto local, que anota en `instance.port`. La segunda ve el candado ocupado, se conecta a ese puerto y manda
 * [SHOW]. No hay secreto: lo peor que puede hacer otro programa del equipo es traer la ventana delante.
 */
internal class SingleInstance(private val dir: Path) {
    private val log = LoggerFactory.getLogger("ProxyUCI")
    private var channel: FileChannel? = null
    private var lock: FileLock? = null
    private var server: ServerSocket? = null

    /**
     * true si esta es la primera instancia: entonces [onShowRequest] se llama (en un hilo propio) cada vez que otra pide
     * mostrarse. false si ya había una, a la que se le acaba de pedir que se muestre: esta debe salir.
     */
    fun acquire(onShowRequest: () -> Unit): Boolean {
        Files.createDirectories(dir)
        val opened = FileChannel.open(dir.resolve(LOCK), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        val acquired = try {
            opened.tryLock()
        } catch (_: OverlappingFileLockException) {
            // Otra instancia en este mismo proceso (solo pasa en las pruebas).
            null
        }
        if (acquired == null) {
            opened.close()
            askFirstToShow()
            return false
        }
        channel = opened
        lock = acquired
        val listening = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        server = listening
        Files.writeString(dir.resolve(PORT), listening.localPort.toString())
        thread(name = "ProxyUCI-instancia", isDaemon = true) {
            while (!listening.isClosed) {
                try {
                    listening.accept().use { socket ->
                        socket.soTimeout = READ_TIMEOUT_MS
                        if (socket.getInputStream().bufferedReader().readLine() == SHOW) onShowRequest()
                    }
                } catch (_: IOException) {
                    // Una conexión que no dijo nada, o el cierre del servidor: se sigue o se sale del bucle.
                }
            }
        }
        return true
    }

    /** Suelta el candado y deja de escuchar (al salir de la app, y en las pruebas). */
    fun release() {
        server?.close()
        lock?.release()
        channel?.close()
        server = null
        lock = null
        channel = null
    }

    /** Le pide a la instancia que ya corre que se muestre. Si aún no anotó su puerto (está arrancando), espera un poco. */
    private fun askFirstToShow() {
        repeat(PORT_ATTEMPTS) {
            val port = runCatching { Files.readString(dir.resolve(PORT)).trim().toInt() }.getOrNull()
            if (port != null) {
                try {
                    Socket(InetAddress.getLoopbackAddress(), port).use { it.getOutputStream().write("$SHOW\n".toByteArray()) }
                    return
                } catch (_: IOException) {
                    // El puerto anotado es de una instancia que ya no escucha, o aún no: se reintenta.
                }
            }
            Thread.sleep(PORT_RETRY_MS)
        }
        log.warn("Ya hay una instancia de ProxyUCI, pero no respondió para mostrarse")
    }

    companion object {
        const val SHOW = "mostrar"
        private const val LOCK = "instance.lock"
        private const val PORT = "instance.port"
        private const val READ_TIMEOUT_MS = 2_000
        private const val PORT_ATTEMPTS = 20
        private const val PORT_RETRY_MS = 100L
    }
}
