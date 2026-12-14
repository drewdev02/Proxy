package org.uci.proxy.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.navigation.SidebarMode
import org.uci.proxy.navigation.SidebarState
import org.uci.proxy.resources.Res
import org.uci.proxy.resources.*
import org.uci.proxy.theme.ProxyUciTheme
import org.uci.proxy.ui.icons.UciIcons
import kotlin.math.roundToInt

/*
 * La navegación del escritorio: una barra lateral como la del Finder, que puede estar completa (icono y nombre), en
 * solo iconos u oculta. Se cambia con el botón de su parte de arriba (o ⌃⌘S), con el clic derecho sobre ella y
 * arrastrando su borde. Las reglas de cada cambio están en [SidebarState].
 */

/** El contenido pasa a dos columnas con este ancho libre (sin la barra lateral); con menos no caben bien. */
private val DesktopWideContent = 680.dp

/** Con la barra oculta queda esta franja con el botón, para poder volver a mostrarla. */
private val HiddenStripWidth = 44.dp

/** Lo que mide la zona del borde que se arrastra: más que la línea, para no tener que acertar a un píxel. */
private val EdgeWidth = 5.dp

/** Duración de la animación al ocultar, mostrar o plegar la barra. */
private const val SIDEBAR_ANIMATION_MS = 180

/**
 * [content] recibe si cabe en dos columnas. [onSidebarChange] recibe el cambio a aplicar al estado guardado.
 * [windowWidth] es el ancho total, para mostrar la barra en iconos con la ventana estrecha.
 */
@Composable
internal fun <K> DesktopNavigationScaffold(
    items: List<UciNavItem<K>>,
    selected: K,
    onSelect: (K) -> Unit,
    showNavigation: Boolean,
    topInset: Dp,
    windowWidth: Dp,
    sidebar: SidebarState,
    onSidebarChange: ((SidebarState) -> SidebarState) -> Unit,
    nativeToggle: Boolean,
    content: @Composable (wide: Boolean) -> Unit,
) {
    // Mientras se arrastra el borde, la barra sigue al ratón sin guardar nada; se guarda al soltar.
    var dragged by remember { mutableStateOf<Float?>(null) }
    val preview = dragged?.let { sidebar.resizedTo(it) }
    val state = preview ?: sidebar
    val shown = when {
        !showNavigation -> SidebarMode.HIDDEN
        preview != null -> preview.mode
        else -> sidebar.shownIn(windowWidth.value)
    }
    val target = state.widthFor(shown).dp
    val width by animateDpAsState(target, if (dragged != null) snap() else tween(SIDEBAR_ANIMATION_MS), label = "sidebar")
    // Con [nativeToggle] el botón es el de la barra de herramientas de macOS (MacSidebarToolbar), en la barra de título
    // como en Finder. Si no lo hay (Windows, o si no se pudo poner), va arriba de la barra y, oculta, en una franja.

    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            if (showNavigation) {
                // Mientras se arrastra, el borde sigue ahí aunque la barra llegue a cero: si desapareciera bajo el ratón,
                // el arrastre se cortaría a medias y no se guardaría.
                if (width > 0.dp || dragged != null) {
                    if (width > 0.dp) SidebarColumn(
                        items = items,
                        selected = selected,
                        onSelect = onSelect,
                        compact = shown == SidebarMode.ICONS,
                        topInset = topInset,
                        toggle = if (nativeToggle) null else ({ SidebarToggle(sidebar, onSidebarChange) }),
                        sidebar = sidebar,
                        onSidebarChange = onSidebarChange,
                        modifier = Modifier.width(width),
                    )
                    SidebarEdge(
                        onDrag = { delta -> dragged = (dragged ?: target.value) + delta },
                        onDragEnd = {
                            dragged?.let { final -> onSidebarChange { it.resizedTo(final) } }
                            dragged = null
                        },
                        onDoubleClick = { onSidebarChange { it.resetWidth() } },
                    )
                } else if (!nativeToggle) {
                    // Oculta: una franja estrecha con el botón, para poder volver a mostrarla.
                    Column(
                        Modifier.width(HiddenStripWidth).fillMaxHeight().background(ProxyUciTheme.colors.card).padding(top = topInset + 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        SidebarToggle(sidebar, onSidebarChange)
                    }
                    VerticalDivider(color = ProxyUciTheme.colors.cardBorder)
                }
            }
            val used = if (showNavigation && target == 0.dp && !nativeToggle) HiddenStripWidth else target
            Box(Modifier.weight(1f).fillMaxHeight().padding(top = topInset)) { content(windowWidth - used >= DesktopWideContent) }
        }
    }
}

/** El botón que oculta la barra o la vuelve a mostrar como estaba. */
@Composable
private fun SidebarToggle(sidebar: SidebarState, onSidebarChange: ((SidebarState) -> SidebarState) -> Unit) {
    val label = stringResource(if (sidebar.mode == SidebarMode.HIDDEN) Res.string.ui_sidebar_show else Res.string.ui_sidebar_hide)
    UciIconButton(UciIcons.Sidebar, label, { onSidebarChange { it.toggleHidden() } }, bordered = false)
}

/**
 * La barra en sí: filas con el icono y el nombre al lado, y la elegida sobre un rectángulo redondeado. Su fondo sube por
 * detrás de los botones de la ventana ([topInset]). En modo [compact] solo hay iconos y el nombre sale al dejar el ratón
 * encima. El clic derecho abre un menú para elegir cómo se ve.
 */
