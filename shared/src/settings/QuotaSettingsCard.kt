package org.uci.proxy.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.core.model.QuotaSettings
import org.uci.proxy.resources.*
import org.uci.proxy.resources.Res
import org.uci.proxy.theme.ProxyUciTheme
import org.uci.proxy.ui.components.UciDivider
import org.uci.proxy.ui.components.UciFilterChip
import org.uci.proxy.ui.components.UciSectionCard
import org.uci.proxy.ui.components.UciSwitchRow
import org.uci.proxy.ui.components.UciTextField
import org.uci.proxy.ui.components.colors
import org.uci.proxy.ui.icons.UciIcons
/** La cuota de navegación de la UCI: avisos, cada cuánto se consulta y la pausa al límite. */
@Composable
internal fun QuotaSettingsCard(quota: QuotaSettings, actions: SettingsActions) {
    val c = ProxyUciTheme.colors
    UciSectionCard(
        title = stringResource(Res.string.settings_quota_title),
        subtitle = stringResource(Res.string.settings_quota_subtitle),
        icon = UciIcons.DataUsage,
    ) {
        Text(
            stringResource(Res.string.settings_quota_description),
            style = MaterialTheme.typography.bodySmall,
            color = c.onSurfaceMuted,
        )
        Text(stringResource(Res.string.settings_quota_alert_label), style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(ProxyUciTheme.spacing.tight)) {
            QuotaSettings.ALERT_THRESHOLDS.forEach { threshold ->
                val on = threshold in quota.alerts
                UciFilterChip(
                    stringResource(Res.string.settings_quota_alert_threshold, threshold),
                    on,
                    { actions.onQuotaAlertChange(threshold, !on) },
                )
            }
        }
        Text(stringResource(Res.string.settings_quota_check_label), style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(ProxyUciTheme.spacing.tight)) {
            QuotaSettings.CHECK_INTERVALS.forEach { minutes ->
                UciFilterChip(
                    pluralStringResource(Res.plurals.settings_quota_check_minutes, minutes, minutes),
                    quota.checkMinutes == minutes,
                    { actions.onQuotaCheckMinutesChange(minutes) },
                )
            }
        }
        UciDivider()
        UciSwitchRow(
            title = stringResource(Res.string.settings_quota_pause_title, QuotaSettings.PAUSE_THRESHOLD),
            subtitle = stringResource(Res.string.settings_quota_pause_subtitle, QuotaSettings.RESUME_THRESHOLD),
            checked = quota.pauseAtLimit,
            onCheckedChange = actions.onQuotaPauseChange,
        )
        UciDivider()
        UciSwitchRow(
            title = stringResource(Res.string.settings_quota_verify_title),
            subtitle = stringResource(Res.string.settings_quota_verify_subtitle),
            checked = quota.verifyCertificate,
            onCheckedChange = actions.onQuotaVerifyCertificateChange,
        )
        actions.onQuotaServiceUrlChange?.let { onChange ->
            UciDivider()
            // El texto vive aquí y se guarda a la vez: si el campo mostrara lo guardado, que vuelve con retraso, se
            // perderían letras al escribir rápido.
            var url by rememberSaveable { mutableStateOf(quota.serviceUrl.orEmpty()) }
            UciTextField(
                value = url,
                onValueChange = {
                    url = it
                    onChange(it)
                },
                label = stringResource(Res.string.settings_quota_service_url_label),
                placeholder = "https://cuotas.uci.cu/servicios/v1/InetCuotasWS.php",
                supportingText = stringResource(Res.string.settings_quota_service_url_supporting),
                mono = true,
            )
        }
    }
}
