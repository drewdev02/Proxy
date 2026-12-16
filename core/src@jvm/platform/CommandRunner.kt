package org.uci.proxy.core.platform

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class CommandResult(val exitCode: Int, val output: String)

/** Ejecuta una orden del sistema. Existe como puerto para poder probar la configuración de red sin tocarla. */
fun interface CommandRunner {
    /** @param input texto que se entrega a la orden por su entrada estándar, o null si no lleva. */
    fun run(command: List<String>, input: String?): CommandResult
}

/**
 * Lanza la orden como un proceso del sistema, con la salida de error junto a la estándar.
 *
 * @param timeout cuánto puede tardar la orden; al vencer se mata el proceso y se devuelve lo que llegó a escribir.
 */
class ProcessCommandRunner(private val timeout: Duration = DEFAULT_TIMEOUT) : CommandRunner {
    override fun run(command: List<String>, input: String?): CommandResult {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        // La entrada se escribe y la salida se lee en otros hilos: aquí, escribir una entrada que la orden no lee o leer la
        // salida hasta el final no vuelve nunca si la orden se cuelga, y el plazo no llegaría a contar.
        val output = StringBuffer()
        val reader = thread(isDaemon = true, name = "ProcessCommandRunner") {
            try {
                process.inputStream.bufferedReader().use { stream ->
                    val chunk = CharArray(READ_CHUNK)
                    while (true) {
                        val read = stream.read(chunk)
                        if (read < 0) break
                        output.append(chunk, 0, read)
                    }
                }
            } catch (_: IOException) {
                // Se cerró al matar el proceso: queda lo leído hasta entonces.
            }
        }
        thread(isDaemon = true, name = "ProcessCommandRunner-entrada") {
            try {
                process.outputStream.use { if (input != null) it.write(input.encodeToByteArray()) }
            } catch (_: IOException) {
                // La orden terminó, cerró su entrada o se la mató sin leer lo que se le mandaba.
            }
        }
        if (!process.waitFor(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            reader.join(READER_GRACE_MS)
            val partial = output.toString()
            return CommandResult(exitCode = -1, output = if (partial.isEmpty()) TIMED_OUT else "$TIMED_OUT\n$partial")
        }
        // Un proceso que la orden dejó en segundo plano hereda su salida y la mantiene abierta: no se le espera más que un poco.
        reader.join(READER_GRACE_MS)
        return CommandResult(process.exitValue(), output.toString())
    }

    private companion object {
        val DEFAULT_TIMEOUT = 10.seconds
        const val TIMED_OUT = "tiempo agotado"
        const val READ_CHUNK = 4096

        /** Cuánto se espera, tras terminar o matar la orden, a que el hilo lector recoja lo último que escribió. */
        const val READER_GRACE_MS = 1_000L
    }
}

/**
 * Ejecuta [command] y, si termina con un código distinto de cero, lanza lo que da [toException] con la orden, el código y
 * lo que escribió.
 */
inline fun CommandRunner.mustRun(command: List<String>, input: String? = null, toException: (String) -> Exception) {
    val result = run(command, input)
    if (result.exitCode != 0) {
        throw toException("${command.joinToString(" ")} falló (${result.exitCode}): ${result.output.trim()}")
    }
}
