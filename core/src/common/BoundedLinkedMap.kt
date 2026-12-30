package org.uci.proxy.core.common

/**
 * Un mapa con tope de [max] entradas: al guardar con el mapa lleno se olvida la entrada más antigua. Guardar una clave
 * que ya estaba la cuenta como nueva.
 *
 * No es seguro entre hilos: quien lo usa lo protege con su propio cerrojo o lo usa desde un solo hilo.
 */
class BoundedLinkedMap<K, V>(private val max: Int) {
    init {
        require(max > 0) { "El tope tiene que ser positivo: $max" }
    }

    private val entries = LinkedHashMap<K, V>()

    val size: Int get() = entries.size

    operator fun get(key: K): V? = entries[key]

    operator fun contains(key: K): Boolean = key in entries

    /** Guarda [value] como la entrada más reciente; si el mapa está lleno, antes olvida la más antigua. */
    operator fun set(key: K, value: V) {
        entries.remove(key)
        if (entries.size >= max) entries.keys.firstOrNull()?.let(entries::remove)
        entries[key] = value
    }

    fun remove(key: K): V? = entries.remove(key)

    fun clear() = entries.clear()
}
