package org.uci.proxy.profile

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.common.message
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.i18n.countryName
import org.uci.proxy.i18n.textLanguage
import org.uci.proxy.resources.*
import org.uci.proxy.resources.Res
import org.uci.proxy.theme.ProxyUciTheme
import org.uci.proxy.ui.components.UciBottomSheet
import org.uci.proxy.ui.components.UciButton
import org.uci.proxy.ui.components.UciButtonVariant
import org.uci.proxy.ui.components.UciEmptyState
import org.uci.proxy.ui.components.UciInlineAlert
import org.uci.proxy.ui.components.UciSearchField
import org.uci.proxy.ui.components.UciSettingRow
import org.uci.proxy.ui.components.UciTone
import org.uci.proxy.ui.icons.UciIcons

/** Los proveedores de los que se puede obtener el `.ovpn`, bajo el selector de archivo. */
@Composable
internal fun OvpnSources(state: ProfileEditorUiState, actions: CountryExitActions) {
    val import = state.ovpnImport
    state.ovpnSources.forEach { source ->
        if (source.pageUrl != null) {
            WebSourceButton(source.name, source.pageUrl, enabled = !state.isBusy)
            return@forEach
        }
        val loading = (import as? OvpnImport.Loading)?.source == source
        UciButton(
            stringResource(if (loading) Res.string.profile_ovpn_source_loading else Res.string.profile_ovpn_source_get, source.name),
            { actions.openOvpnSource(source) },
            variant = UciButtonVariant.Secondary,
            icon = UciIcons.Download,
            loading = loading,
            enabled = !state.isBusy && import !is OvpnImport.Loading,
            modifier = Modifier.fillMaxWidth(),
        )
        if (loading) CancelButton(actions::cancelOvpnImport)
        if (import is OvpnImport.Failed && import.source == source) {
            UciInlineAlert(import.failure.message(source.name), tone = UciTone.Danger)
        }
    }
    if (state.ovpnSources.any { it.hasAccount }) MutedText(stringResource(Res.string.profile_ovpn_source_storage), MaterialTheme.typography.bodySmall)
    if (import is OvpnImport.Choosing) OvpnServerSheet(import, actions)
}

