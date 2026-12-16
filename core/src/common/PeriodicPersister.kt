package org.uci.proxy.core.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.Duration

/**
 * El bucle de los grabadores que pasan a disco lo que se acumula en memoria: al arrancar hace lo que se le pide y
 * luego guarda cada [saveInterval] y poda cada [pruneInterval].
 *
 * Quien lo usa pone su propio cerrojo entre guardar, podar y lo que añada, y envuelve cada paso en [retryLater] para
 * que un fallo se reintente en la siguiente vuelta.
 */
class PeriodicPersister(
    dispatchers: AppDispatchers,
    private val clock: Clock,
    private val saveInterval: Duration,
    private val pruneInterval: Duration,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.background)
    private var job: Job? = null

    /** Lanza otra tarea del grabador donde corre el bucle. */
    fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    /** Empieza el bucle. Llamarlo otra vez no hace nada. */
    fun start(
        onStart: suspend CoroutineScope.() -> Unit,
        save: suspend () -> Unit,
        prune: suspend () -> Unit,
    ): Job = job ?: scope.launch {
        onStart()
        var lastPrune = clock.now()
        while (isActive) {
            delay(saveInterval)
            save()
            if (clock.now() - lastPrune >= pruneInterval) {
                prune()
                lastPrune = clock.now()
            }
        }
    }.also { job = it }

    fun stop() {
        job?.cancel()
        job = null
    }
}

/** Hace [block] y deja pasar cualquier fallo que no sea una cancelación: lo pendiente se reintenta en la siguiente vuelta. */
inline fun retryLater(block: () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Quien lo usa no registra sus fallos (el grabador del registro lo haría en el mismo búfer que guarda).
    }
}
