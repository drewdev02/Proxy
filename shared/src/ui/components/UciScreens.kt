package org.uci.proxy.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.uci.proxy.theme.ProxyUciTheme

/** Lo más ancho que se dibuja el contenido de una pantalla de una columna: en una ventana ancha queda centrado. */
val UciMaxContentWidth = 720.dp

/**
 * El cuerpo de una pantalla de una columna (formularios, ajustes): centrado, de [UciMaxContentWidth] como mucho, con
 * scroll y con los márgenes de la pantalla.
 *
 * @param verticalPadding el margen de arriba y de abajo.
 */
@Composable
fun UciScreenColumn(
    modifier: Modifier = Modifier,
    verticalPadding: Dp = ProxyUciTheme.spacing.sm,
    content: @Composable ColumnScope.() -> Unit,
) {
    val spacing = ProxyUciTheme.spacing
    Box(Modifier.fillMaxSize().then(modifier), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .widthIn(max = UciMaxContentWidth)
                .fillMaxSize()
                .verticalScrollWithIndicator()
                .padding(horizontal = spacing.screenMargin, vertical = verticalPadding),
            verticalArrangement = Arrangement.spacedBy(spacing.md),
            content = content,
        )
    }
}

/**
 * Dos bloques de tarjetas: con [twoColumns], uno al lado del otro, cada uno con su scroll; si no, uno debajo del otro en
 * una sola columna con scroll.
 *
 * @param modifier va antes del tamaño y del margen [horizontalPadding] de la fila o de la columna.
 * @param topPadding lo que se deja arriba dentro del scroll.
 */
@Composable
fun UciAdaptiveColumns(
    twoColumns: Boolean,
    horizontalPadding: Dp,
    first: @Composable ColumnScope.() -> Unit,
    second: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    topPadding: Dp = 0.dp,
) {
    val outer = modifier.fillMaxSize().padding(horizontal = horizontalPadding)
    if (twoColumns) {
        Row(outer, horizontalArrangement = Arrangement.spacedBy(ProxyUciTheme.spacing.lg)) {
            ScrollColumn(Modifier.weight(1f), topPadding, first)
            ScrollColumn(Modifier.weight(1f), topPadding, second)
        }
    } else {
        ScrollColumn(outer, topPadding) {
            first()
            second()
        }
    }
}

@Composable
private fun ScrollColumn(modifier: Modifier, topPadding: Dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.verticalScrollWithIndicator().padding(top = topPadding, bottom = ProxyUciTheme.spacing.lg),
        verticalArrangement = Arrangement.spacedBy(ProxyUciTheme.spacing.md),
        content = content,
    )
}

/** Una fila de [UciFilterChip] bajo la barra superior, que se desplaza a lo ancho si no caben. */
@Composable
fun UciFilterChipRow(content: @Composable RowScope.() -> Unit) {
    val spacing = ProxyUciTheme.spacing
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = spacing.screenMargin, vertical = spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(ProxyUciTheme.spacing.tight),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
