package org.uci.proxy

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.Structure
import org.slf4j.LoggerFactory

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

/**
 * objc_msgSend con un número fijo de argumentos: en Apple Silicon no se puede llamar como función variádica (los
 * argumentos irían a la pila y no a los registros), así que cada forma que se usa tiene su firma.
 */
@Suppress("FunctionName")
private interface ObjC : Library {
    fun objc_getClass(name: String): Pointer?
    fun sel_registerName(name: String): Pointer
    fun objc_allocateClassPair(superclass: Pointer, name: String, extraBytes: Long): Pointer?
    fun objc_registerClassPair(cls: Pointer)
    fun class_addMethod(cls: Pointer, sel: Pointer, imp: Callback, types: String): Boolean

    fun objc_msgSend(receiver: Pointer?, selector: Pointer): Pointer?
    fun objc_msgSend(receiver: Pointer?, selector: Pointer, arg: Pointer?): Pointer?
    fun objc_msgSend(receiver: Pointer?, selector: Pointer, arg: String): Pointer?
    fun objc_msgSend(receiver: Pointer?, selector: Pointer, arg: Long): Pointer?
    fun objc_msgSend(receiver: Pointer?, selector: Pointer, first: Pointer?, second: Pointer?): Pointer?

    companion object {
        val INSTANCE: ObjC by lazy { Native.load("objc", ObjC::class.java) }
    }
}

/** objc_msgSend para los métodos que devuelven un NSRect (en arm64 vuelve en registros, como cualquier estructura). */
@Suppress("FunctionName")
private interface ObjCRect : Library {
    fun objc_msgSend(receiver: Pointer?, selector: Pointer): NSRect.ByValue

    companion object {
        val INSTANCE: ObjCRect by lazy { Native.load("objc", ObjCRect::class.java) }
    }
}

@Suppress("FunctionName")
private interface Dispatch : Library {
    fun dispatch_async_f(queue: Pointer, context: Pointer?, work: DispatchWork)

    companion object {
        val INSTANCE: Dispatch by lazy { Native.load("System", Dispatch::class.java) }

        /** La cola principal (dispatch_get_main_queue() es una macro sobre este símbolo). */
        val mainQueue: Pointer by lazy { NativeLibrary.getInstance("System").getGlobalVariableAddress("_dispatch_main_q") }
    }
}

