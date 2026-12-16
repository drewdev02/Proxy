package org.uci.proxy.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.uci.proxy.core.model.AppSettings
import org.uci.proxy.core.model.IpNameService
import org.uci.proxy.core.model.NameOutcome
import org.uci.proxy.core.model.NameServiceStatus
import org.uci.proxy.core.settings.ServiceValidation
import org.uci.proxy.i18n.AppLanguage
import org.uci.proxy.i18n.AppLanguageSetting
import org.uci.proxy.resources.*
import org.uci.proxy.resources.Res
import org.uci.proxy.theme.ProxyUciTheme
import org.uci.proxy.ui.components.UciDivider
import org.uci.proxy.ui.components.UciFilterChip
import org.uci.proxy.ui.components.UciScreenColumn
import org.uci.proxy.ui.components.UciSectionCard
import org.uci.proxy.ui.components.UciSwitchRow
import org.uci.proxy.ui.components.UciTopBar
import org.uci.proxy.ui.icons.UciIcons

/** Todo lo que la pantalla de Ajustes puede pedir. Agrupado para no arrastrar una docena de parámetros sueltos. */
class SettingsActions(
    /** Null cuando Ajustes es una pestaña de la navegación principal: no hay a dónde volver. */
    val onBack: (() -> Unit)? = null,
    val onAnswerConnectivityChecksChange: (Boolean) -> Unit = {},
    val onIntranetDirectChange: (Boolean) -> Unit = {},
    val onVpnFallbackToProxyChange: (Boolean) -> Unit = {},
    val onNameByIpChange: (Boolean) -> Unit = {},
    val onTryRawIpChange: (Boolean) -> Unit = {},
    val onServiceEnabledChange: (String, Boolean) -> Unit = { _, _ -> },
    val onServiceMove: (String, Int) -> Unit = { _, _ -> },
    val onServiceTest: (String) -> Unit = {},
    val onServiceRemove: (String) -> Unit = {},
    val onAddService: (name: String, template: String) -> ServiceValidation = { _, _ -> ServiceValidation.Invalid(emptySet()) },
    val onResetServices: () -> Unit = {},
    val onQuotaAlertChange: (Int, Boolean) -> Unit = { _, _ -> },
    val onQuotaCheckMinutesChange: (Int) -> Unit = {},
    val onQuotaPauseChange: (Boolean) -> Unit = {},
    val onQuotaVerifyCertificateChange: (Boolean) -> Unit = {},
    /** Null fuera del modo desarrollo: entonces no se ofrece cambiar la dirección del servicio. */
    val onQuotaServiceUrlChange: ((String) -> Unit)? = null,
    val onLanguageChange: (AppLanguage) -> Unit = {},
)

