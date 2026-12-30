package org.uci.proxy.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.apps.AppCatalog
import org.uci.proxy.apps.InstalledApp
import org.uci.proxy.common.label
import org.uci.proxy.common.tone
import org.uci.proxy.core.model.RouteExit
import org.uci.proxy.core.model.RouteRule
import org.uci.proxy.core.model.RoutingRules
import org.uci.proxy.core.model.RuleKind
import org.uci.proxy.resources.*
import org.uci.proxy.resources.Res
import org.uci.proxy.theme.ProxyUciTheme
import org.uci.proxy.ui.components.UciButton
import org.uci.proxy.ui.components.UciButtonVariant
import org.uci.proxy.ui.components.UciDivider
import org.uci.proxy.ui.components.UciIconBox
import org.uci.proxy.ui.components.UciIconButton
import org.uci.proxy.ui.components.UciInlineAlert
import org.uci.proxy.ui.components.UciSectionCard
import org.uci.proxy.ui.components.UciSectionHeader
import org.uci.proxy.ui.components.UciSegmentedControl
import org.uci.proxy.ui.components.UciStatusPill
import org.uci.proxy.ui.components.UciSwitch
import org.uci.proxy.ui.components.UciTextField
import org.uci.proxy.ui.components.UciTone
import org.uci.proxy.ui.icons.UciIcons

/**
 * «Reglas de salida»: qué sitios y apps salen por el proxy, por Otro País, directo o se bloquean. La primera regla que
 * coincide gana; lo demás toma la salida por defecto.
 */
@Composable
internal fun RoutingSection(
    routing: RoutingDraft,
    /** Si el perfil tiene Otro País activado: sin él, esa salida no se ofrece. */
    vpnEnabled: Boolean,
    enabled: Boolean,
    actions: RoutingActions,
    /** Las apps instaladas, para las reglas por app; null donde no se aplican. */
    appCatalog: AppCatalog? = null,
) {
    val rules = routing.rules
    var pickingApp by remember { mutableStateOf(false) }
    val hasAppRules = rules.rules.any { it.kind == RuleKind.APP }
    // Las apps se cargan solo si hacen falta: para mostrar las reglas de app o para elegir una.
    val installed by produceState<List<InstalledApp>?>(null, appCatalog, hasAppRules || pickingApp) {
        if (appCatalog != null && (hasAppRules || pickingApp) && value == null) value = appCatalog.installedApps()
    }
    val appsByPackage = remember(installed) { installed.orEmpty().associateBy { it.packageName } }

    UciSectionCard(
        title = stringResource(Res.string.routing_title),
        subtitle = stringResource(Res.string.routing_subtitle),
        icon = UciIcons.Split,
        tone = if (rules.enabled) UciTone.Routing else UciTone.Neutral,
        trailing = {
            UciSwitch(
                rules.enabled,
                actions::onRoutingEnabledChange,
                enabled = enabled,
                contentDescription = stringResource(Res.string.routing_toggle),
            )
        },
    ) {
        if (!rules.enabled) return@UciSectionCard

        if (!vpnEnabled && rules.usesVpn) {
            UciInlineAlert(stringResource(Res.string.routing_vpn_disabled_warning), tone = UciTone.Warning)
        }

        // «Otro País» como salida por defecto solo si está activado (o si ya estaba elegido, para poder quitarlo).
        val defaults = RoutingRules.DEFAULT_EXITS.filter { it != RouteExit.VPN || vpnEnabled || rules.defaultExit == it }
        if (defaults.size > 1) {
            Text(
                stringResource(Res.string.routing_default_exit_label),
                style = MaterialTheme.typography.labelMedium,
                color = ProxyUciTheme.colors.onSurfaceMuted,
            )
            val labels = defaults.associateWith { it.label }
            UciSegmentedControl(
                options = defaults,
                selected = rules.defaultExit,
                onSelect = actions::onDefaultExitChange,
                label = { labels.getValue(it) },
                enabled = enabled,
            )
        } else {
            // Con una sola salida posible no hay nada que elegir: se dice cuál es y cómo tener más.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(Res.string.routing_default_exit_label),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                UciStatusPill(rules.defaultExit.label, tone = rules.defaultExit.tone)
            }
            Text(
                stringResource(Res.string.routing_default_exit_hint),
                style = MaterialTheme.typography.bodySmall,
                color = ProxyUciTheme.colors.onSurfaceFaint,
            )
        }

        UciSectionHeader(stringResource(if (rules.rules.isEmpty()) Res.string.routing_no_rules else Res.string.routing_rules_header))
        rules.rules.forEachIndexed { index, rule ->
            if (index > 0) UciDivider()
            RuleRow(
                rule = rule,
                app = if (rule.kind == RuleKind.APP) appsByPackage[rule.value] else null,
                canMoveUp = index > 0,
                vpnEnabled = vpnEnabled,
                enabled = enabled,
                onExitChange = { actions.onRuleExitChange(index, it) },
                onMoveUp = { actions.moveRule(index, -1) },
                onRemove = { actions.removeRule(index) },
            )
        }

        UciDivider()
        NewRule(routing, vpnEnabled, enabled, actions, canPickApp = appCatalog != null, onPickApp = { pickingApp = true })
        Text(
            stringResource(Res.string.routing_help),
            style = MaterialTheme.typography.bodySmall,
            color = ProxyUciTheme.colors.onSurfaceFaint,
        )
    }

    if (pickingApp) {
        AppPickerSheet(
            apps = installed,
            exit = routing.newRuleExit,
            onPick = { packageName ->
                pickingApp = false
                actions.addAppRule(packageName)
            },
            onDismiss = { pickingApp = false },
        )
    }
}

