package org.uci.proxy.logs

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.uci.proxy.core.model.LogEntry
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.theme.ProxyUciTheme
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** El registro sigue al último mensaje, también cuando el búfer está lleno y cada mensaje nuevo empuja fuera al más viejo. */
class LogsFollowTest {
    private fun entries(ids: LongRange) = ids.map { LogEntry(it, 1_700_000_000_000 + it, LogLevel.INFO, "Relay", "Mensaje $it") }

    @Test
    fun `with a full buffer a new message still scrolls the list to the end`() {
        var state by mutableStateOf(LogsUiState(entries = entries(0L..199L), total = 200))
        val listState = LazyListState()

        val executor = Executors.newSingleThreadExecutor { Thread(it, "logs-follow-test").apply { isDaemon = true } }
        val dispatcher = executor.asCoroutineDispatcher()
        try {
            runBlocking(dispatcher) {
                ImageComposeScene(width = 412, height = 900, density = Density(1f), coroutineContext = dispatcher) {
                    ProxyUciTheme {
                        LogsScreen(state, onBack = null, onLevelChange = {}, onTogglePause = {}, onClear = {}, onCopy = {}, listState = listState)
                    }
                }.use { scene ->
                    var time = 0L
                    suspend fun frames() = repeat(5) {
                        time += 16_000_000
                        scene.render(time)
                        yield()
                    }

                    frames()
                    assertFalse(listState.canScrollForward, "empieza al final")

                    // El búfer lleno: entran del 200 al 204 y salen los cinco más viejos, así que la lista sigue teniendo
                    // 200 mensajes.
                    state = state.copy(entries = entries(5L..204L))
                    frames()

                    assertFalse(listState.canScrollForward, "sigue al final")
                    assertEquals(204L, listState.layoutInfo.visibleItemsInfo.last().key)
                }
            }
        } finally {
            dispatcher.close()
        }
    }
}
