package org.uci.proxy.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.resources.*
import org.uci.proxy.resources.Res
import org.uci.proxy.theme.ProxyUciTheme


/**
 * Diálogo de confirmación. Con [destructive] el botón de confirmar es rojo (borrar un perfil).
 */
@Composable
fun UciConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = stringResource(Res.string.ui_cancel),
    destructive: Boolean = false,
) {
    if (ProxyUciTheme.desktop) {
        DesktopAlert(title, message, confirmLabel, onConfirm, onDismiss, dismissLabel)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ProxyUciTheme.colors.card,
        shape = MaterialTheme.shapes.large,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = { Text(message, style = MaterialTheme.typography.bodyMedium, color = ProxyUciTheme.colors.onSurfaceMuted) },
        confirmButton = {
            UciButton(confirmLabel, onConfirm, variant = if (destructive) UciButtonVariant.Danger else UciButtonVariant.Primary)
        },
        dismissButton = { UciButton(dismissLabel, onDismiss, variant = UciButtonVariant.Text) },
    )
}

/**
 * La alerta del escritorio, como las de macOS (Human Interface Guidelines, «Alerts»): el icono de la app arriba, un
 * título corto en negrita y el texto debajo, centrados; los botones en una fila, Cancelar a la izquierda y el que se
 * elige más a la derecha, que es el predeterminado: Return lo pulsa y Esc cancela. Las acciones que se piden a propósito
 * (borrar un perfil, vaciar el registro) no llevan el estilo destructivo: como «Vaciar la papelera» en macOS, confirmar
 * con Return compensa más que repetir que es destructiva.
 */
@Composable
private fun DesktopAlert(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String,
) {
    val confirmFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        DesktopAlertContent(title, message, confirmLabel, onConfirm, onDismiss, dismissLabel, Modifier.focusRequester(confirmFocus))
    }
    // El foco empieza en el botón predeterminado: así el teclado ya está dentro de la alerta.
    LaunchedEffect(Unit) { confirmFocus.requestFocus() }
}

/** Lo de dentro de [DesktopAlert], aparte para poder dibujarlo en las capturas de referencia sin ventana. */
@Composable
internal fun DesktopAlertContent(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String,
    confirmModifier: Modifier = Modifier,
) {
    val c = ProxyUciTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .width(280.dp)
            .background(c.card, shape)
            .border(1.dp, c.cardBorder, shape)
            .padding(20.dp)
            .onPreviewKeyEvent { event ->
                val enter = event.type == KeyEventType.KeyDown && (event.key == Key.Enter || event.key == Key.NumPadEnter)
                if (enter) onConfirm()
                enter
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LocalUciAppIcon.current?.let { Image(it, contentDescription = null, modifier = Modifier.size(56.dp)) }
        Text(title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
        Text(message, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceMuted, textAlign = TextAlign.Center)
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UciButton(dismissLabel, onDismiss, variant = UciButtonVariant.Secondary, modifier = Modifier.weight(1f))
            UciButton(confirmLabel, onConfirm, modifier = Modifier.weight(1f).then(confirmModifier))
        }
    }
}

/** Hoja inferior modal con título, para elegir entre opciones o completar un paso corto. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UciBottomSheet(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // Sin estado intermedio: la hoja se abre entera o se cierra.
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = ProxyUciTheme.colors.card,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = ProxyUciTheme.spacing.screenMargin).padding(bottom = ProxyUciTheme.spacing.xl),
            verticalArrangement = Arrangement.spacedBy(ProxyUciTheme.spacing.md),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}
