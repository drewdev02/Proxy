package org.uci.proxy.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MenuDefaults
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.offset
import kotlinx.coroutines.delay
import org.uci.proxy.theme.ProxyUciTheme
import org.uci.proxy.ui.icons.UciIcons
import kotlin.math.roundToInt

/*
 * Lo que se espera de una app de escritorio y no de una de móvil: barras de desplazamiento, menús del clic derecho y el
 * icono de la app en las alertas. En el móvil no añaden nada.
 */

/** El icono de la app, para las alertas del escritorio (como las de macOS). Lo pone la app de escritorio. */
val LocalUciAppIcon = staticCompositionLocalOf<Painter?> { null }

// ---------------------------------------------------------------------------------------------------------------------
// Barras de desplazamiento

/** Cuánto sigue visible la barra después de dejar de desplazar, como en macOS. */
private const val SCROLLBAR_LINGER_MS = 800L

/**
 * En el escritorio, una barra de desplazamiento fina sobre el borde derecho que aparece mientras se desplaza y se
 * desvanece después, como las de macOS. Va antes de `verticalScroll(state)` en la cadena, para medir la parte visible.
 */
@Composable
fun Modifier.scrollIndicator(state: ScrollState): Modifier {
    if (!ProxyUciTheme.desktop) return this
    val alpha = scrollbarAlpha(state.isScrollInProgress)
    return drawWithContent {
        drawContent()
        val max = state.maxValue
        if (max <= 0 || max == Int.MAX_VALUE) return@drawWithContent
        val viewport = size.height
        drawThumb(viewport / (viewport + max), state.value / (viewport + max), alpha.value)
    }
}

/** `verticalScroll` con su barra de desplazamiento en el escritorio (ver [scrollIndicator]). */
@Composable
fun Modifier.verticalScrollWithIndicator(): Modifier {
    val state = rememberScrollState()
    return scrollIndicator(state).verticalScroll(state)
}

/** Lo mismo para una lista perezosa: el largo total se estima con lo que miden las filas visibles. */
@Composable
fun Modifier.scrollIndicator(state: LazyListState): Modifier {
    if (!ProxyUciTheme.desktop) return this
    val alpha = scrollbarAlpha(state.isScrollInProgress)
    return drawWithContent {
        drawContent()
        val info = state.layoutInfo
        val visible = info.visibleItemsInfo
        if (visible.isEmpty() || info.totalItemsCount == 0) return@drawWithContent
        val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
        val average = visible.sumOf { it.size }.toFloat() / visible.size + info.mainAxisItemSpacing
        val total = average * info.totalItemsCount + info.beforeContentPadding + info.afterContentPadding
        if (total <= viewport) return@drawWithContent
        val offset = state.firstVisibleItemIndex * average + state.firstVisibleItemScrollOffset
        drawThumb(viewport / total, offset / total, alpha.value)
    }
}

/** La barra: [length] y [start] son fracciones del alto visible. */
private fun ContentDrawScope.drawThumb(length: Float, start: Float, alpha: Float) {
    if (alpha <= 0f) return
    val width = 6.dp.toPx()
    val inset = 2.dp.toPx()
    val height = (length * size.height).coerceAtLeast(28.dp.toPx())
    val top = (start * size.height).coerceIn(0f, size.height - height)
    drawRoundRect(
        color = Color.White.copy(alpha = 0.35f * alpha),
        topLeft = Offset(size.width - width - inset, top),
        size = Size(width, height),
        cornerRadius = CornerRadius(width / 2),
    )
}

/** Aparece al empezar a desplazar y se desvanece un rato después de parar. */
@Composable
private fun scrollbarAlpha(scrolling: Boolean): Animatable<Float, *> {
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(scrolling) {
        if (scrolling) {
            alpha.animateTo(1f, tween(120))
        } else {
            delay(SCROLLBAR_LINGER_MS)
            alpha.animateTo(0f, tween(300))
        }
    }
    return alpha
}

// ---------------------------------------------------------------------------------------------------------------------
// Menú del clic derecho

/**
 * Una opción de un menú. Con [checked] lleva la marca a la izquierda (como «Solo iconos»); con [destructive] va en rojo
 * y tras una línea, al final.
 */
@Immutable
data class UciMenuAction(
    val label: String,
    val onClick: () -> Unit,
    val checked: Boolean? = null,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
)

/**
 * En el escritorio, el clic derecho sobre [content] abre un menú con [actions] donde estaba el ratón, como en macOS. En
 * el móvil no hay clic derecho y no se añade nada (esas acciones ya tienen sus botones).
 */
@Composable
fun UciContextMenuArea(actions: List<UciMenuAction>, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (!ProxyUciTheme.desktop || actions.isEmpty()) {
        Box(modifier) { content() }
        return
    }
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    Box(
        modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    // Antes que los hijos: un botón o una fila pulsable no deben quedarse el clic derecho.
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                        menuAt = event.changes.first().position
                        event.changes.forEach { it.consume() }
                    }
                }
            }
        },
    ) {
        content()
        menuAt?.let { position ->
            Box(Modifier.offset { IntOffset(position.x.roundToInt(), position.y.roundToInt()) }.size(1.dp)) {
                UciActionMenu(actions, onDismiss = { menuAt = null })
            }
        }
    }
}

/** El menú desplegable con [actions]: el de [UciContextMenuArea] y el de la barra lateral. */
@Composable
internal fun UciActionMenu(actions: List<UciMenuAction>, onDismiss: () -> Unit) {
    val c = ProxyUciTheme.colors
    val anyChecked = actions.any { it.checked != null }
    DropdownMenu(expanded = true, onDismissRequest = onDismiss, containerColor = c.control) {
        actions.forEachIndexed { index, action ->
            if (action.destructive && index > 0) HorizontalDivider(color = c.controlBorder)
            DropdownMenuItem(
                text = {
                    Text(
                        action.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (action.destructive) c.danger else MaterialTheme.colorScheme.onSurface,
                    )
                },
                leadingIcon = if (anyChecked) {
                    { CheckMark(action.checked == true) }
                } else {
                    null
                },
                enabled = action.enabled,
                // En el escritorio, filas de menú de macOS (unos 28 pt) en lugar de los 48 dp de Material.
                modifier = if (ProxyUciTheme.desktop) Modifier.height(28.dp) else Modifier,
                contentPadding = if (ProxyUciTheme.desktop) PaddingValues(horizontal = 12.dp) else MenuDefaults.DropdownMenuItemContentPadding,
                onClick = {
                    onDismiss()
                    action.onClick()
                },
            )
        }
    }
}

@Composable
private fun CheckMark(on: Boolean) =
    Icon(UciIcons.Check, contentDescription = null, modifier = Modifier.size(16.dp), tint = if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
