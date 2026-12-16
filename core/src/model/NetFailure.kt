package org.uci.proxy.core.model

/** Por qué falló una conexión TCP, para poder decir algo más útil que «no se pudo conectar». */
enum class NetFailure {
    /** El equipo no tiene red: ninguna interfaz con salida. */
    NO_NETWORK,

    /** El nombre no existe en el DNS, o el DNS no contesta. */
    NAME_NOT_FOUND,

    /** El equipo existe, pero nadie escucha en ese puerto. */
    REFUSED,

    /** No contestó a tiempo. */
    TIMEOUT,

    /** No hay ruta hasta el equipo: está apagado o una red intermedia lo impide. */
    NO_ROUTE,

    /** El otro lado cortó la conexión de golpe. */
    RESET,

    /** El otro lado cerró la conexión antes de terminar de responder. */
    CLOSED,

    /** Respondió algo que no es lo esperado (por ejemplo, no es un proxy HTTP). */
    PROTOCOL,

    OTHER,
}

/** Un fallo de red. El mensaje es para el registro; [kind] es lo que la interfaz cuenta. */
