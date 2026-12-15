package org.uci.proxy.connection

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.core.model.LogEntry
import org.uci.proxy.logs.LogLine
import org.uci.proxy.resources.*
import org.uci.proxy.resources.Res
import org.uci.proxy.theme.ProxyUciTheme
import org.uci.proxy.ui.components.UciButton
import org.uci.proxy.ui.components.UciButtonVariant
import org.uci.proxy.ui.components.UciCard
import org.uci.proxy.ui.components.UciDivider
import org.uci.proxy.ui.components.UciSectionHeader

@Composable
internal fun RecentActivity(entries: List<LogEntry>, onOpenLogs: () -> Unit) {
    UciSectionHeader(stringResource(Res.string.connection_recent_activity), trailing = { UciButton(stringResource(Res.string.connection_see_all), onOpenLogs, variant = UciButtonVariant.Text) })
    UciCard(Modifier.fillMaxWidth()) {
        if (entries.isEmpty()) {
            Text(stringResource(Res.string.connection_no_activity), style = MaterialTheme.typography.bodyMedium, color = ProxyUciTheme.colors.onSurfaceMuted)
        }
        entries.forEachIndexed { index, entry ->
            if (index > 0) UciDivider()
            LogLine(entry, compact = true)
        }
    }
}
