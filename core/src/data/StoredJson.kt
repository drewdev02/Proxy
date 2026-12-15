package org.uci.proxy.core.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import org.uci.proxy.core.port.KeyValueStore

/** El JSON de todo lo que se guarda: tolera claves que ya no existen, para poder leer lo que escribió otra versión. */
internal val StoredJson = Json { ignoreUnknownKeys = true }

/**
 * Lee y decodifica el valor de [key], o null si no está o no se entiende: JSON roto (`SerializationException`) o un valor
 * que el modelo rechaza (los `require` de sus constructores). Las dos son `IllegalArgumentException`.
 *
 * Quien llama trata ese null como «nada guardado»: una lista que no se puede decodificar se queda vacía (o con sus valores
 * por defecto) y el siguiente guardado la sobrescribe.
 *
 * @param onError a quién se avisa de por qué no se entendió; la lectura devuelve null igualmente.
 */
internal fun <T> KeyValueStore.readJson(
    key: String,
    serializer: KSerializer<T>,
    onError: (IllegalArgumentException) -> Unit = {},
): T? {
    val stored = getString(key) ?: return null
    return try {
        StoredJson.decodeFromString(serializer, stored)
    } catch (e: IllegalArgumentException) {
        onError(e)
        null
    }
}

/** Codifica [value] y lo guarda en [key]. */
internal fun <T> KeyValueStore.writeJson(key: String, serializer: KSerializer<T>, value: T) =
    putString(key, StoredJson.encodeToString(serializer, value))
