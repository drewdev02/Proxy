package org.uci.proxy.core.quota

import org.uci.proxy.core.model.QuotaSettings

/**
 * Qué hacer con una cuota recién consultada: qué umbral avisar, cuáles quedan avisados y si toca la pausa.
 *
 * Un aviso no se repite mientras el consumo siga por encima de su umbral y vuelve a estar listo cuando baja
 * [QuotaSettings.REARM_MARGIN] puntos por debajo; así, si oscila alrededor del 75 %, no avisa una y otra vez. «Conectar igual»
 * dura hasta que el consumo baja de [QuotaSettings.RESUME_THRESHOLD].
 */
object QuotaAlertPolicy {
    data class Decision(
        /** Los umbrales que quedan avisados, para guardarlos. */
        val alerted: Set<Int>,
        /** El umbral que hay que avisar ahora (solo el más alto de los nuevos), o null. */
        val alert: Int?,
        /** Si «Conectar igual» sigue en pie. */
        val overLimitAllowed: Boolean,
        val paused: Boolean,
    )

    fun evaluate(percent: Double, alerted: Set<Int>, settings: QuotaSettings, overLimitAllowed: Boolean): Decision {
        val stillAbove = alerted.filter { percent > it - QuotaSettings.REARM_MARGIN }.toSet()
        val crossed = settings.alerts.filter { percent >= it }.toSet()
        val allowed = overLimitAllowed && percent >= QuotaSettings.RESUME_THRESHOLD
        return Decision(
            alerted = stillAbove + crossed,
            // Si la primera consulta ya da un 92 %, un aviso, no tres.
            alert = (crossed - stillAbove).maxOrNull(),
            overLimitAllowed = allowed,
            paused = isPaused(percent, settings, allowed),
        )
    }

    fun isPaused(percent: Double, settings: QuotaSettings, overLimitAllowed: Boolean): Boolean =
        settings.pauseAtLimit && percent >= QuotaSettings.PAUSE_THRESHOLD && !overLimitAllowed
}
