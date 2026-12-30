package org.uci.proxy.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * El estado de una pantalla. Solo se calcula mientras alguien lo mira, y 5 s más para no reiniciar al girar la pantalla
 * (recomendación de Google). Por eso las acciones no deben leer de aquí, sino de las fuentes, que siempre están al día.
 *
 * @param initial el primer fotograma, mejor ya con los datos de ahora que vacío.
 */
fun <T> Flow<T>.stateInUi(scope: CoroutineScope, initial: T): StateFlow<T> =
    stateIn(scope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), initial)

private const val STOP_TIMEOUT_MILLIS = 5_000L

/**
 * Frontera con la interfaz: hace [block] y, si falla, devuelve lo que dé [onFailure] en vez de tumbar la app. Una
 * cancelación no es un fallo: se relanza.
 */
inline fun <T> catchingFailures(onFailure: (Exception) -> T, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    onFailure(e)
}