@Composable
private fun RuleRow(
    rule: RouteRule,
    app: InstalledApp?,
    canMoveUp: Boolean,
    vpnEnabled: Boolean,
    enabled: Boolean,
    onExitChange: (RouteExit) -> Unit,
    onMoveUp: () -> Unit,
    onRemove: () -> Unit,
) {
    // Dos líneas: arriba qué es la regla, a lo ancho para que no se corte en móvil; abajo su salida y los controles.
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (app?.icon != null) AppIcon(app.icon) else UciIconBox(rule.kind.icon, size = 36.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    app?.label ?: rule.value,
                    style = if (app != null) MaterialTheme.typography.bodyLarge else ProxyUciTheme.mono.metricSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (rule.kind == RuleKind.APP) stringResource(Res.string.routing_rule_app, rule.value) else stringResource(rule.kind.label),
                    style = MaterialTheme.typography.bodySmall,
                    color = ProxyUciTheme.colors.onSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 46.dp)) {
            ExitPicker(rule.exit, RoutingRules.exitsFor(rule.kind), vpnEnabled, enabled, onExitChange)
            Spacer(Modifier.weight(1f))
            UciIconButton(UciIcons.ArrowUp, stringResource(Res.string.routing_move_up), onMoveUp, bordered = false, enabled = enabled && canMoveUp)
            UciIconButton(UciIcons.Delete, stringResource(Res.string.routing_remove), onRemove, bordered = false, tone = UciTone.Danger, enabled = enabled)
        }
    }
}

@Composable
private fun NewRule(
    routing: RoutingDraft,
    vpnEnabled: Boolean,
    enabled: Boolean,
    actions: RoutingActions,
    canPickApp: Boolean,
    onPickApp: () -> Unit,
) {
    UciTextField(
        value = routing.newRule,
        onValueChange = actions::onNewRuleChange,
        label = stringResource(Res.string.routing_new_rule_label),
        placeholder = "netflix.com, *.google.*, 1.2.3.0/24",
        mono = true,
        error = if (routing.newRuleInvalid) stringResource(Res.string.routing_new_rule_error) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { actions.addRule() }),
        trailing = { ExitPicker(routing.newRuleExit, RouteExit.entries, vpnEnabled, enabled, actions::onNewRuleExitChange, Modifier.padding(end = 8.dp)) },
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        UciButton(
            stringResource(Res.string.routing_add_rule),
            actions::addRule,
            variant = UciButtonVariant.Secondary,
            icon = UciIcons.Add,
            enabled = enabled && routing.newRule.isNotBlank(),
            modifier = Modifier.weight(1f),
        )
        if (canPickApp) {
            UciButton(stringResource(Res.string.routing_pick_app), onPickApp, variant = UciButtonVariant.Secondary, icon = UciIcons.Badge, enabled = enabled, modifier = Modifier.weight(1f))
        }
    }
}

private val RuleKind.label: StringResource
    get() = when (this) {
        RuleKind.DOMAIN -> Res.string.routing_kind_domain
        RuleKind.IP -> Res.string.routing_kind_ip
        RuleKind.APP -> Res.string.routing_kind_app
    }

private val RuleKind.icon: ImageVector
    @Composable get() = when (this) {
        RuleKind.DOMAIN -> UciIcons.Globe
        RuleKind.IP -> UciIcons.Dns
        RuleKind.APP -> UciIcons.Badge
    }
