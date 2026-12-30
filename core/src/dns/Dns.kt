package org.uci.proxy.core.dns

/** Constantes del protocolo DNS que comparten el resolutor, el DNS falso y el túnel. */
object Dns {
    /** El puerto UDP de DNS. */
    const val PORT = 53

    /** La cabecera de todo mensaje DNS: id, banderas y los cuatro contadores. */
    const val HEADER_SIZE = 12

    /** Bit QR de las banderas: el mensaje es una respuesta. */
    const val FLAG_RESPONSE = 0x8000
}
