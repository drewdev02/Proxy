package org.uci.proxy

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer

/*
 * Lo común de hablar con AppKit por JNA (MacToolbar.kt, MacNotifications.kt). Ver docs/adr/0009-appkit-por-jna.md.
 */

/** Un método de una clase de Objective-C creada en tiempo de ejecución. [imp] tiene que seguir vivo mientras exista. */
internal class ObjCMethod(val selector: String, val imp: Callback, val types: String)

/** El runtime de Objective-C y la cola principal de AppKit. */
@Suppress("FunctionName")
internal object ObjC {
    /**
     * objc_msgSend con un número fijo de argumentos: en Apple Silicon no se puede llamar como función variádica (los
     * argumentos irían a la pila y no a los registros), así que cada forma que se usa tiene su firma.
     */
    private interface Runtime : Library {
        fun objc_getClass(name: String): Pointer?
        fun sel_registerName(name: String): Pointer
        fun objc_allocateClassPair(superclass: Pointer, name: String, extraBytes: Long): Pointer?
        fun objc_registerClassPair(cls: Pointer)
        fun class_addMethod(cls: Pointer, sel: Pointer, imp: Callback, types: String): Boolean

        fun objc_msgSend(receiver: Pointer?, selector: Pointer): Pointer?
        fun objc_msgSend(receiver: Pointer?, selector: Pointer, arg: Pointer?): Pointer?
        fun objc_msgSend(receiver: Pointer?, selector: Pointer, arg: String): Pointer?
        fun objc_msgSend(receiver: Pointer?, selector: Pointer, arg: Long): Pointer?
        fun objc_msgSend(receiver: Pointer?, selector: Pointer, first: Long, second: Pointer?): Pointer?
        fun objc_msgSend(receiver: Pointer?, selector: Pointer, first: Pointer?, second: Pointer?): Pointer?
        fun objc_msgSend(receiver: Pointer?, selector: Pointer, first: Pointer?, second: Pointer?, third: Pointer?): Pointer?
    }

    private interface Dispatch : Library {
        fun dispatch_async_f(queue: Pointer, context: Pointer?, work: DispatchWork)
    }

    private fun interface DispatchWork : Callback {
        fun invoke(context: Pointer?)
    }

    private val runtime: Runtime by lazy { Native.load("objc", Runtime::class.java) }
    private val dispatch: Dispatch by lazy { Native.load("System", Dispatch::class.java) }

    /** La cola principal (dispatch_get_main_queue() es una macro sobre este símbolo). */
    private val mainQueue: Pointer by lazy { NativeLibrary.getInstance("System").getGlobalVariableAddress("_dispatch_main_q") }

    /** Lo enviado al hilo principal que aún no ha corrido: se guarda para que el recolector no se lo lleve antes. */
    private val pending = mutableListOf<DispatchWork>()

    fun cls(name: String): Pointer? = runtime.objc_getClass(name)

    fun sel(name: String): Pointer = runtime.sel_registerName(name)

    fun send(receiver: Pointer?, selector: String): Pointer? = runtime.objc_msgSend(receiver, sel(selector))

    fun send(receiver: Pointer?, selector: String, arg: Pointer?): Pointer? = runtime.objc_msgSend(receiver, sel(selector), arg)

    fun send(receiver: Pointer?, selector: String, arg: Long): Pointer? = runtime.objc_msgSend(receiver, sel(selector), arg)

    fun send(receiver: Pointer?, selector: String, first: Long, second: Pointer?): Pointer? =
        runtime.objc_msgSend(receiver, sel(selector), first, second)

    fun send(receiver: Pointer?, selector: String, first: Pointer?, second: Pointer?): Pointer? =
        runtime.objc_msgSend(receiver, sel(selector), first, second)

    fun send(receiver: Pointer?, selector: String, first: Pointer?, second: Pointer?, third: Pointer?): Pointer? =
        runtime.objc_msgSend(receiver, sel(selector), first, second, third)

    fun nsString(text: String): Pointer? = runtime.objc_msgSend(cls("NSString"), sel("stringWithUTF8String:"), text)

    /** El texto de un NSString, o null si no hay. */
    fun string(nsString: Pointer?): String? = send(nsString, "UTF8String")?.getString(0, "UTF-8")

    /** Una instancia nueva de [className] (`alloc` e `init`). */
    fun new(className: Pointer?): Pointer? = send(send(className, "alloc"), "init")

    /** La clase [name], subclase de NSObject con [methods]. Se crea la primera vez; después se devuelve la ya creada. */
    fun registerClass(name: String, methods: List<ObjCMethod>): Pointer {
        cls(name)?.let { return it }
        val created = runtime.objc_allocateClassPair(cls("NSObject")!!, name, 0) ?: error("No se pudo crear la clase $name")
        methods.forEach { runtime.class_addMethod(created, sel(it.selector), it.imp, it.types) }
        runtime.objc_registerClassPair(created)
        return created
    }

    /** Corre [block] en el hilo principal de AppKit, que en Java no es el de Swing. */
    fun onMainThread(block: () -> Unit) {
        lateinit var work: DispatchWork
        work = DispatchWork {
            try {
                block()
            } finally {
                synchronized(pending) { pending.remove(work) }
            }
        }
        synchronized(pending) { pending.add(work) }
        dispatch.dispatch_async_f(mainQueue, null, work)
    }
}