private fun interface DispatchWork : Callback {
    fun invoke(context: Pointer?)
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
    private val objc get() = ObjC.INSTANCE
    private var item: Pointer? = null

    // Las funciones que llama AppKit tienen que seguir vivas mientras exista la ventana: si el recolector se las llevara,
    // AppKit saltaría a memoria liberada.
    private val identifiers = IdentifiersImp { _, _, _ -> arrayOf(nsString(ITEM_ID)) }
    private val itemFor = ItemImp { self, _, _, identifier, _ -> makeItem(self, identifier) }
    private val action = ActionImp { _, _, _ -> onToggle() }
    private val pending = mutableListOf<DispatchWork>()

    /**
     * Pone la barra en la ventana titulada [windowTitle]. Cuando está puesta, llama a [onInstalled] con el alto que
     * ocupan ahora la barra de título y la de herramientas (en puntos), que la app debe dejar libre arriba. Si no se
     * pudo, no lo llama y lo deja en el registro.
     */
    fun install(windowTitle: String, label: String, onInstalled: (Double) -> Unit) = onMainThread {
        try {
            val window = findWindow(windowTitle) ?: return@onMainThread log.warn("Barra de herramientas: no se encontró la ventana")
            val delegate = send(send(delegateClass(), "alloc"), "init")
            val toolbar = objc.objc_msgSend(send(cls("NSToolbar"), "alloc"), sel("initWithIdentifier:"), nsString(TOOLBAR_ID))
            objc.objc_msgSend(toolbar, sel("setDelegate:"), delegate)
            objc.objc_msgSend(toolbar, sel("setAllowsUserCustomization:"), 0L)
            objc.objc_msgSend(toolbar, sel("setDisplayMode:"), NS_TOOLBAR_DISPLAY_MODE_ICON_ONLY)
            objc.objc_msgSend(window, sel("setToolbar:"), toolbar)
            objc.objc_msgSend(window, sel("setToolbarStyle:"), NS_WINDOW_TOOLBAR_STYLE_UNIFIED)
            setLabel(label)
            // Con el contenido por debajo de la barra de título, lo que queda libre es el contentLayoutRect.
            val frame = ObjCRect.INSTANCE.objc_msgSend(window, sel("frame"))
            val layout = ObjCRect.INSTANCE.objc_msgSend(window, sel("contentLayoutRect"))
            onInstalled(frame.height - layout.height)
        } catch (e: Throwable) {
            log.warn("No se pudo poner la barra de herramientas de macOS: {}", e.message)
        }
    }

    /** Cambia el nombre del botón (lo que leen VoiceOver y el tooltip): «Ocultar barra lateral» o «Mostrar...». */
    fun update(label: String) = onMainThread { setLabel(label) }

    private fun setLabel(label: String) {
        val current = item ?: return
        val text = nsString(label)
        objc.objc_msgSend(current, sel("setLabel:"), text)
        objc.objc_msgSend(current, sel("setPaletteLabel:"), text)
        objc.objc_msgSend(current, sel("setToolTip:"), text)
        objc.objc_msgSend(current, sel("setImage:"), symbol(label))
    }

    private fun makeItem(delegate: Pointer?, identifier: Pointer?): Pointer? {
        val created = objc.objc_msgSend(send(cls("NSToolbarItem"), "alloc"), sel("initWithItemIdentifier:"), identifier)
        objc.objc_msgSend(created, sel("setTarget:"), delegate)
        objc.objc_msgSend(created, sel("setAction:"), sel(ACTION))
        objc.objc_msgSend(created, sel("setBordered:"), 1L)
        // Junto a los botones de la ventana, en la zona de navegación (macOS 11 o posterior).
        objc.objc_msgSend(created, sel("setNavigational:"), 1L)
        objc.objc_msgSend(created, sel("setImage:"), symbol("ProxyUCI"))
        item = created
        return send(created, "autorelease")
    }

    /** La clase de Objective-C que hace de delegado de la barra y de destino del botón. Se crea una sola vez. */
    private fun delegateClass(): Pointer {
        cls(DELEGATE_CLASS)?.let { return it }
        val created = objc.objc_allocateClassPair(cls("NSObject")!!, DELEGATE_CLASS, 0)
            ?: error("No se pudo crear la clase $DELEGATE_CLASS")
        objc.class_addMethod(created, sel("toolbarDefaultItemIdentifiers:"), identifiers, "@@:@")
        objc.class_addMethod(created, sel("toolbarAllowedItemIdentifiers:"), identifiers, "@@:@")
        objc.class_addMethod(created, sel("toolbar:itemForItemIdentifier:willBeInsertedIntoToolbar:"), itemFor, "@@:@@c")
        objc.class_addMethod(created, sel(ACTION), action, "v@:@")
        objc.objc_registerClassPair(created)
        return created
    }

    private fun findWindow(title: String): Pointer? {
        val windows = send(send(cls("NSApplication"), "sharedApplication"), "windows")
        val count = Pointer.nativeValue(send(windows, "count"))
        for (index in 0 until count) {
            val window = objc.objc_msgSend(windows, sel("objectAtIndex:"), index)
            val windowTitle = send(send(window, "title"), "UTF8String")?.getString(0, "UTF-8")
            if (windowTitle == title) return window
        }
        return null
    }

    /** El símbolo del sistema de la barra lateral, con [description] para VoiceOver. */
    private fun symbol(description: String): Pointer? =
        objc.objc_msgSend(cls("NSImage"), sel("imageWithSystemSymbolName:accessibilityDescription:"), nsString(SYMBOL), nsString(description))

    private fun arrayOf(element: Pointer?): Pointer? = objc.objc_msgSend(cls("NSArray"), sel("arrayWithObject:"), element)

    private fun nsString(text: String): Pointer? = objc.objc_msgSend(cls("NSString"), sel("stringWithUTF8String:"), text)

    private fun send(receiver: Pointer?, selector: String): Pointer? = objc.objc_msgSend(receiver, sel(selector))

    private fun cls(name: String): Pointer? = objc.objc_getClass(name)

    private fun sel(name: String): Pointer = objc.sel_registerName(name)

    private fun onMainThread(block: () -> Unit) {
        lateinit var work: DispatchWork
        work = DispatchWork {
            try {
                block()
            } finally {
                synchronized(pending) { pending.remove(work) }
            }
        }
        // Se guarda hasta que corra, para que el recolector no se lleve la función antes de que AppKit la llame.
        synchronized(pending) { pending.add(work) }
        Dispatch.INSTANCE.dispatch_async_f(Dispatch.mainQueue, null, work)
    }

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
