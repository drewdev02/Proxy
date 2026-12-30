package org.uci.proxy

import com.sun.jna.Callback
import com.sun.jna.CallbackReference
import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import org.slf4j.LoggerFactory

/*
 * Notificaciones de macOS con UNUserNotificationCenter, hablando con el sistema por JNA (como MacToolbar.kt).
 *
 * TrayIcon.displayMessage de Java no sirve aquí: no deja rastro de por qué macOS no muestra el aviso. Esta versión pide el
 * permiso ella misma, deja en el registro lo que contesta macOS, y muestra el aviso también con la app delante (el
 * delegado contesta «banner y lista»).
 *
 * Varias funciones de esta API contestan con «bloques» de Objective-C. Un bloque se construye a mano: una estructura con
 * el puntero a la función, y como no captura nada es un bloque global (no se copia ni se libera).
 */

private fun interface AuthorizationReply : Callback {
    fun invoke(block: Pointer?, granted: Byte, error: Pointer?)
}

private fun interface ErrorReply : Callback {
    fun invoke(block: Pointer?, error: Pointer?)
}

private fun interface WillPresentImp : Callback {
    fun invoke(self: Pointer?, selector: Pointer?, center: Pointer?, notification: Pointer?, completion: Pointer?)
}

/** Las notificaciones de macOS. Solo funciona en la app empaquetada (ProxyUCI.app): sin ella no hay identificador. */
internal class MacNotifications {
    private val log = LoggerFactory.getLogger("ProxyUCI")

    // Lo que macOS llama más tarde tiene que seguir vivo: las funciones y la memoria de los bloques.
    private val onAuthorization = AuthorizationReply { _, granted, error ->
        if (granted.toInt() != 0) log.info("Notificaciones de macOS: permitidas") else log.warn("Notificaciones de macOS: no permitidas ({})", describe(error))
    }
    private val onAdded = ErrorReply { _, error -> if (error != null) log.warn("Notificación no enviada: {}", describe(error)) }
    private val willPresent = WillPresentImp { _, _, _, _, completion -> callBlock(completion, PRESENT_BANNER_AND_LIST) }
    private val authorizationBlock by lazy { globalBlock(onAuthorization) }
    private val addedBlock by lazy { globalBlock(onAdded) }
    private var center: Pointer? = null

    /**
     * Si el proceso es una app empaquetada (su paquete es un `.app`): fuera de una, UNUserNotificationCenter aborta el
     * proceso. No basta con mirar el identificador: el JDK lo trae aunque no sea una app (`net.java…`, `com.oracle…` y,
     * con el runtime de JetBrains, `com.jetbrains.jbr.java`).
     */
    val available: Boolean by lazy {
        try {
            val bundle = ObjC.send(ObjC.cls("NSBundle"), "mainBundle")
            ObjC.string(ObjC.send(bundle, "bundlePath"))?.endsWith(".app") == true
        } catch (e: Throwable) {
            false
        }
    }

    /** Pide el permiso (macOS solo pregunta la primera vez) y prepara el delegado. */
    fun start() {
        if (!available) return log.info("Notificaciones de macOS: sin app empaquetada, no se usan")
        try {
            NativeLibrary.getInstance("/System/Library/Frameworks/UserNotifications.framework/UserNotifications")
            val current = ObjC.send(ObjC.cls("UNUserNotificationCenter"), "currentNotificationCenter") ?: return
            center = current
            ObjC.send(current, "setDelegate:", ObjC.new(delegateClass()))
            ObjC.send(current, "requestAuthorizationWithOptions:completionHandler:", AUTH_ALERT_AND_SOUND, authorizationBlock)
        } catch (e: Throwable) {
            log.warn("No se pudieron preparar las notificaciones de macOS: {}", e.message)
        }
    }

    fun show(title: String, message: String) {
        val current = center ?: return
        try {
            val content = ObjC.new(ObjC.cls("UNMutableNotificationContent"))
            ObjC.send(content, "setTitle:", ObjC.nsString(title))
            ObjC.send(content, "setBody:", ObjC.nsString(message))
            val id = ObjC.nsString("org.uci.proxy.${System.nanoTime()}")
            val request = ObjC.send(ObjC.cls("UNNotificationRequest"), "requestWithIdentifier:content:trigger:", id, content, null)
            ObjC.send(current, "addNotificationRequest:withCompletionHandler:", request, addedBlock)
        } catch (e: Throwable) {
            log.warn("No se pudo enviar la notificación: {}", e.message)
        }
    }

    /** El delegado del centro: decide que los avisos se muestran aunque la app esté delante. */
    private fun delegateClass(): Pointer = ObjC.registerClass(
        DELEGATE,
        listOf(ObjCMethod("userNotificationCenter:willPresentNotification:withCompletionHandler:", willPresent, "v@:@@@?")),
    )

    /** Un bloque global de Objective-C que llama a [function]. */
    private fun globalBlock(function: Callback): Memory {
        val descriptor = Memory(16).apply {
            setLong(0, 0) // reserved
            setLong(8, BLOCK_LITERAL_SIZE) // size
        }
        return Memory(BLOCK_LITERAL_SIZE).apply {
            setPointer(0, NativeLibrary.getInstance("System").getGlobalVariableAddress("_NSConcreteGlobalBlock"))
            setInt(8, BLOCK_IS_GLOBAL)
            setInt(12, 0)
            setPointer(16, CallbackReference.getFunctionPointer(function))
            setPointer(24, descriptor)
            // El descriptor tiene que vivir lo mismo que el bloque.
            descriptors += descriptor
        }
    }

    private val descriptors = mutableListOf<Memory>()

    /** Llama a un bloque que nos pasó macOS (el de «cómo mostrar el aviso») con [options]. */
    private fun callBlock(block: Pointer?, options: Long) {
        val invoke = block?.getPointer(16) ?: return
        Function.getFunction(invoke).invoke(Void::class.java, arrayOf(block, options))
    }

    private fun describe(error: Pointer?): String =
        error?.let { ObjC.string(ObjC.send(it, "localizedDescription")) } ?: "sin detalle"

    private companion object {
        const val DELEGATE = "ProxyUCINotificationDelegate"
        const val BLOCK_IS_GLOBAL = 1 shl 28
        const val BLOCK_LITERAL_SIZE = 32L

        /** UNAuthorizationOptionSound (1 << 1) | UNAuthorizationOptionAlert (1 << 2). */
        const val AUTH_ALERT_AND_SOUND = 6L

        /** UNNotificationPresentationOptionList (1 << 3) | UNNotificationPresentationOptionBanner (1 << 4). */
        const val PRESENT_BANNER_AND_LIST = 24L
    }
}
