package org.uci.proxy.theme

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Cómo responde un control al ratón y al teclado en el escritorio, en lugar de la onda de Material (que es de pantallas
 * táctiles): un velo suave al pasar el ratón, algo más fuerte al pulsar, y un anillo del color de acento cuando el foco
 * llega con el tabulador, como en macOS.
 *
 * @param shape la forma del control, para que el velo y el anillo sigan sus esquinas.
 */
internal class DesktopIndication(
    private val shape: Shape = RectangleShape,
    private val focusColor: Color = Cyan,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Node(interactionSource, shape, focusColor)

    override fun equals(other: Any?) = other is DesktopIndication && other.shape == shape && other.focusColor == focusColor

    override fun hashCode() = 31 * shape.hashCode() + focusColor.hashCode()

    private class Node(
        private val interactionSource: InteractionSource,
        private val shape: Shape,
        private val focusColor: Color,
    ) : Modifier.Node(),
        DrawModifierNode {
        private var hovers = 0
        private var presses = 0
        private var focuses = 0

        override fun onAttach() {
            coroutineScope.launch {
                interactionSource.interactions.collect { interaction ->
                    when (interaction) {
                        is HoverInteraction.Enter -> hovers++
                        is HoverInteraction.Exit -> hovers--
                        is PressInteraction.Press -> presses++
                        is PressInteraction.Release, is PressInteraction.Cancel -> presses--
                        is FocusInteraction.Focus -> focuses++
                        is FocusInteraction.Unfocus -> focuses--
                    }
                    invalidateDraw()
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            val veil = when {
                presses > 0 -> PRESSED
                hovers > 0 -> HOVERED
                else -> null
            }
            if (veil == null && focuses <= 0) return
            val outline = shape.createOutline(size, layoutDirection, this)
            veil?.let { drawOutline(outline, it) }
            if (focuses > 0) drawOutline(outline, focusColor, style = Stroke(width = 2.dp.toPx()))
        }
    }

    private companion object {
        // El tema es oscuro: un velo claro realza sin cambiar el color del control.
        val HOVERED = Color.White.copy(alpha = 0.06f)
        val PRESSED = Color.White.copy(alpha = 0.12f)
    }
}