/** La persona baja el archivo en la web del servicio y lo elige después a mano. */
@Composable
private fun WebSourceButton(name: String, pageUrl: String, enabled: Boolean) {
    val uriHandler = LocalUriHandler.current
    var failed by remember { mutableStateOf(false) }
    UciButton(
        stringResource(Res.string.profile_ovpn_source_web, name),
        {
            failed = try {
                uriHandler.openUri(pageUrl)
                false
            } catch (_: Exception) {
                // Sin navegador, cada plataforma lanza lo suyo.
                true
            }
        },
        variant = UciButtonVariant.Secondary,
        icon = UciIcons.Globe,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
    if (failed) UciInlineAlert(stringResource(Res.string.profile_ovpn_source_web_failed, pageUrl), tone = UciTone.Danger)
}

@Composable
private fun CancelButton(onCancel: () -> Unit) =
    UciButton(stringResource(Res.string.ui_cancel), onCancel, variant = UciButtonVariant.Text, modifier = Modifier.fillMaxWidth())

@Composable
private fun OvpnServerSheet(choosing: OvpnImport.Choosing, actions: CountryExitActions) {
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    // Al actualizar la lista, el país elegido puede haber desaparecido.
    val country = chosen?.takeIf { code -> choosing.servers.any { it.country == code } }
    UciBottomSheet(ovpnPickerTitle(country), onDismiss = actions::cancelOvpnImport) {
        OvpnServerPicker(choosing, country, { chosen = it }, actions)
    }
}

/** «Elige un país» o, ya elegido, su nombre. */
@Composable
internal fun ovpnPickerTitle(country: String?): String =
    if (country == null) stringResource(Res.string.profile_ovpn_country_title) else countryName(country, textLanguage())

/** Primero el país y después el servidor. Va dentro de una columna; aparte de la hoja para dibujarlo en las capturas. */
@Composable
internal fun OvpnServerPicker(choosing: OvpnImport.Choosing, country: String?, onCountryChange: (String?) -> Unit, actions: CountryExitActions) {
    choosing.failure?.let { UciInlineAlert(it.message(choosing.source.name), tone = UciTone.Danger) }
    if (country == null) {
        if (choosing.refreshing) MutedText(stringResource(Res.string.profile_ovpn_source_loading, choosing.source.name))
        CountryList(choosing, onCountryChange)
        AccountActions(choosing, actions)
    } else {
        ServerList(choosing, country, actions::onOvpnServerChosen)
        if (!choosing.isBusy) {
            UciButton(
                stringResource(Res.string.profile_ovpn_server_back),
                { onCountryChange(null) },
                variant = UciButtonVariant.Text,
                icon = UciIcons.Back,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    CancelButton(actions::cancelOvpnImport)
}

/** Lo que se puede hacer con lo guardado del proveedor. */
@Composable
private fun AccountActions(choosing: OvpnImport.Choosing, actions: CountryExitActions) {
    FlowRow {
        UciButton(
            stringResource(Res.string.profile_ovpn_refresh),
            actions::refreshOvpnServers,
            variant = UciButtonVariant.Text,
            icon = UciIcons.Refresh,
            loading = choosing.refreshing,
            enabled = !choosing.isBusy,
        )
        if (choosing.source.hasAccount) {
            UciButton(
                stringResource(Res.string.profile_ovpn_forget),
                actions::forgetOvpnAccount,
                variant = UciButtonVariant.Text,
                icon = UciIcons.Delete,
                enabled = !choosing.isBusy,
            )
        }
    }
}

@Composable
private fun MutedText(text: String, style: TextStyle = MaterialTheme.typography.bodyMedium) =
    Text(text, style = style, color = ProxyUciTheme.colors.onSurfaceMuted)

@Composable
private fun CountryList(choosing: OvpnImport.Choosing, onPick: (String) -> Unit) {
    val servers = choosing.servers
    val language = textLanguage()
    val countries = remember(servers, language) { ovpnCountries(servers, language) }
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(countries, query) { countries.filter { it.matches(query) } }
    UciSearchField(query, { query = it }, stringResource(Res.string.profile_ovpn_country_search))
    if (matches.isEmpty()) UciEmptyState(title = stringResource(Res.string.profile_ovpn_country_none), icon = UciIcons.Search)
    LazyColumn(Modifier.heightIn(max = LIST_MAX_HEIGHT)) {
        items(matches) { country ->
            UciSettingRow(
                title = country.name,
                subtitle = pluralStringResource(Res.plurals.profile_ovpn_country_servers, country.servers, country.servers),
                onClick = { onPick(country.code) },
                enabled = !choosing.isBusy,
            )
        }
    }
}

@Composable
private fun ServerList(choosing: OvpnImport.Choosing, country: String, onPick: (OvpnServer) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(choosing.servers, country, query) { choosing.servers.filter { it.country == country && it.matches(query) } }
    if (choosing.downloading != null) MutedText(stringResource(Res.string.profile_ovpn_server_downloading))
    UciSearchField(query, { query = it }, stringResource(Res.string.profile_ovpn_server_search))
    if (matches.isEmpty()) UciEmptyState(title = stringResource(Res.string.profile_ovpn_server_none), icon = UciIcons.Search)
    LazyColumn(Modifier.heightIn(max = LIST_MAX_HEIGHT)) {
        items(matches) { server ->
            val load = server.load?.let { stringResource(Res.string.profile_ovpn_server_load, it) }
            UciSettingRow(
                title = server.name,
                subtitle = listOfNotNull(server.city?.ifBlank { null }, load).joinToString(" · ").ifEmpty { null },
                onClick = { onPick(server) },
                enabled = !choosing.isBusy,
                trailing = if (choosing.downloading != server) {
                    null
                } else {
                    { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
                },
            )
        }
    }
}

/** Un país con servidores a los que llega el plan. */
internal data class OvpnCountry(val code: String, val name: String, val servers: Int) {
    fun matches(query: String): Boolean = name.contains(query.trim(), ignoreCase = true) || code.equals(query.trim(), ignoreCase = true)
}

/** Los países de [servers] por orden alfabético en [language]. */
internal fun ovpnCountries(servers: List<OvpnServer>, language: String): List<OvpnCountry> = servers
    .groupingBy { it.country }
    .eachCount()
    .map { (code, count) -> OvpnCountry(code, countryName(code, language), count) }
    .sortedBy { it.name.lowercase() }

internal fun OvpnServer.matches(query: String): Boolean =
    name.contains(query.trim(), ignoreCase = true) || city.orEmpty().contains(query.trim(), ignoreCase = true)

private val LIST_MAX_HEIGHT = 420.dp
