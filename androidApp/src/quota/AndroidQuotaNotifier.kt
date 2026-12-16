package org.uci.proxy.quota

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import org.uci.proxy.AndroidNotifications
import org.uci.proxy.AppNotification
import org.uci.proxy.core.model.QuotaAlert
import org.uci.proxy.core.port.QuotaNotifier

/** Los avisos de la cuota como notificaciones de Android, en su propio canal para que se puedan silenciar aparte. */
class AndroidQuotaNotifier(private val context: Context) : QuotaNotifier {
    override suspend fun notify(alert: QuotaAlert) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // Los textos, en el idioma del sistema, de los recursos de Compose del módulo compartido.
        val title = alert.title()
        val message = alert.message()
        val notification = AndroidNotifications.builder(context, manager, AppNotification.QUOTA)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .build()
        // Sin el permiso de notificaciones (Android 13+) no se muestra; el aviso sigue en la app y en el registro.
        runCatching { manager.notify(AppNotification.QUOTA.notificationId, notification) }
    }
}
