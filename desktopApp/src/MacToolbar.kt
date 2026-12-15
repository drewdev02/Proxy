package org.uci.proxy

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import org.slf4j.LoggerFactory
import java.awt.Component

/*
 * El botón de la barra lateral de macOS, nativo, en la barra de título: donde lo ponen Finder y Mail y donde lo piden
 * las Human Interface Guidelines («show or hide a sidebar appear at the far leading edge» de la barra de herramientas).
 *
 * Compose no puede ponerlo ahí: con el contenido dibujado por debajo de una barra de título transparente, macOS se queda
 * los clics de esa franja para arrastrar la ventana y no le llegan a Java (JDK-6491619). Así que se le añade a la ventana
 * una NSToolbar de verdad con un NSToolbarItem, hablando con AppKit por JNA. Al ser un control del sistema, VoiceOver,
 * el teclado, el tooltip y el aspecto los da macOS.
 *
 * Todo lo que toca AppKit corre en su hilo principal (que en Java no es el de Swing), con dispatch_async_f. Si algo
 * falla, la app no se entera más que por [install], que no llama a su aviso: el botón sigue dentro de la barra lateral.
 */

/** NSRect: cuatro CGFloat (double en 64 bits). Solo hace falta para medir la barra de título. */
@Structure.FieldOrder("x", "y", "width", "height")
open class NSRect : Structure() {
    @JvmField var x = 0.0
    @JvmField var y = 0.0
    @JvmField var width = 0.0
    @JvmField var height = 0.0

    class ByValue : NSRect(), Structure.ByValue
}

/** objc_msgSend para los métodos que devuelven un NSRect (en arm64 vuelve en registros, como cualquier estructura). */
@Suppress("FunctionName")
private interface ObjCRect : Library {
    fun objc_msgSend(receiver: Pointer?, selector: Pointer): NSRect.ByValue

    companion object {
        val INSTANCE: ObjCRect by lazy { Native.load("objc", ObjCRect::class.java) }
    }
}

private fun interface IdentifiersImp : Callback {
    fun invoke(self: Pointer?, selector: Pointer?, toolbar: Pointer?): Pointer?
}

private fun interface ItemImp : Callback {
    fun invoke(self: Pointer?, selector: Pointer?, toolbar: Pointer?, identifier: Pointer?, willBeInserted: Byte): Pointer?
}

private fun interface ActionImp : Callback {
    fun invoke(self: Pointer?, selector: Pointer?, sender: Pointer?)
}

/**
 * La barra de herramientas nativa de la ventana de ProxyUCI, con el botón de la barra lateral.
 *
 * @param onToggle lo que hace el botón (ocultar o mostrar la barra lateral). Se llama en el hilo principal de AppKit.
 */
internal class MacSidebarToolbar(private val onToggle: () -> Unit) {
    private val log = LoggerFactory.getLogger("ProxyUCI")
    private var item: Pointer? = null

    // Las funciones que llama AppKit tienen que seguir vivas mientras exista la ventana: si el recolector se las llevara,
    // AppKit saltaría a memoria liberada.
    private val identifiers = IdentifiersImp { _, _, _ -> arrayOf(ObjC.nsString(ITEM_ID)) }
    private val itemFor = ItemImp { self, _, _, identifier, _ -> makeItem(self, identifier) }
    private val action = ActionImp { _, _, _ -> onToggle() }

    /**
     * Pone la barra en [awtWindow], que ya tiene que estar en pantalla; se llama desde el hilo de Swing. Cuando está puesta,
     * llama a [onInstalled] con el alto que ocupan ahora la barra de título y la de herramientas (en puntos), que la app
     * debe dejar libre arriba. Si no se pudo, no lo llama y lo deja en el registro.
     */
    fun install(awtWindow: Component, label: String, onInstalled: (Double) -> Unit) {
        // La NSView de la ventana, por JAWT: no depende del título (ni del idioma, ni de que haya otra ventana igual).
        val view = try {
            Native.getComponentPointer(awtWindow)
        } catch (e: Throwable) {
            return log.warn("Barra de herramientas: no se pudo obtener la vista nativa de la ventana: {}", e.message)
        }
        ObjC.onMainThread { install(view, label, onInstalled) }
    }

