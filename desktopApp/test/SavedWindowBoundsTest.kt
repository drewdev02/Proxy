package org.uci.proxy

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import org.uci.proxy.core.fakes.InMemoryKeyValueStore
import kotlin.test.Test
import kotlin.test.assertEquals

class SavedWindowBoundsTest {
    private val store = InMemoryKeyValueStore()

    @Test
    fun `the first time the system places the window at the default size`() {
        val bounds = SavedWindowBounds(store) { true }

        assertEquals(WindowPosition.PlatformDefault, bounds.position)
        assertEquals(SavedWindowBounds.DEFAULT_SIZE, bounds.size)
    }

    @Test
    fun `it opens where it was left`() {
        SavedWindowBounds(store) { true }.save(WindowPosition(120.dp, 80.dp), DpSize(900.dp, 700.dp))

        val reopened = SavedWindowBounds(store) { true }

        assertEquals(WindowPosition(120.dp, 80.dp), reopened.position)
        assertEquals(DpSize(900.dp, 700.dp), reopened.size)
    }

    @Test
    fun `a window on a screen that is gone keeps its size but the system places it`() {
        SavedWindowBounds(store) { true }.save(WindowPosition(3000.dp, 80.dp), DpSize(900.dp, 700.dp))

        val reopened = SavedWindowBounds(store) { false }

        assertEquals(WindowPosition.PlatformDefault, reopened.position)
        assertEquals(DpSize(900.dp, 700.dp), reopened.size)
    }

    @Test
    fun `a size below the minimum or unreadable is ignored`() {
        SavedWindowBounds(store) { true }.save(WindowPosition(10.dp, 10.dp), DpSize(200.dp, 200.dp))
        assertEquals(SavedWindowBounds.DEFAULT_SIZE, SavedWindowBounds(store) { true }.size)

        store.putString("window.width", "ancho")
        assertEquals(SavedWindowBounds.DEFAULT_SIZE, SavedWindowBounds(store) { true }.size)
    }

    @Test
    fun `a position chosen by the system is not saved`() {
        SavedWindowBounds(store) { true }.save(WindowPosition.PlatformDefault, DpSize(900.dp, 700.dp))

        assertEquals(SavedWindowBounds.DEFAULT_SIZE, SavedWindowBounds(store) { true }.size)
    }

}