/** Ajustes a nivel de pantalla: obtiene su ViewModel y pasa solo estado y acciones a la versión sin estado. */
@Composable
internal fun SettingsScreen(
    onBack: (() -> Unit)? = null,
    developerMode: Boolean = false,
    viewModel: SettingsViewModel = koinViewModel(),
    languageSetting: AppLanguageSetting = koinInject(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val language by languageSetting.language.collectAsStateWithLifecycle()
    // Una vez, no en cada emisión del estado: así lo que las recibe no se recompone por ellas.
    val actions = remember(viewModel, languageSetting, onBack, developerMode) {
        SettingsActions(
            onBack = onBack,
            onAnswerConnectivityChecksChange = viewModel::setAnswerConnectivityChecks,
            onIntranetDirectChange = viewModel::setIntranetDirect,
            onVpnFallbackToProxyChange = viewModel::setVpnFallbackToProxy,
            onNameByIpChange = viewModel::setNameByIp,
            onTryRawIpChange = viewModel::setTryRawIp,
            onServiceEnabledChange = viewModel::setServiceEnabled,
            onServiceMove = viewModel::moveService,
            onServiceTest = viewModel::testService,
            onServiceRemove = viewModel::removeService,
            onAddService = viewModel::addService,
            onResetServices = viewModel::resetServices,
            onQuotaAlertChange = viewModel::setQuotaAlert,
            onQuotaCheckMinutesChange = viewModel::setQuotaCheckMinutes,
            onQuotaPauseChange = viewModel::setQuotaPause,
            onQuotaVerifyCertificateChange = viewModel::setQuotaVerifyCertificate,
            onQuotaServiceUrlChange = if (developerMode) viewModel::setQuotaServiceUrl else null,
            onLanguageChange = languageSetting::set,
        )
    }

    SettingsScreen(
        settings = state.settings,
        statuses = state.statuses,
        tests = state.tests,
        language = language,
        nowMillis = state.nowMillis,
        actions = actions,
    )
}

/**
 * Ajustes sin estado (salvo la hoja de añadir servicio): muestra los datos y avisa de lo que se pide. Una tarjeta por
 * tema; los cambios se aplican al conectar la próxima vez.
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    actions: SettingsActions,
    statuses: Map<String, NameServiceStatus> = emptyMap(),
    tests: Map<String, ServiceTestUi> = emptyMap(),
    language: AppLanguage = AppLanguage.SYSTEM,
    /** La hora a la que se miden los «hace N min» de los servicios; la pone el ViewModel, no la composición. */
    nowMillis: Long = 0,
) {
    var adding by remember { mutableStateOf(false) }
    val spacing = ProxyUciTheme.spacing

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        UciTopBar(
            title = stringResource(Res.string.settings_title),
            subtitle = stringResource(Res.string.settings_subtitle),
            onBack = actions.onBack,
        )
        UciScreenColumn {
            UciSectionCard(
                title = stringResource(Res.string.settings_connection_title),
                subtitle = stringResource(Res.string.settings_connection_subtitle),
                icon = UciIcons.CheckCircle,
            ) {
                UciSwitchRow(
                    title = stringResource(Res.string.settings_connectivity_checks_title),
                    subtitle = stringResource(Res.string.settings_connectivity_checks_subtitle),
                    checked = settings.answerConnectivityChecks,
                    onCheckedChange = actions.onAnswerConnectivityChecksChange,
                )
                UciDivider()
                UciSwitchRow(
                    title = stringResource(Res.string.settings_intranet_direct_title),
                    subtitle = stringResource(Res.string.settings_intranet_direct_subtitle),
                    checked = settings.intranetDirect,
                    onCheckedChange = actions.onIntranetDirectChange,
                )
                UciDivider()
                UciSwitchRow(
                    title = stringResource(Res.string.settings_vpn_fallback_title),
                    subtitle = stringResource(Res.string.settings_vpn_fallback_subtitle),
                    checked = settings.vpnFallbackToProxy,
                    onCheckedChange = actions.onVpnFallbackToProxyChange,
                )
            }
            QuotaSettingsCard(settings.quota, actions)
            NameServicesCard(settings, statuses, tests, nowMillis, actions, onAdd = { adding = true })
            LanguageCard(language, actions.onLanguageChange)
            Spacer(Modifier.height(spacing.md))
        }
    }

    if (adding) {
        AddServiceSheet(onDismiss = { adding = false }, onAdd = actions.onAddService)
    }
}

/** El idioma de la app. Cada idioma se nombra en sí mismo, para que quien no entiende el actual encuentre el suyo. */
@Composable
private fun LanguageCard(language: AppLanguage, onChange: (AppLanguage) -> Unit) {
    UciSectionCard(
        title = stringResource(Res.string.settings_language_title),
        subtitle = stringResource(Res.string.settings_language_subtitle),
        icon = UciIcons.Globe,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(ProxyUciTheme.spacing.tight)) {
            AppLanguage.entries.forEach { option ->
                val label = when (option) {
                    AppLanguage.SYSTEM -> stringResource(Res.string.settings_language_system)
                    AppLanguage.SPANISH -> "Español"
                    AppLanguage.ENGLISH -> "English"
                }
                UciFilterChip(label, language == option, { onChange(option) })
            }
        }
    }
}

@Preview
@Composable
private fun SettingsScreenPreview() {
    ProxyUciTheme {
        SettingsScreen(
            settings = AppSettings(nameServices = IpNameService.BUILT_IN + IpNameService("c", "Mío", "{ip-}.mio.com")),
            actions = SettingsActions(),
            statuses = mapOf(
                "sslip" to NameServiceStatus(NameOutcome.REFUSED, 0),
                "nip" to NameServiceStatus(NameOutcome.WORKED, 0),
            ),
        )
    }
}