    private fun install(view: Pointer?, label: String, onInstalled: (Double) -> Unit) {
        try {
            val window = ObjC.send(view, "window") ?: return log.warn("Barra de herramientas: no se encontró la ventana")
            val delegate = ObjC.new(delegateClass())
            val toolbar = ObjC.send(ObjC.send(ObjC.cls("NSToolbar"), "alloc"), "initWithIdentifier:", ObjC.nsString(TOOLBAR_ID))
            ObjC.send(toolbar, "setDelegate:", delegate)
            ObjC.send(toolbar, "setAllowsUserCustomization:", 0L)
            ObjC.send(toolbar, "setDisplayMode:", NS_TOOLBAR_DISPLAY_MODE_ICON_ONLY)
            ObjC.send(window, "setToolbar:", toolbar)
            ObjC.send(window, "setToolbarStyle:", NS_WINDOW_TOOLBAR_STYLE_UNIFIED)
            setLabel(label)
            // Con el contenido por debajo de la barra de título, lo que queda libre es el contentLayoutRect.
            val frame = ObjCRect.INSTANCE.objc_msgSend(window, ObjC.sel("frame"))
            val layout = ObjCRect.INSTANCE.objc_msgSend(window, ObjC.sel("contentLayoutRect"))
            onInstalled(frame.height - layout.height)
        } catch (e: Throwable) {
            log.warn("No se pudo poner la barra de herramientas de macOS: {}", e.message)
        }
    }

    /** Cambia el nombre del botón (lo que leen VoiceOver y el tooltip): «Ocultar barra lateral» o «Mostrar...». */
    fun update(label: String) = ObjC.onMainThread { setLabel(label) }

    private fun setLabel(label: String) {
        val current = item ?: return
        val text = ObjC.nsString(label)
        ObjC.send(current, "setLabel:", text)
        ObjC.send(current, "setPaletteLabel:", text)
        ObjC.send(current, "setToolTip:", text)
        ObjC.send(current, "setImage:", symbol(label))
    }

    private fun makeItem(delegate: Pointer?, identifier: Pointer?): Pointer? {
        val created = ObjC.send(ObjC.send(ObjC.cls("NSToolbarItem"), "alloc"), "initWithItemIdentifier:", identifier)
        ObjC.send(created, "setTarget:", delegate)
        ObjC.send(created, "setAction:", ObjC.sel(ACTION))
        ObjC.send(created, "setBordered:", 1L)
        // Junto a los botones de la ventana, en la zona de navegación (macOS 11 o posterior).
        ObjC.send(created, "setNavigational:", 1L)
        ObjC.send(created, "setImage:", symbol("ProxyUCI"))
        item = created
        return ObjC.send(created, "autorelease")
    }

    /** La clase de Objective-C que hace de delegado de la barra y de destino del botón. Se crea una sola vez. */
    private fun delegateClass(): Pointer = ObjC.registerClass(
        DELEGATE_CLASS,
        listOf(
            ObjCMethod("toolbarDefaultItemIdentifiers:", identifiers, "@@:@"),
            ObjCMethod("toolbarAllowedItemIdentifiers:", identifiers, "@@:@"),
            ObjCMethod("toolbar:itemForItemIdentifier:willBeInsertedIntoToolbar:", itemFor, "@@:@@c"),
            ObjCMethod(ACTION, action, "v@:@"),
        ),
    )

    /** El símbolo del sistema de la barra lateral, con [description] para VoiceOver. */
    private fun symbol(description: String): Pointer? =
        ObjC.send(ObjC.cls("NSImage"), "imageWithSystemSymbolName:accessibilityDescription:", ObjC.nsString(SYMBOL), ObjC.nsString(description))

    private fun arrayOf(element: Pointer?): Pointer? = ObjC.send(ObjC.cls("NSArray"), "arrayWithObject:", element)

    private companion object {
        const val TOOLBAR_ID = "org.uci.proxy.toolbar"
        const val ITEM_ID = "org.uci.proxy.toggleSidebar"
        const val DELEGATE_CLASS = "ProxyUCIToolbarDelegate"
        const val ACTION = "proxyUciToggleSidebar:"
        const val SYMBOL = "sidebar.left"
        const val NS_TOOLBAR_DISPLAY_MODE_ICON_ONLY = 2L
        const val NS_WINDOW_TOOLBAR_STYLE_UNIFIED = 3L // NSWindowToolbarStyle: automatic 0, expanded 1, preference 2, unified 3
    }
}
