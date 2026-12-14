package org.uci.proxy.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.uci.proxy.theme.ProxyUciTheme

/**
 * La caja de un campo de texto en el escritorio: 32 dp de alto, como los campos de macOS, frente a los 56 del campo de
 * Material (que no baja de ahí). Mismo aspecto que el del móvil: fondo de control, borde que se vuelve azul con el foco
 * y rojo con error. La etiqueta y el texto de ayuda los pone quien la usa ([UciTextField]).
 */
@Composable
internal fun DesktopFieldBox(
    value: String,
    onValueChange: (String) -> Unit,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    leadingIcon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val c = ProxyUciTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(6.dp)
    val borderColor = when {
        isError -> c.danger
        focused -> MaterialTheme.colorScheme.primary
        enabled -> c.controlBorder
        else -> c.cardBorder
    }
    val textColor = if (enabled) MaterialTheme.colorScheme.onSurface else c.onSurfaceFaint

    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        textStyle = textStyle.copy(color = textColor),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        visualTransformation = visualTransformation,
        interactionSource = interaction,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { innerField ->
            Row(
                Modifier
                    .heightIn(min = 32.dp)
                    .clip(shape)
                    .background(if (enabled) c.control else c.card)
                    .border(if (focused || isError) 1.5.dp else 1.dp, borderColor, shape)
                    // Con un botón a la derecha (el ojo de la contraseña, la X del buscador), su altura ya llena la caja:
                    // con el mismo margen que los demás, el campo saldría más alto.
                    .padding(
                        start = 10.dp,
                        end = if (trailing != null) 2.dp else 10.dp,
                        top = if (trailing != null) 2.dp else 6.dp,
                        bottom = if (trailing != null) 2.dp else 6.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (leadingIcon != null) {
                    Icon(
                        leadingIcon,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = if (focused) MaterialTheme.colorScheme.primary else c.onSurfaceMuted,
                    )
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty() && placeholder != null) {
                        Text(placeholder, style = textStyle, color = c.onSurfaceFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    innerField()
                }
                trailing?.invoke()
            }
        },
    )
}
