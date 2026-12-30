package org.uci.proxy.navigation

import org.uci.proxy.core.fakes.InMemoryKeyValueStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SidebarTest {
    private val full = SidebarState()
    private val icons = SidebarState(mode = SidebarMode.ICONS, lastVisible = SidebarMode.ICONS)

    @Test
    fun `the button hides the sidebar and brings it back as it was`() {
        assertEquals(SidebarMode.HIDDEN, full.toggleHidden().mode)
        assertEquals(SidebarMode.FULL, full.toggleHidden().toggleHidden().mode)
        assertEquals(SidebarMode.ICONS, icons.toggleHidden().toggleHidden().mode)
    }

    @Test
    fun `icons only switches between full and icons and shows a hidden sidebar`() {
        assertEquals(SidebarMode.ICONS, full.toggleIconsOnly().mode)
        assertEquals(SidebarMode.FULL, icons.toggleIconsOnly().mode)
        assertEquals(SidebarMode.ICONS, full.toggleHidden().toggleIconsOnly().mode)
        assertTrue(icons.toggleHidden().iconsOnly, "oculta, la opción sigue marcada si estaba en iconos")
        assertFalse(full.iconsOnly)
    }

    @Test
    fun `dragging the edge keeps the width within limits and snaps to icons and to hidden`() {
        assertEquals(SidebarState(width = 220), full.resizedTo(220f))
        assertEquals(SidebarState.MAX_WIDTH, full.resizedTo(400f).width)
        assertEquals(SidebarState.MIN_WIDTH, full.resizedTo(130f).width)
        assertEquals(SidebarMode.ICONS, full.resizedTo(100f).mode)
        assertEquals(SidebarMode.HIDDEN, full.resizedTo(20f).mode)
        // Desde iconos, arrastrar hacia fuera la vuelve a mostrar completa.
        assertEquals(SidebarMode.FULL, icons.resizedTo(200f).mode)
    }

    @Test
    fun `hidden by dragging comes back the way it was before the drag`() {
        val hidden = icons.resizedTo(10f)

        assertEquals(SidebarMode.HIDDEN, hidden.mode)
        assertEquals(SidebarMode.ICONS, hidden.toggleHidden().mode)
    }

    @Test
    fun `double click on the edge goes back to the default width`() {
        assertEquals(SidebarState(), full.resizedTo(260f).resetWidth())
    }

    @Test
    fun `a narrow window shows a full sidebar as icons without changing the preference`() {
        assertEquals(SidebarMode.ICONS, full.shownIn(700f))
        assertEquals(SidebarMode.FULL, full.shownIn(900f))
        assertEquals(SidebarMode.HIDDEN, full.toggleHidden().shownIn(900f))
        assertEquals(SidebarState.ICONS_WIDTH, full.widthFor(full.shownIn(700f)))
    }

    @Test
    fun `the settings remember the state for the next time`() {
        val store = InMemoryKeyValueStore()
        SidebarSettings(store).update { it.resizedTo(240f).toggleHidden() }

        val reopened = SidebarSettings(store).sidebar.value

        assertEquals(SidebarState(mode = SidebarMode.HIDDEN, width = 240, lastVisible = SidebarMode.FULL), reopened)
    }

    @Test
    fun `unreadable settings fall back to the defaults`() {
        val store = InMemoryKeyValueStore().apply {
            putString("sidebar.mode", "RARO")
            putString("sidebar.width", "ancho")
            putString("sidebar.last_visible", "HIDDEN")
        }

        assertEquals(SidebarState(), SidebarSettings(store).sidebar.value)
    }
}
