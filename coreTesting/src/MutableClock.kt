package org.uci.proxy.core.fakes

import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** Un reloj que solo avanza cuando la prueba lo pide. Por defecto marca el 14 de noviembre de 2023 (1 700 000 000 000 ms). */
class MutableClock(start: Instant = Instant.fromEpochMilliseconds(DEFAULT_EPOCH_MILLIS)) : Clock {
    constructor(epochMillis: Long) : this(Instant.fromEpochMilliseconds(epochMillis))

    /** La hora que devuelve [now]; la prueba puede fijarla directamente. */
    @Volatile
    var instant: Instant = start

    override fun now(): Instant = instant

    /** La hora actual en milisegundos desde 1970. */
    val epochMillis: Long get() = instant.toEpochMilliseconds()

    fun advance(by: Duration) {
        instant += by
    }

    private companion object {
        const val DEFAULT_EPOCH_MILLIS = 1_700_000_000_000L
    }
}
