package org.uci.proxy.core.dns

/**
 * Los identificadores de las consultas DNS propias: 1, 2… hasta 0xFFFF y vuelta a 1 (el 0 no se usa).
 *
 * No es seguro entre hilos: quien lo usa lo protege con su propio cerrojo.
 */
class DnsIdSequence {
    private var next = 1

    fun next(): Int = next.also { next = if (it == MAX_ID) 1 else it + 1 }

    private companion object {
        const val MAX_ID = 0xFFFF
    }
}
