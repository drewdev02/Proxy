package org.uci.proxy.core.fakes

import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.port.Logger

/** Escribe cada mensaje en la salida estándar: para las pruebas contra servicios reales, que se siguen por consola. */
class ConsoleLogger : Logger {
    override fun log(level: LogLevel, tag: String, message: String) = println("[$level] $tag: $message")
}
