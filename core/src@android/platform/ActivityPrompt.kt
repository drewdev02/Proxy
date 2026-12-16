package org.uci.proxy.core.platform

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Puente hacia un diálogo del sistema que solo una Activity puede mostrar.
 *
 * La Activity en pantalla se registra con [attach] y se retira con [detach]; quien necesita el
 * diálogo llama a [show] y espera el resultado sin conocer la Activity.
 *
 * Todo su estado vive en el hilo principal ([main]), el de la Activity. Si se pide el diálogo mientras ya está abierto,
 * no se abre otro: quien llega después espera la misma respuesta.
 */
class ActivityPrompt(private val main: CoroutineDispatcher) {
    /** Lanza el diálogo y avisa del resultado. */
    fun interface Launcher {
        fun launch(onResult: (accepted: Boolean) -> Unit)
    }

    private var launcher: Launcher? = null

    /** Quienes esperan el diálogo abierto. Vacío: no hay ninguno abierto. */
    private val waiting = mutableListOf<CancellableContinuation<Boolean>>()

    /** Desde el hilo principal. */
    fun attach(launcher: Launcher) {
        this.launcher = launcher
    }

    /** Desde el hilo principal. */
    fun detach() {
        launcher = null
        // Sin Activity ya no llegará respuesta: quien esperaba recibe una negativa en vez de quedarse colgado.
        answer(false)
    }

    /** Devuelve false si no hay ninguna Activity que pueda mostrar el diálogo. */
    suspend fun show(): Boolean = withContext(main) {
        val current = launcher ?: return@withContext false
        suspendCancellableCoroutine { continuation ->
            // Quien deja de esperar se queda en la lista hasta la respuesta, que ya no lo reanuda: así la lista solo se
            // toca en el hilo principal.
            waiting += continuation
            if (waiting.size == 1) {
                try {
                    current.launch(::answer)
                } catch (e: Exception) {
                    // El diálogo no llegó a abrirse (sin Activity que lo atienda, por ejemplo): nadie queda esperando y
                    // quien lo pidió recibe la excepción, como antes.
                    waiting.clear()
                    throw e
                }
            }
        }
    }

    private fun answer(accepted: Boolean) {
        val all = waiting.toList()
        waiting.clear()
        // Reanudar una espera cancelada no hace nada.
        all.forEach { it.resume(accepted) }
    }
}
