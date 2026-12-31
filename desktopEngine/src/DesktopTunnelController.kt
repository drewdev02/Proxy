package org.uci.proxy.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.log.LogBuffer
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.model.TunnelFailure
import org.uci.proxy.core.model.TunnelState
import org.uci.proxy.core.port.EngineStateDirectories
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.NameServiceReporter
import org.uci.proxy.core.port.ProfileRepository
import org.uci.proxy.core.port.RandomBytes
import org.uci.proxy.core.port.SettingsRepository
import org.uci.proxy.core.port.TunnelControl
import org.uci.proxy.core.port.TunnelMonitor
import org.uci.proxy.core.traffic.TrafficStore
import org.uci.proxy.core.vpn.CountryExitStart
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Lado de la ventana en escritorio: lanza el motor con privilegios, le pasa el perfil por un socket
 * local y refleja el estado que el motor va comunicando.
 *
 * @param launchTimeout cuánto se espera a que el motor se presente; incluye el tiempo que la persona
 *   tarde en escribir su contraseña de administrador.
 * @param tokenTimeout cuánto se espera a que una conexión local presente el token antes de descartarla.
 * @param stopGrace cuánto se deja al motor, tras pedirle que pare, para deshacer lo que cambió en el equipo (rutas, DNS,
 *   Tailscale), mandar sus últimos mensajes y cerrar el socket él mismo. Pasado ese tiempo la ventana cierra el socket y
 *   da la sesión por terminada aunque el motor siga.
 */
