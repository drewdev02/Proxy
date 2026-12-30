package org.uci.proxy.core.traffic

import org.uci.proxy.core.model.RouteExit
import org.uci.proxy.core.model.TrafficUsage

/**
 * Suma los bytes de subida y bajada por salida, destino y app, en el orden en que aparece cada uno. No es seguro entre
 * hilos: quien lo usa lo protege con su cerrojo.
 */
class UsageAccumulator {
    private data class Key(val exit: RouteExit, val host: String?, val app: String?)

    private val pending = LinkedHashMap<Key, LongArray>()

    fun add(exit: RouteExit, host: String?, app: String?, up: Long, down: Long) {
        val bytes = pending.getOrPut(Key(exit, host, app)) { LongArray(2) }
        bytes[0] += up
        bytes[1] += down
    }

    fun add(usage: TrafficUsage) = add(usage.exit, usage.host, usage.app, usage.up, usage.down)

    /** Lo sumado hasta ahora, sin vaciarlo. */
    fun usage(): List<TrafficUsage> = pending.map { (key, bytes) -> TrafficUsage(key.exit, key.host, key.app, bytes[0], bytes[1]) }

    /** Lo sumado hasta ahora, y empieza de cero. */
    fun drain(): List<TrafficUsage> = usage().also { pending.clear() }
}
