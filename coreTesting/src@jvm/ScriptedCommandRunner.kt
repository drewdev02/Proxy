package org.uci.proxy.core.fakes

import org.uci.proxy.core.platform.CommandResult
import org.uci.proxy.core.platform.CommandRunner
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.Volatile

/**
 * Un [CommandRunner] que no ejecuta nada: apunta cada orden y contesta con lo que se le dio, para probar la configuración
 * de red sin tocarla.
 *
 * @param responses la respuesta a cada consulta, por un trozo de la orden; gana la primera que coincide.
 * @param failure la respuesta a la orden que contiene [failOn].
 * @param otherwise la respuesta a las demás órdenes.
 * @param describe cómo se apunta cada orden (por defecto, sus partes separadas por espacios).
 */
class ScriptedCommandRunner(
    private val responses: Map<String, CommandResult>,
    private val failure: CommandResult,
    private val otherwise: CommandResult = CommandResult(0, ""),
    private val describe: (command: List<String>, input: String?) -> String = { command, _ -> command.joinToString(" ") },
) : CommandRunner {
    /** Un trozo de orden que debe fallar con [failure], o null si ninguna falla. */
    @Volatile
    var failOn: String? = null

    private val all = CopyOnWriteArrayList<String>()

    /** Todas las órdenes, en el orden en que llegaron. */
    val commands: List<String> get() = all.toList()

    /** Solo las órdenes que cambian algo: todas menos las consultas de [responses]. */
    val changes: List<String> get() = all.filterNot { line -> responses.keys.any { it in line } }

    override fun run(command: List<String>, input: String?): CommandResult {
        val line = describe(command, input)
        all += line
        if (failOn?.let { it in line } == true) return failure
        return responses.entries.firstOrNull { it.key in line }?.value ?: otherwise
    }
}
