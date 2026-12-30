package org.uci.proxy.core.traffic

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.common.PeriodicPersister
import org.uci.proxy.core.common.retryLater
import org.uci.proxy.core.port.TrafficHistory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/** El día local de [clock] en [timeZone], contado desde el 1 de enero de 1970. */
fun localDay(clock: Clock, timeZone: TimeZone = TimeZone.currentSystemDefault()): Int =
    clock.now().toLocalDateTime(timeZone).date.toEpochDays().toInt()

/**
 * Guarda en [history] el tráfico que publica [monitor], sumado por día y por lotes.
 *
 * Como [org.uci.proxy.core.log.LogRecorder], solo lo usa el proceso de la interfaz: en escritorio el motor es otro
 * proceso y su tráfico llega a [monitor] por el canal del motor. Si guardar falla, lo pendiente se reintenta en la
 * siguiente vuelta.
 */
class TrafficRecorder(
    private val monitor: TrafficMonitor,
    private val history: TrafficHistory,
    private val clock: Clock,
    dispatchers: AppDispatchers,
    private val timeZone: () -> TimeZone = { TimeZone.currentSystemDefault() },
    saveInterval: Duration = 10.seconds,
    private val retentionDays: Int = RETENTION_DAYS,
) {
    private val persister = PeriodicPersister(dispatchers, clock, saveInterval, PRUNE_INTERVAL)
    private val lock = Mutex()

    /** Lo medido y aún no guardado, por día. */
    private val pending = LinkedHashMap<Int, UsageAccumulator>()

    /** Empieza a guardar. Llamarlo otra vez no hace nada. */
    fun start(): Job = persister.start(
        onStart = {
            launch { monitor.deltas.collect { add(it) } }
            prune()
        },
        save = ::saveNow,
        prune = ::prune,
    )

    fun stop() = persister.stop()

    /** Hoy, en la hora local: el día al que se suma lo que se mide ahora. */
    fun today(): Int = localDay(clock, timeZone())

    private suspend fun add(delta: TrafficDelta) = lock.withLock {
        val day = pending.getOrPut(today()) { UsageAccumulator() }
        delta.usage.forEach(day::add)
    }

    /** Guarda ya lo pendiente, sin esperar a la siguiente vuelta. */
    suspend fun saveNow() = lock.withLock {
        // Pares copiados y no las entradas del mapa: en Kotlin/Native una entrada deja de valer en cuanto se quita otra.
        for ((day, usage) in pending.toList()) {
            retryLater {
                history.add(day, usage.usage())
                pending.remove(day)
            }
        }
    }

    private suspend fun prune() = retryLater { history.deleteBefore(today() - retentionDays) }

    companion object {
        /** Lo que se guarda: unos tres meses, de sobra para el historial de la pantalla. */
        const val RETENTION_DAYS = 90
        private val PRUNE_INTERVAL = 6.hours
    }
}
