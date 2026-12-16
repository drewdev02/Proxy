package org.uci.proxy.core.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.model.TunnelFailure
import org.uci.proxy.core.model.TunnelState
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.TunDevice
import org.uci.proxy.core.vpn.CountryEngines
import org.uci.proxy.core.vpn.CountryExitStart
import org.uci.proxy.core.vpn.ExitContext
import org.uci.proxy.core.vpn.VpnConnectResult
import org.uci.proxy.core.vpn.VpnSession
import kotlin.time.Duration.Companion.seconds

/**
 * La VPN de «Otro País» de una sesión del túnel: la abre, la entrega al motor mientras está y, cuando se cae (o no llegó a
 * conectar), avisa, deja que su tráfico salga por el proxy y reintenta cada vez más espaciado.
 */
internal class VpnSupervisor(
    private val engines: CountryEngines,
    private val context: ExitContext,
    private val start: CountryExitStart,
    private val stateStore: TunnelStateStore,
    private val logger: Logger,
) {
    /** Un intento de abrir la VPN: la sesión, o por qué no y si merece la pena reintentar. */
    class Attempt(val session: VpnSession?, val retry: Boolean, val failure: TunnelFailure? = null)

    suspend fun open(): Attempt =
        when (val result = engines.connect(context, start)) {
            is VpnConnectResult.Connected -> Attempt(result.session, retry = true)
            is VpnConnectResult.Failed -> {
                logger.log(LogLevel.WARN, TAG, "Otro País no conectó: ${result.failure}")
                // Credenciales o configuración malas no se arreglan reintentando.
                val retryable = !engines.isPermanent(start.exit.kind, result.failure)
                if (!retryable) logger.log(LogLevel.ERROR, TAG, "La VPN no se reintentará: revisa el archivo o las credenciales del perfil")
                Attempt(null, retryable, result.failure)
            }
        }

    /** Mantiene la VPN hasta que se cancela, empezando por [firstAttempt]. */
    suspend fun supervise(firstAttempt: Attempt, link: VpnLink, tun: TunDevice, profileId: String) {
        val settings = context.settings
        val first = firstAttempt.session
        var session = first
        var retryable = firstAttempt.retry
        var wait = RETRY_FIRST
        try {
            while (true) {
                if (session != null) {
                    link.attach(session)
                    if (session !== first) {
                        logger.log(LogLevel.INFO, TAG, "Otro País volvió: su tráfico sale otra vez por la VPN")
                        stateStore.set(TunnelState.Connected(profileId))
                    }
                    wait = RETRY_FIRST
                    try {
                        session.receive { packet -> link.inbound(packet)?.let { tun.writePacket(it) } }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.log(LogLevel.WARN, TAG, "La VPN falló: ${e.message}")
                    }
                    link.detach()
                    session.close()
                    session = null
                    logger.log(LogLevel.WARN, TAG, "Se cayó Otro País: su tráfico ${whileVpnDown(settings)} mientras se reintenta")
                    stateStore.set(TunnelState.Connected(profileId, vpnDown = true, vpnBlocked = !settings.vpnFallbackToProxy))
                }
                if (!retryable) return
                delay(wait)
                wait = minOf(wait * 2, RETRY_MAX)
                val attempt = open()
                session = attempt.session
                retryable = attempt.retry
            }
        } finally {
            session?.close()
        }
    }

    private companion object {
        const val TAG = "Tunnel"
        val RETRY_FIRST = 5.seconds
        val RETRY_MAX = 60.seconds
    }
}

/** Qué pasa con el tráfico de Otro País mientras está caído, para el registro. */
internal fun whileVpnDown(settings: AppSettings) = if (settings.vpnFallbackToProxy) "sale por el proxy" else "se bloquea"
