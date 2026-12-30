package org.uci.proxy.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.uci.proxy.theme.ProxyUciTheme
import org.uci.proxy.ui.components.UciReorderableList
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

/** Arrastrar filas de [UciReorderableList] con eventos de puntero de verdad, en una escena sin ventana. */
class ReorderableListTest {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `a second drag moves the row that is there now, not the one that was there before the first`() {
        var items by mutableStateOf(listOf("A", "B", "C"))
        // Como la pantalla de Ajustes: el onMove de cada composición lee la lista de esa composición.
        val rowCenters = mutableMapOf<String, Float>()
        var handleX = 0f

        val executor = Executors.newSingleThreadExecutor { Thread(it, "reorder-test").apply { isDaemon = true } }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            runBlocking(dispatcher) {
                ImageComposeScene(width = 400, height = 400, density = Density(1f), coroutineContext = dispatcher) {
                    ProxyUciTheme {
                        val current = items
                        UciReorderableList(
                            items = current,
                            onMove = { from, to -> items = current.toMutableList().apply { add(to, removeAt(from)) } },
                        ) { item ->
                            Box(
                                Modifier.fillMaxWidth().height(40.dp).onGloballyPositioned {
                                    val bounds = it.boundsInRoot()
                                    rowCenters[item] = bounds.center.y
                                    // El asa está a la izquierda del contenido: 40 dp de ancho y 8 dp de separación.
                                    handleX = bounds.left - 8f - 20f
                                },
                            )
                        }
                    }
                }.use { scene ->
                    var time = 0L
                    suspend fun frame() {
                        time += 16_000_000
                        scene.render(time)
                        yield()
                    }

                    suspend fun dragDownOneRow(item: String) {
                        val start = Offset(handleX, rowCenters.getValue(item))
                        val step = abs(rowCenters.getValue("B") - rowCenters.getValue("A"))
                        scene.sendPointerEvent(PointerEventType.Press, start, type = PointerType.Touch)
                        frame()
                        for (i in 1..10) {
                            scene.sendPointerEvent(PointerEventType.Move, start + Offset(0f, step * i / 10f), type = PointerType.Touch)
                            frame()
                        }
                        scene.sendPointerEvent(PointerEventType.Release, start + Offset(0f, step), type = PointerType.Touch)
                        repeat(30) { frame() }
                    }

                    repeat(3) { frame() }
                    dragDownOneRow("A")
                    assertEquals(listOf("B", "A", "C"), items)

                    dragDownOneRow("B")
                    assertEquals(listOf("A", "B", "C"), items)
                }
            }
        } finally {
            dispatcher.close()
        }
    }
}