class DesktopTunnelController(
    private val profiles: ProfileRepository,
    private val launcher: EngineLauncher,
    private val randomBytes: RandomBytes,
    dispatchers: AppDispatchers,
    private val logger: Logger,
    /** Donde la ventana junta sus mensajes de registro con los que le manda el motor. */
    private val logBuffer: LogBuffer,
    /** Los ajustes que se llevan al motor al conectar: él corre en otro proceso y no puede leerlos. */
    private val settings: SettingsRepository,
    /** Donde la ventana anota cómo le fue a cada servicio de nombres, según cuenta el motor. */
    private val nameStatus: NameServiceReporter,
    /** Dónde guarda cada perfil el estado de su motor de Otro País; el motor, que corre aparte, recibe la ruta. */
    private val stateDirectories: EngineStateDirectories = EngineStateDirectories.None,
    /** Donde la ventana anota el tráfico que le cuenta el motor. */
    private val traffic: TrafficStore = TrafficStore(),
    private val launchTimeout: Duration = 3.minutes,
    private val tokenTimeout: Duration = TOKEN_TIMEOUT,
    private val stopGrace: Duration = STOP_GRACE,
) : TunnelControl,
    TunnelMonitor,
    Closeable {
    override val isAvailable = true

    private val mutableState = MutableStateFlow<TunnelState>(TunnelState.Disconnected)
    override val state: StateFlow<TunnelState> = mutableState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.background)

    // Dos connect() a la vez no pueden lanzar dos motores: comprobar y lanzar la sesión van juntos.
    private val connectLock = Mutex()
    private var session: Job? = null

    // Lo que hay que cerrar para detener la sesión en curso. Lo tocan la corrutina de sesión y quien desconecta.
    @Volatile
    private var engineSocket: Socket? = null

    // La conexión local que aún no presentó el token.
    @Volatile
    private var candidateSocket: Socket? = null

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var stopRequested = false

    override suspend fun connect(profileId: String) {
        connectLock.withLock {
            session?.takeIf { it.isActive }?.let { running ->
                if (mutableState.value !is TunnelState.Disconnected && mutableState.value !is TunnelState.Failed) return
                // Ya publicó su final y solo le queda terminar: quien conecta al ver «Desconectado» no puede quedarse sin sesión.
                running.join()
            }
            if (!scope.isActive) return
            val profile = profiles.profiles.value.firstOrNull { it.id == profileId }
            if (profile == null) {
                mutableState.value = TunnelState.Failed(TunnelFailure.ProfileNotFound)
                return
            }
            val vpn = profile.countryExit?.let { exit ->
                val secrets = profiles.exitSecrets(profileId)
                if (secrets == null) {
                    logger.log(LogLevel.ERROR, TAG, "El perfil sale por Otro País pero no se pudieron leer sus secretos")
                    mutableState.value = TunnelState.Failed(TunnelFailure.VpnSecretsMissing)
                    return
                }
                CountryExitStart(exit, secrets, stateDirectories.forProfile(profileId))
            }
            val start = EngineStart(profile, profiles.password(profileId), settings.settings.value, vpn)
            // Un close() mientras se leía la contraseña: no se empieza nada.
            if (!scope.isActive) return
            mutableState.value = TunnelState.Connecting(profileId)
            stopRequested = false
            // ATOMIC: aunque un close() cancele el scope justo ahora, la sesión arranca y su finally deja el estado en
            // Disconnected en vez de quedarse en Connecting.
            session = scope.launch(start = CoroutineStart.ATOMIC) { runSession(profileId, start) }
        }
    }

    /**
     * Deja de usar el controlador (al cerrar Koin): corta la sesión en curso como si la ventana se cerrara, sin esperar al
     * motor, y no admite más. El motor ve el socket cerrado y para.
     */
    override fun close() {
        stopRequested = true
        scope.cancel()
        closeQuietly(serverSocket)
        closeQuietly(candidateSocket)
        closeQuietly(engineSocket)
    }

    override suspend fun disconnect() {
        stopRequested = true
        // Con el motor ya conectado se le pide parar; si aún se está esperando, se deja de esperar.
        val engine = engineSocket
        try {
            engine?.let { PrintWriter(it.getOutputStream(), true).println(EngineProtocol.STOP) }
        } catch (_: IOException) {
            // El motor ya se había ido.
        }
        closeQuietly(serverSocket)
        closeQuietly(candidateSocket)
        // El motor cierra el socket al terminar, tras mandar sus últimos mensajes. Si no lo hace a tiempo, se cierra desde
        // aquí para que la sesión no quede colgada leyendo de él.
        if (engine != null) {
            scope.launch {
                delay(stopGrace)
                if (engineSocket === engine) closeQuietly(engine)
            }
        }
    }

    private suspend fun runSession(profileId: String, start: EngineStart) {
        var failure: TunnelFailure? = null
        val token = randomBytes.next(TOKEN_BYTES).joinToString("") { "%02x".format(it) }
        val tokenFile = PrivateFile.createTemp("proxyuci-", ".token")
        var engine: EngineProcess? = null
        try {
            // Cancelada antes de empezar (un close() mientras se conectaba): no se lanza el motor.
            currentCoroutineContext().ensureActive()
            Files.writeString(tokenFile, token)
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                serverSocket = server
                val launched = launcher.launch(server.localPort, tokenFile)
                engine = launched
                val socket = awaitEngine(server, launched, token)
                if (socket == null) {
                    // El motor no llegó a presentarse: la persona canceló la contraseña o el arranque falló.
                    if (!stopRequested) failure = TunnelFailure.VpnPermissionDenied
                    return
                }
                socket.use {
                    engineSocket = it
                    // Un disconnect que llegó entre validar el token y la línea anterior no vio el socket y no mandó STOP:
                    // aquí se ve su petición (stopRequested se escribe antes de leer engineSocket). Sin mandar el perfil,
                    // el use cierra el socket y el motor lo trata como una parada.
                    if (stopRequested) return
                    failure = converse(it, profileId, start)
                }
            }
        } catch (e: IOException) {
            logger.log(LogLevel.ERROR, TAG, "Fallo hablando con el motor: ${e.message}")
            if (!stopRequested) failure = TunnelFailure.EngineStopped
        } finally {
            engineSocket = null
            serverSocket = null
            Files.deleteIfExists(tokenFile)
            engine?.destroy()
            mutableState.value = failure?.let(TunnelState::Failed) ?: TunnelState.Disconnected
        }
    }

    /**
     * Espera a que el motor se conecte y presente el token, mientras su proceso siga vivo y no se agote el plazo.
     *
     * Cualquier proceso local puede conectarse al puerto: solo se confía en quien presenta el token. Una conexión que no
     * lo presenta a tiempo, o presenta otro, se cierra y se sigue esperando al motor.
     */
    private fun awaitEngine(server: ServerSocket, engine: EngineProcess, token: String): Socket? {
        server.soTimeout = ACCEPT_POLL_MS
        val expected = token.encodeToByteArray()
        val started = TimeSource.Monotonic.markNow()
        while (!stopRequested && started.elapsedNow() < launchTimeout) {
            val socket = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                if (!engine.isAlive) return null
                continue
            } catch (_: IOException) {
                return null // se cerró el socket al desconectar
            }
            candidateSocket = socket
            val presented = try {
                socket.soTimeout = tokenTimeout.inWholeMilliseconds.toInt()
                readTokenLine(socket.getInputStream())
            } catch (_: IOException) {
                null // no lo presentó a tiempo, cerró o se desconectó mientras tanto
            } finally {
                candidateSocket = null
            }
            if (presented != null && MessageDigest.isEqual(presented, expected)) {
                socket.soTimeout = 0
                return socket
            }
            // Si se cerró porque se pidió desconectar, no es un rechazo.
            if (!stopRequested) logger.log(LogLevel.ERROR, TAG, "Conexión local rechazada: no presentó el token")
            closeQuietly(socket)
        }
        return null
    }

    /**
     * Lee la primera línea, byte a byte para no consumir nada de lo que venga después, sin pasar de [MAX_TOKEN_LINE].
     *
     * @return sus bytes sin el salto de línea, o null si se cerró antes o la línea es más larga.
     */
    private fun readTokenLine(input: InputStream): ByteArray? {
        val line = ByteArrayOutputStream()
        while (line.size() <= MAX_TOKEN_LINE) {
            when (val byte = input.read()) {
                -1 -> return null
                '\n'.code -> return line.toByteArray().let { if (it.lastOrNull() == '\r'.code.toByte()) it.copyOf(it.size - 1) else it }
                else -> line.write(byte)
            }
        }
        return null
    }

    /** @return el fallo que comunicó el motor, o null si la sesión terminó con normalidad. */
    private fun converse(socket: Socket, profileId: String, start: EngineStart): TunnelFailure? {
        val reader = socket.getInputStream().bufferedReader()
        val writer = PrintWriter(socket.getOutputStream().bufferedWriter(), true)

        writer.println(EngineProtocol.encodeStart(start))
        traffic.reset()

        var failure: TunnelFailure? = null
        while (true) {
            val line = try {
                reader.readLine()
            } catch (_: SocketTimeoutException) {
                null // el motor no cerró tras avisar de que terminó: se da por acabado
            } ?: break
            // Los mensajes de registro del motor se juntan con los de la ventana, para la pantalla «Registro».
            EngineProtocol.decodeLog(line)?.let { log ->
                val level = LogLevel.entries.firstOrNull { it.name == log.level } ?: LogLevel.INFO
                logBuffer.append(log.epochMillis, level, log.tag, log.message)
                continue
            }
            EngineProtocol.decodeNameStat(line)?.let { (serviceId, outcome) ->
                nameStatus.report(serviceId, outcome)
                continue
            }
            EngineProtocol.decodeTraffic(line)?.let { delta ->
                traffic.record(delta)
                continue
            }
            when (val state = EngineProtocol.decodeState(line, profileId)) {
                is TunnelState.Connected -> mutableState.value = state
                is TunnelState.Failed -> failure = state.failure
                // El motor publica este estado en cuanto el túnel acaba, y aún le quedan por enviar los últimos mensajes de
                // registro (el cierre, un error al apagar). Se sigue leyendo hasta que cierre el socket, con un tope.
                TunnelState.Disconnected -> socket.soTimeout = DRAIN_TIMEOUT_MS
                else -> Unit
            }
        }
        return failure
    }

    private fun closeQuietly(closeable: Closeable?) {
        try {
            closeable?.close()
        } catch (_: IOException) {
            // Ya estaba cerrado.
        }
    }

    private companion object {
        const val TAG = "DesktopTunnel"
        const val TOKEN_BYTES = 32
        const val ACCEPT_POLL_MS = 500

        /** Cuánto se espera a que una conexión local presente el token. El motor lo manda nada más conectar. */
        val TOKEN_TIMEOUT = 5.seconds

        /** El token en hexadecimal más un margen; una línea más larga no puede ser el token. */
        const val MAX_TOKEN_LINE = TOKEN_BYTES * 2 + 2

        /**
         * Cuánto se deja por defecto al motor, tras pedirle que pare, para cerrar el socket él mismo. Generoso: mientras
         * tanto el motor deshace rutas y DNS, y cortar antes mostraría «Desconectado» con la limpieza a medias.
         */
        val STOP_GRACE = 30.seconds

        /** Cuánto se espera, tras el aviso de que el túnel terminó, a que el motor cierre el socket. */
        const val DRAIN_TIMEOUT_MS = 2_000
    }
}
