package org.uci.proxy.logs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.uci.proxy.core.model.LogEntry
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.theme.ProxyUciTheme
import org.uci.proxy.ui.components.UciStatusDot
import org.uci.proxy.ui.components.colors

/**
 * Una línea del registro: el punto del nivel, la hora, la etiqueta y el mensaje.
 *
 * @param compact la versión de la actividad reciente de Conexión: la hora sin milisegundos, la etiqueta sin color y el
 *   mensaje en letra normal y en dos líneas como mucho. Si no, la del registro, con el mensaje entero en monoespaciada.
 */
@Composable
internal fun LogLine(entry: LogEntry, compact: Boolean) {
    val colors = ProxyUciTheme.colors
    val time = formatLogTime(entry.epochMillis)
    Row(
        if (compact) {
            Modifier
        } else {
            Modifier.fillMaxWidth().padding(horizontal = ProxyUciTheme.spacing.md, vertical = 8.dp).semantics(mergeDescendants = true) {}
        },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        UciStatusDot(entry.level.tone, modifier = Modifier.padding(top = if (compact) 6.dp else 5.dp))
        Column(Modifier.weight(1f), verticalArrangement = if (compact) Arrangement.Top else Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (compact) time.substringBefore('.') else time, style = ProxyUciTheme.mono.badge, color = colors.onSurfaceFaint)
                Text(entry.tag, style = ProxyUciTheme.mono.badge, color = if (compact) colors.onSurfaceMuted else entry.level.tone.colors().content)
            }
            if (compact) {
                Text(entry.message, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else {
                Text(
                    entry.message,
                    style = ProxyUciTheme.mono.code,
                    color = if (entry.level == LogLevel.DEBUG) colors.onSurfaceMuted else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