@Composable
private fun <K> SidebarColumn(
    items: List<UciNavItem<K>>,
    selected: K,
    onSelect: (K) -> Unit,
    compact: Boolean,
    topInset: Dp,
    toggle: (@Composable () -> Unit)?,
    sidebar: SidebarState,
    onSidebarChange: ((SidebarState) -> SidebarState) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    Box(
        modifier
            .fillMaxHeight()
            .background(ProxyUciTheme.colors.card)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                            menuAt = event.changes.first().position
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            },
    ) {
        Column(
            Modifier.padding(top = topInset + if (toggle != null) 4.dp else 12.dp, start = 8.dp, end = 8.dp).selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (toggle != null) {
                // Arriba a la derecha con la barra completa; centrado con solo iconos.
                Box(Modifier.fillMaxWidth().padding(bottom = 6.dp), contentAlignment = if (compact) Alignment.Center else Alignment.CenterEnd) { toggle() }
            }
            items.forEach { item ->
                if (compact) {
                    DesktopTooltip(item.label, TooltipAnchorPosition.End) { SidebarItem(item, item.key == selected, compact = true) { onSelect(item.key) } }
                } else {
                    SidebarItem(item, item.key == selected, compact = false) { onSelect(item.key) }
                }
            }
        }
        menuAt?.let { position ->
            Box(Modifier.offset { IntOffset(position.x.roundToInt(), position.y.roundToInt()) }.size(1.dp)) {
                SidebarMenu(sidebar, onSidebarChange, onDismiss = { menuAt = null })
            }
        }
    }
}

/** El menú del clic derecho: cómo se ve la barra. */
@Composable
private fun SidebarMenu(sidebar: SidebarState, onSidebarChange: ((SidebarState) -> SidebarState) -> Unit, onDismiss: () -> Unit) {
    val c = ProxyUciTheme.colors
    fun choose(mode: SidebarMode) {
        onSidebarChange { it.show(mode) }
        onDismiss()
    }
    @Composable
    fun check(on: Boolean) = Icon(UciIcons.Check, contentDescription = null, modifier = Modifier.size(16.dp), tint = if (on) MaterialTheme.colorScheme.primary else Color.Transparent)

    DropdownMenu(expanded = true, onDismissRequest = onDismiss, containerColor = c.control) {
        DropdownMenuItem(
            text = { Text(stringResource(Res.string.ui_sidebar_icons_and_names), style = MaterialTheme.typography.bodyMedium) },
            leadingIcon = { check(sidebar.mode == SidebarMode.FULL) },
            onClick = { choose(SidebarMode.FULL) },
        )
        DropdownMenuItem(
            text = { Text(stringResource(Res.string.ui_sidebar_icons_only), style = MaterialTheme.typography.bodyMedium) },
            leadingIcon = { check(sidebar.mode == SidebarMode.ICONS) },
            onClick = { choose(SidebarMode.ICONS) },
        )
        HorizontalDivider(color = c.controlBorder)
        DropdownMenuItem(
            text = { Text(stringResource(Res.string.ui_sidebar_hide), style = MaterialTheme.typography.bodyMedium) },
            leadingIcon = { check(false) },
            onClick = { choose(SidebarMode.HIDDEN) },
        )
    }
}

/**
 * El borde entre la barra y el contenido: se arrastra para cambiar el ancho (y, al estrecharla, pasa a iconos o se
 * oculta), y el doble clic vuelve al ancho de siempre. El cursor cambia a la flecha de redimensionar.
 */
@Composable
private fun SidebarEdge(onDrag: (Float) -> Unit, onDragEnd: () -> Unit, onDoubleClick: () -> Unit) {
    val density = LocalDensity.current
    val label = stringResource(Res.string.ui_sidebar_resize)
    Box(
        Modifier
            .width(EdgeWidth)
            .fillMaxHeight()
            .pointerHoverIcon(ResizeHorizontalPointerIcon)
            .draggable(
                state = rememberDraggableState { deltaPx -> onDrag(with(density) { deltaPx.toDp().value }) },
                orientation = Orientation.Horizontal,
                onDragStopped = { onDragEnd() },
            )
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onDoubleClick() }) }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        VerticalDivider(color = ProxyUciTheme.colors.cardBorder)
    }
}

@Composable
private fun <K> SidebarItem(item: UciNavItem<K>, selected: Boolean, compact: Boolean, onClick: () -> Unit) {
    val c = ProxyUciTheme.colors
    val shape = RoundedCornerShape(6.dp)
    val tint = if (selected) MaterialTheme.colorScheme.primary else c.onSurfaceMuted
    Row(
        Modifier
            .fillMaxWidth()
            .height(32.dp)
            .clip(shape)
            .background(if (selected) c.control else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .then(if (compact) Modifier.semantics { contentDescription = item.label } else Modifier)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (compact) Arrangement.Center else Arrangement.spacedBy(10.dp),
    ) {
        // El contador va como en Mail: un número al final de la fila y, sin nombres, un punto sobre el icono.
        val count = item.badge?.takeIf { it > 0 }
        if (compact) {
            BadgedBox(badge = { if (count != null) Badge(containerColor = MaterialTheme.colorScheme.primary) }) {
                Icon(item.icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = tint)
            }
        } else {
            Icon(item.icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = tint)
            Text(
                item.label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) MaterialTheme.colorScheme.onSurface else c.onSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (count != null) {
                Text(if (count > 99) "99+" else count.toString(), style = ProxyUciTheme.mono.badge, color = c.onSurfaceMuted)
            }
        }
    }
}
