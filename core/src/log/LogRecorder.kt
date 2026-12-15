package org.uci.proxy.core.log

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.common.PeriodicPersister
import org.uci.proxy.core.common.retryLater
import org.uci.proxy.core.port.LogHistory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * Guarda en [history] lo que llega a [buffer], por lotes, y al arrancar recupera en el búfer lo de la sesión anterior.
 *
 * Solo lo usa el proceso de la interfaz: en macOS y Windows el motor del túnel es otro proceso (con privilegios) y sus
 * mensajes ya llegan a este búfer por el canal del motor. Así un único proceso escribe en la base.
 *
 * No registra sus propios fallos: lo haría en el mismo búfer que intenta guardar. Si guardar falla, lo pendiente se
 * reintenta en la siguiente vuelta.
 */
class LogRecorder(
    private val buffer: LogBuffer,
    private val history: LogHistory,
    private val clock: Clock,
    dispatchers: AppDispatchers,
    saveInterval: Duration = 2.seconds,
    private val retention: Duration = 7.days,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    private val persister = PeriodicPersister(dispatchers, clock, saveInterval, PRUNE_INTERVAL)
    private val lock = persister.lock
    private var lastSavedId = -1L

    /** Empieza a guardar. Llamarlo otra vez no hace nada. */
    fun start(): Job = persister.start(
        onStart = {
            lock.withLock {
                retryLater {
                    prune()
                    buffer.restore(history.latest(buffer.capacity))
                }
            }
        },
        save = ::saveNew,
        prune = { lock.withLock { retryLater { prune() } } },
    )

    /** Guarda ya lo pendiente, sin esperar a la siguiente vuelta. */
    suspend fun saveNew() = lock.withLock {
        val pending = buffer.entries.value.filter { it.id > lastSavedId }
        if (pending.isEmpty()) return@withLock
        retryLater {
            history.append(pending)
            lastSavedId = pending.last().id
        }
    }

    /** Vacía el registro en pantalla al momento y, enseguida, también el guardado. */
    fun clear(): Job {
        val clearedAt = clock.now().toEpochMilliseconds()
        buffer.clear()
        // Con el cerrojo: un lote leído antes de vaciar y escrito después también se borra.
        return persister.scope.launch { lock.withLock { retryLater { history.deleteBefore(clearedAt + 1) } } }
    }

    fun stop() = persister.stop()

    private suspend fun prune() {
        history.deleteBefore((clock.now() - retention).toEpochMilliseconds())
        history.trimTo(maxEntries)
    }

    companion object {
        /** Unas pocas megas en disco como mucho. */
        const val MAX_ENTRIES = 20_000
        private val PRUNE_INTERVAL = 1.hours
    }
}
