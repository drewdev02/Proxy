package org.uci.proxy.common

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Cuánto hace de algo, redondeado como se dice: «ahora», «hace 5 min», «hace 3 h», «hace 2 d». Es un tipo y no un texto
 * para que la pantalla escriba la frase completa en el idioma de la persona.
 */
sealed interface TimeAgo {
    data object Now : TimeAgo

    data class Minutes(val count: Int) : TimeAgo

    data class Hours(val count: Int) : TimeAgo

    data class Days(val count: Int) : TimeAgo
}

/**
 * Cuánto hace, con la unidad más grande que quepa entera. Menos de [nowUnder] es «ahora»; un tiempo negativo (una marca
 * en el futuro) también.
 */
fun timeAgo(elapsed: Duration, nowUnder: Duration): TimeAgo {
    val seconds = elapsed.inWholeSeconds.coerceAtLeast(0)
    return when {
        seconds < nowUnder.inWholeSeconds -> TimeAgo.Now
        seconds < 3_600 -> TimeAgo.Minutes(maxOf(1, seconds / 60).toInt())
        seconds < 86_400 -> TimeAgo.Hours((seconds / 3_600).toInt())
        else -> TimeAgo.Days((seconds / 86_400).toInt())
    }
}

/** Cuánto hace de [thenMillis] visto desde [nowMillis]; menos de 45 s es «ahora». */
fun timeAgo(thenMillis: Long, nowMillis: Long, nowUnder: Duration = 45.seconds): TimeAgo =
    timeAgo((nowMillis - thenMillis).milliseconds, nowUnder)
