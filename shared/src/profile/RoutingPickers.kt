package org.uci.proxy.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.apps.InstalledApp
import org.uci.proxy.common.label
import org.uci.proxy.common.tone
import org.uci.proxy.core.model.RouteExit
import org.uci.proxy.resources.*
import org.uci.proxy.resources.Res
import org.uci.proxy.theme.ProxyUciTheme
import org.uci.proxy.ui.components.UciBottomSheet
import org.uci.proxy.ui.components.UciEmptyState
import org.uci.proxy.ui.components.UciSearchField
import org.uci.proxy.ui.components.UciSettingRow
import org.uci.proxy.ui.components.UciStatusPill
import org.uci.proxy.ui.icons.UciIcons
/** La salida de una regla como etiqueta de color; al pulsarla se elige otra. */
@Composable
internal fun ExitPicker(
    selected: RouteExit,
    options: List<RouteExit>,
    vpnEnabled: Boolean,
    enabled: Boolean,
    onSelect: (RouteExit) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    val selectedLabel = selected.label
    val description = stringResource(Res.string.routing_exit_description, selectedLabel)
    Box(modifier) {
        UciStatusPill(
            "$selectedLabel ▾",
            tone = selected.tone,
            modifier = Modifier
                .clip(CircleShape)
                .clickable(enabled = enabled) { open = true }
                .semantics {
                    role = Role.DropdownList
                    contentDescription = description
                },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = ProxyUciTheme.colors.card) {
            options.forEach { exit ->
                DropdownMenuItem(
                    text = { Text(exit.label) },
                    enabled = exit != RouteExit.VPN || vpnEnabled,
                    onClick = {
                        open = false
                        onSelect(exit)
                    },
                )
            }
        }
    }
}

/** Elige una app instalada; la regla toma la salida elegida para la regla nueva. */
@Composable
internal fun AppPickerSheet(
    apps: List<InstalledApp>?,
    exit: RouteExit,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    UciBottomSheet(stringResource(Res.string.routing_app_picker_title, exit.label), onDismiss = onDismiss) {
        UciSearchField(query, { query = it }, stringResource(Res.string.routing_app_search))
        if (apps == null) {
            Text(stringResource(Res.string.routing_apps_loading), style = MaterialTheme.typography.bodyMedium, color = ProxyUciTheme.colors.onSurfaceMuted)
        } else {
            val filtered = apps.filter {
                query.isBlank() || it.label.contains(query.trim(), ignoreCase = true) || it.packageName.contains(query.trim(), ignoreCase = true)
            }
            if (filtered.isEmpty()) {
                UciEmptyState(title = stringResource(Res.string.routing_no_app_matches), icon = UciIcons.Search)
            }
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(filtered, key = { it.packageName }) { app ->
                    UciSettingRow(
                        title = app.label,
                        subtitle = app.packageName,
                        onClick = { onPick(app.packageName) },
                        trailing = { app.icon?.let { AppIcon(it) } },
                    )
                }
            }
        }
    }
}

@Composable
internal fun AppIcon(icon: ImageBitmap) {
    Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(36.dp))
}
