package org.uci.proxy

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.uci.proxy.core.model.QuotaAlert
import org.uci.proxy.core.model.TunnelFailure
import org.uci.proxy.core.model.TunnelState
import org.uci.proxy.core.port.QuotaNotifier
import org.uci.proxy.quota.message
import org.uci.proxy.quota.title

/*
 * Las notificaciones del sistema en el escritorio: lo que hay que saber aunque la ventana esté cerrada. Se envían con el
 * icono de la barra de menús o de la bandeja (TrayIcon.kt). En macOS, la primera vez el sistema pide permiso; sin
 * empaquetar (./kotlin run) macOS no las muestra, porque el proceso no es una app con identificador.
 */

/** Qué cambio del túnel merece una notificación. */
internal enum class TunnelNotice {
    /** Se pidió conectar y falló (útil al conectar desde el icono con la ventana cerrada). */
    CONNECT_FAILED,

    /** Estaba conectado y el túnel se cayó. */
    CONNECTION_LOST,

    /** La VPN de Otro País dejó de responder: lo suyo sale por el proxy o queda bloqueado. */
    COUNTRY_DOWN,

    /** Otro País volvió. */
    COUNTRY_BACK,
    ;

    companion object {
        /**
         * La notificación que toca al pasar el túnel de [previous] a [current], o null. Desconectar a propósito no avisa:
         * acaba en «desconectado», no en «fallo»; cancelar la contraseña de administrador, tampoco.
         */
        fun between(previous: TunnelState, current: TunnelState): TunnelNotice? = when {
            // En el escritorio es cancelar el aviso de contraseña de administrador: se hizo a propósito.
            current is TunnelState.Failed && current.failure == TunnelFailure.VpnPermissionDenied -> null
            current is TunnelState.Failed && previous is TunnelState.Connecting -> CONNECT_FAILED
            current is TunnelState.Failed && previous is TunnelState.Connected -> CONNECTION_LOST
            previous is TunnelState.Connected && current is TunnelState.Connected && previous.vpnDown != current.vpnDown ->
                if (current.vpnDown) COUNTRY_DOWN else COUNTRY_BACK
            // Conecta con Otro País ya caído: se avisa una vez, como en Android.
            previous !is TunnelState.Connected && current is TunnelState.Connected && current.vpnDown -> COUNTRY_DOWN
            else -> null
        }
    }
}

/** Una notificación lista para mostrar. */
internal data class DesktopNotice(val title: String, val message: String, val warning: Boolean = false)

/**
 * La cola de notificaciones del escritorio. Las alertas de la cuota llegan aquí como [QuotaNotifier] (desde el monitor de
 * la cuota, fuera de la interfaz) y el icono de la bandeja las muestra.
 */
internal class DesktopNotices : QuotaNotifier {
    private val queue = MutableSharedFlow<DesktopNotice>(extraBufferCapacity = 8)
    val notices: SharedFlow<DesktopNotice> = queue.asSharedFlow()

    fun post(notice: DesktopNotice) {
        queue.tryEmit(notice)
    }

    override suspend fun notify(alert: QuotaAlert) = post(DesktopNotice(alert.title(), alert.message(), warning = true))
}
