package org.uci.proxy.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Formas: 8 dp por defecto; tarjetas y hojas inferiores a 16 dp.
 * Las etiquetas pequeñas son píldoras para distinguirlas de las tarjetas que se tocan.
 */
internal val ProxyUciShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** Espaciado sobre una base de 4 dp. */
@Immutable
data class ProxyUciSpacing(
    val xs: Dp = 4.dp,
    /** Hueco entre piezas pequeñas seguidas: etiquetas, chips, una cifra y su unidad. */
    val tight: Dp = 6.dp,
    val sm: Dp = 8.dp,
    val gutterSmall: Dp = 12.dp,
    val md: Dp = 16.dp,
    /** Margen lateral de la pantalla en móvil. */
    val screenMargin: Dp = 20.dp,
    val lg: Dp = 24.dp,
    val xl: Dp = 32.dp,
    /** Margen lateral en tableta y escritorio. */
    val screenMarginWide: Dp = 32.dp,
)

private val LocalProxyUciColors = staticCompositionLocalOf { ProxyUciColors() }
private val LocalProxyUciSpacing = staticCompositionLocalOf { ProxyUciSpacing() }
private val LocalProxyUciMono = staticCompositionLocalOf<ProxyUciMonoTypography> {
    error("ProxyUciTheme no está aplicado")
}

private val LocalProxyUciDesktop = staticCompositionLocalOf { false }

/**
 * Tema de la app: Material 3 con la paleta, tipografía y formas del diseño, más sus tokens propios.
 *
 * @param desktop la app de escritorio (macOS, Windows): los controles responden como en el escritorio, con un velo al
 *   pasar el ratón y un anillo de foco en lugar de la onda de Material, y la navegación es una barra lateral. Android e
 *   iOS lo dejan en false y no cambian. En el escritorio, además, letra a 13 pt y controles más compactos: con ratón no
 *   hace falta el área de toque de 48 dp.
 * @param uiFont la letra de la interfaz en lugar de Inter: en macOS, la del sistema. Los números y datos técnicos siguen
 *   en la monoespaciada.
 */
@Composable
fun ProxyUciTheme(desktop: Boolean = false, uiFont: FontFamily? = null, content: @Composable () -> Unit) {
    val (inter, mono) = rememberProxyUciFonts()
    val family = uiFont ?: inter
    val typography = remember(family, desktop) { if (desktop) proxyUciDesktopTypography(family) else proxyUciTypography(family) }
    val monoTypography = remember(mono, desktop) { if (desktop) proxyUciDesktopMonoTypography(mono) else proxyUciMonoTypography(mono) }

    CompositionLocalProvider(
        LocalProxyUciColors provides ProxyUciColors(),
        LocalProxyUciSpacing provides ProxyUciSpacing(),
        LocalProxyUciMono provides monoTypography,
        LocalProxyUciDesktop provides desktop,
    ) {
        MaterialTheme(
            colorScheme = ProxyUciColorScheme,
            typography = typography,
            shapes = ProxyUciShapes,
        ) {
            val desktopInteraction = if (desktop) {
                // Sin la onda de Material; lo que se pulsa con `clickable` usa el velo de escritorio. Y sin el área de
                // toque mínima de 48 dp, que con ratón solo agranda los controles.
                arrayOf(
                    LocalRippleConfiguration provides null,
                    LocalIndication provides DesktopIndication(),
                    LocalMinimumInteractiveComponentSize provides 0.dp,
                )
            } else {
                emptyArray()
            }
            // Texto claro por defecto aunque no haya un Surface encima (si no, Material lo deja negro).
            CompositionLocalProvider(
                LocalContentColor provides ProxyUciColorScheme.onBackground,
                *desktopInteraction,
                content = content,
            )
        }
    }
}

/** Acceso a los tokens propios: `ProxyUciTheme.colors.connected`, `ProxyUciTheme.mono.badge`... */
object ProxyUciTheme {
    val colors: ProxyUciColors
        @Composable @ReadOnlyComposable
        get() = LocalProxyUciColors.current

    val spacing: ProxyUciSpacing
        @Composable @ReadOnlyComposable
        get() = LocalProxyUciSpacing.current

    val mono: ProxyUciMonoTypography
        @Composable @ReadOnlyComposable
        get() = LocalProxyUciMono.current

    /** Si es la app de escritorio: los componentes `Uci*` ajustan su forma de responder y la navegación. */
    val desktop: Boolean
        @Composable @ReadOnlyComposable
        get() = LocalProxyUciDesktop.current
}

/**
 * En el escritorio, el velo de ratón y el anillo de foco con la forma [shape] para un control de Material, que con la
 * onda desactivada no mostraría nada. Fuera del escritorio no añade nada: Material dibuja su onda.
 */
@Composable
fun Modifier.desktopIndication(interactionSource: MutableInteractionSource, shape: Shape): Modifier =
    if (ProxyUciTheme.desktop) indication(interactionSource, remember(shape) { DesktopIndication(shape) }) else this
