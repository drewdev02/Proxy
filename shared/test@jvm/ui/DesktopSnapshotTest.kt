package org.uci.proxy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import org.uci.proxy.navigation.SidebarMode
import org.uci.proxy.navigation.SidebarState
import org.uci.proxy.ui.catalog.CatalogSection
import org.uci.proxy.ui.catalog.CatalogSectionView
import org.uci.proxy.ui.components.UciButton
import org.uci.proxy.ui.components.DesktopAlertContent
import org.uci.proxy.ui.components.LocalUciAppIcon
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import org.uci.proxy.ui.components.UciButtonVariant
import org.uci.proxy.ui.components.UciNavItem
import org.uci.proxy.ui.components.UciNavigationScaffold
import org.uci.proxy.ui.icons.UciIcons
import kotlin.test.Test

/**
 * El aspecto propio de la app de escritorio (ver [org.uci.proxy.theme.ProxyUciTheme]): la barra lateral en sus estados
 * (completa, más ancha, en iconos, oculta y en una ventana estrecha) y el anillo de foco que deja el tabulador. El resto de capturas son las del móvil y no cambian.
 */
class DesktopSnapshotTest {
    @Composable
    private fun scaffold(sidebar: SidebarState = SidebarState()) {
        val items = listOf(
            UciNavItem("connection", "Conexión", UciIcons.Shield),
            UciNavItem("logs", "Registros", UciIcons.Logs, badge = 3),
            UciNavItem("profiles", "Perfiles", UciIcons.Badge),
            UciNavItem("settings", "Ajustes", UciIcons.Tune),
        )
        UciNavigationScaffold(items, selected = "profiles", onSelect = {}, topInset = 28.dp, sidebar = sidebar) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Contenido") }
        }
    }

    @Test
    fun desktopLookMatchesReferences() {
        val snapshots = Snapshots("desktop")
        snapshots.check("sidebar-wide", widthDp = 900, heightDp = 300, desktop = true) { scaffold() }
        snapshots.check("sidebar-compact", widthDp = 600, heightDp = 300, desktop = true) { scaffold() }
        snapshots.check("sidebar-icons", widthDp = 900, heightDp = 300, desktop = true) { scaffold(SidebarState(mode = SidebarMode.ICONS)) }
        snapshots.check("sidebar-hidden", widthDp = 900, heightDp = 300, desktop = true) { scaffold(SidebarState(mode = SidebarMode.HIDDEN)) }
        snapshots.check("sidebar-wider", widthDp = 900, heightDp = 300, desktop = true) { scaffold(SidebarState(width = 260)) }
        snapshots.check("alert", widthDp = 320, desktop = true) {
            // El icono de la app lo pone la de escritorio; aquí, uno del sistema de iconos para ver dónde va.
            CompositionLocalProvider(LocalUciAppIcon provides rememberVectorPainter(UciIcons.Shield)) {
                Box(Modifier.padding(20.dp)) {
                    DesktopAlertContent(
                        title = "¿Eliminar «UCI Docente»?",
                        message = "Se eliminan también su contraseña y lo guardado de Otro País. No se puede deshacer.",
                        confirmLabel = "Eliminar",
                        onConfirm = {},
                        onDismiss = {},
                        dismissLabel = "Cancelar",
                    )
                }
            }
        }
        snapshots.check("button-focused", widthDp = 420, desktop = true) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Row(Modifier.padding(20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                UciButton("Guardar", onClick = {})
                UciButton("Probar", onClick = {}, variant = UciButtonVariant.Secondary, modifier = Modifier.focusRequester(focus))
            }
        }
        snapshots.assertAllMatch()
    }

    /** El catálogo entero con el tema de escritorio: letra a 13 pt y controles compactos. */
    @Test
    fun desktopCatalogMatchesReferences() {
        val snapshots = Snapshots("desktop-catalog")
        CatalogSection.entries.forEach { section ->
            snapshots.check(section.name.lowercase(), widthDp = 560, desktop = true) { CatalogSectionView(section, Modifier.padding(20.dp)) }
        }
        snapshots.assertAllMatch()
    }
}
