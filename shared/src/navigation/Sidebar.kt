package org.uci.proxy.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.uci.proxy.core.port.KeyValueStore

/** Cómo se ve la barra lateral del escritorio. */
enum class SidebarMode {
    /** Icono y nombre de cada pantalla. */
    FULL,

    /** Solo los iconos; el nombre sale al dejar el ratón encima. */
    ICONS,

    /** Oculta: el contenido ocupa todo el ancho. */
    HIDDEN,
}

/**
 * La barra lateral del escritorio: cómo se ve, su ancho cuando está completa y cómo estaba antes de ocultarla (para
 * volver igual al mostrarla). Las reglas para cambiarla están aquí, sin nada de la interfaz, para poder probarlas.
 */
data class SidebarState(
    val mode: SidebarMode = SidebarMode.FULL,
    val width: Int = DEFAULT_WIDTH,
    val lastVisible: SidebarMode = SidebarMode.FULL,
) {
    /** Oculta la barra o, si ya lo estaba, la vuelve a mostrar como estaba: lo que hace el botón y ⌃⌘S. */
    fun toggleHidden(): SidebarState =
        if (mode == SidebarMode.HIDDEN) copy(mode = lastVisible) else copy(mode = SidebarMode.HIDDEN, lastVisible = mode)

    /** Pasa a [mode] (desde los menús). Ocultarla recuerda cómo estaba. */
    fun show(mode: SidebarMode): SidebarState = when (mode) {
        SidebarMode.HIDDEN -> if (this.mode == SidebarMode.HIDDEN) this else toggleHidden()
        else -> copy(mode = mode, lastVisible = mode)
    }

    /** «Solo iconos» del menú: cambia entre completa y solo iconos; si estaba oculta, la muestra así. */
    fun toggleIconsOnly(): SidebarState {
        val iconsNow = (if (mode == SidebarMode.HIDDEN) lastVisible else mode) == SidebarMode.ICONS
        return show(if (iconsNow) SidebarMode.FULL else SidebarMode.ICONS)
    }

    /** Si la opción «Solo iconos» está marcada: también con la barra oculta, si así estaba antes. */
    val iconsOnly: Boolean get() = (if (mode == SidebarMode.HIDDEN) lastVisible else mode) == SidebarMode.ICONS

    /**
     * Cómo se ve la barra mientras se arrastra su borde hasta [draggedWidth]: por debajo de [ICONS_BELOW] se queda en
     * iconos, por debajo de [HIDE_BELOW] se oculta, y completa nunca sale de [MIN_WIDTH]..[MAX_WIDTH].
     */
    fun resizedTo(draggedWidth: Float): SidebarState = when {
        draggedWidth < HIDE_BELOW -> copy(mode = SidebarMode.HIDDEN, lastVisible = if (mode == SidebarMode.HIDDEN) lastVisible else mode)
        draggedWidth < ICONS_BELOW -> copy(mode = SidebarMode.ICONS, lastVisible = SidebarMode.ICONS)
        else -> copy(
            mode = SidebarMode.FULL,
            lastVisible = SidebarMode.FULL,
            width = draggedWidth.toInt().coerceIn(MIN_WIDTH, MAX_WIDTH),
        )
    }

    /** El doble clic en el borde: completa y con el ancho de siempre. */
    fun resetWidth(): SidebarState = SidebarState()

    /**
     * Cómo se ve con la ventana de [windowWidth] dp: completa en una ventana estrecha se muestra en iconos mientras
     * siga estrecha, sin cambiar la preferencia. Oculta sigue oculta.
     */
    fun shownIn(windowWidth: Float): SidebarMode =
        if (mode == SidebarMode.FULL && windowWidth < NARROW_WINDOW) SidebarMode.ICONS else mode

    /** El ancho que ocupa la barra mostrada como [shown]. */
    fun widthFor(shown: SidebarMode): Int = when (shown) {
        SidebarMode.FULL -> width
        SidebarMode.ICONS -> ICONS_WIDTH
        SidebarMode.HIDDEN -> 0
    }

    companion object {
        const val DEFAULT_WIDTH = 180
        const val MIN_WIDTH = 160
        const val MAX_WIDTH = 280
        const val ICONS_WIDTH = 60

        /** Al arrastrar el borde: por debajo de esto, solo iconos... */
        const val ICONS_BELOW = 120f

        /** ...y por debajo de esto, oculta. */
        const val HIDE_BELOW = 36f

        /** Con la ventana más estrecha que esto, la barra completa se muestra en iconos. */
        const val NARROW_WINDOW = 760f
    }
}

/** Guarda [SidebarState] en los ajustes de la app, para abrirla la próxima vez como se dejó. */
class SidebarSettings(private val store: KeyValueStore) {
    private val state = MutableStateFlow(load())
    val sidebar: StateFlow<SidebarState> = state.asStateFlow()

    fun update(change: (SidebarState) -> SidebarState) {
        val next = change(state.value)
        if (next == state.value) return
        state.value = next
        store.putString(MODE, next.mode.name)
        store.putString(LAST_VISIBLE, next.lastVisible.name)
        store.putString(WIDTH, next.width.toString())
    }

    private fun load(): SidebarState {
        val default = SidebarState()
        fun mode(key: String, fallback: SidebarMode) = store.getString(key)?.let { name -> SidebarMode.entries.firstOrNull { it.name == name } } ?: fallback
        val lastVisible = mode(LAST_VISIBLE, default.lastVisible).takeIf { it != SidebarMode.HIDDEN } ?: SidebarMode.FULL
        return SidebarState(
            mode = mode(MODE, default.mode),
            width = store.getString(WIDTH)?.toIntOrNull()?.coerceIn(SidebarState.MIN_WIDTH, SidebarState.MAX_WIDTH) ?: default.width,
            lastVisible = lastVisible,
        )
    }

    private companion object {
        const val MODE = "sidebar.mode"
        const val LAST_VISIBLE = "sidebar.last_visible"
        const val WIDTH = "sidebar.width"
    }
}
