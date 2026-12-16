package org.uci.proxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Los canales de notificación de la app, cada uno con el id de su notificación: todos en un sitio para que no choquen.
 *
 * @param channelName el nombre del canal en Ajustes del sistema.
 */
enum class AppNotification(val channelId: String, val notificationId: Int, val channelName: Int, val importance: Int) {
    /** La notificación fija del túnel en marcha (la exige el servicio en primer plano). */
    TUNNEL("vpn", 1, R.string.vpn_channel_name, NotificationManager.IMPORTANCE_LOW),

    /** Otro País se cayó o volvió. */
    VPN_ALERT("vpn-alerts", 2, R.string.vpn_alerts_channel_name, NotificationManager.IMPORTANCE_DEFAULT),

    /** Los avisos de la cuota, en su propio canal para que se puedan silenciar aparte. */
    QUOTA("quota", 7, R.string.quota_channel_name, NotificationManager.IMPORTANCE_DEFAULT),
}

/** Lo común de las notificaciones de la app: su canal, su icono y que al tocarlas se abra la app. */
object AndroidNotifications {
    /** Crea (si no existe) el canal de [kind] en [manager] y empieza una notificación en él. */
    fun builder(context: Context, manager: NotificationManager, kind: AppNotification): Notification.Builder {
        manager.createNotificationChannel(NotificationChannel(kind.channelId, context.getString(kind.channelName), kind.importance))
        return Notification.Builder(context, kind.channelId)
            .setSmallIcon(R.drawable.ic_vpn_notification)
            .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
    }
}
