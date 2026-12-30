package org.uci.proxy.desktop

import java.nio.file.Path

/** Un proceso del motor en marcha. */
interface EngineProcess {
    val isAlive: Boolean

    fun destroy()
}

/** Arranca el proceso del motor con los privilegios que necesita para crear la interfaz de red. */
fun interface EngineLauncher {
    /**
     * @param port puerto local donde la ventana espera al motor.
     * @param tokenFile archivo, legible solo por el usuario, con el token que el motor debe presentar.
     */
    suspend fun launch(port: Int, tokenFile: Path): EngineProcess
}

/** Opciones con las que se invoca el motor en la línea de órdenes. */
object EngineArguments {
    const val ENGINE = "--engine"
    const val PORT = "--port"
    const val TOKEN_FILE = "--token-file"

    /**
     * Comprobación de que el programa empaquetado arranca (Java recortada, librerías, recursos): escribe el
     * resultado en el archivo que sigue a esta opción y termina, sin abrir ventana ni tocar la red.
     */
    const val SELF_TEST = "--self-test"

    /**
     * Solo para pruebas: abre la ventana y, en cuanto se ha compuesto, escribe «listo» en el archivo que sigue
     * a esta opción y sale. Un error no capturado se anota en `<archivo>.error`.
     */
    const val READY_FILE = "--ready-file"

    /** Solo para pruebas: segundos tras los que el motor se detiene solo. */
    const val MAX_SECONDS = "--max-seconds"

    /** Solo para pruebas: no capturar el DNS del equipo. */
    const val NO_DNS_CAPTURE = "--no-dns-capture"

    /** Solo para pruebas: capturar el DNS únicamente de estos dominios, separados por comas. */
    const val DNS_DOMAINS = "--dns-domains"

    /** Solo para pruebas: lista de CIDR separados por comas que sustituye a "todo el IPv4 público". */
    const val ROUTES = "--routes"

    /** Variable de entorno con opciones extra que la ventana añade al lanzar el motor. */
    const val EXTRA_FLAGS_ENV = "PROXYUCI_ENGINE_FLAGS"

    /** Las opciones extra de [EXTRA_FLAGS_ENV], separadas por espacios. */
    fun extraFlags(): List<String> = System.getenv(EXTRA_FLAGS_ENV)?.split(' ')?.filter { it.isNotBlank() }.orEmpty()

    /** Valor que sigue a la opción [name], o null si no está. */
    fun value(args: List<String>, name: String): String? {
        val index = args.indexOf(name)
        return if (index >= 0) args.getOrNull(index + 1) else null
    }
}

/** Cómo se invoca el motor: [program] con [EngineArguments.ENGINE], el puerto, el archivo del token y [flags]. */
fun engineCommand(program: List<String>, port: Int, tokenFile: Path, flags: List<String>): List<String> =
    program + EngineArguments.ENGINE + listOf(EngineArguments.PORT, port.toString(), EngineArguments.TOKEN_FILE, tokenFile.toString()) + flags

/**
 * Cómo se invoca este programa, sin las opciones del motor: la ruta del ejecutable empaquetado, que su lanzador deja en
 * la propiedad del sistema [property], o `java -cp <ruta> [mainClass]` al ejecutar desde el entorno de desarrollo.
 */
fun currentProgram(property: String, mainClass: String): List<String> {
    val packaged = System.getProperty(property)
    return if (packaged != null) {
        listOf(packaged)
    } else {
        listOf(
            ProcessHandle.current().info().command().orElse("java"),
            "-cp",
            System.getProperty("java.class.path"),
            mainClass,
        )
    }
}

/** El motor visto a través del proceso que lo lanzó (`osascript` o PowerShell): vive mientras él viva. */
class ProcessEngineProcess(private val process: Process) : EngineProcess {
    override val isAlive: Boolean get() = process.isAlive

    override fun destroy() {
        process.destroy()
    }

    companion object {
        /** Arranca [command] sin leer su salida. */
        fun start(command: List<String>) = ProcessEngineProcess(
            ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start(),
        )
    }
}

/**
 * Lanza el motor como root en macOS mediante el diálogo de contraseña de administrador del sistema.
 *
 * El motor es este mismo programa, invocado con [EngineArguments.ENGINE].
 *
 * @param programCommand cómo se invoca este programa, sin las opciones del motor: el lanzador de la app
 *   empaquetada (`ProxyUCI.app`), o `java -cp <ruta> <clase principal>` al ejecutar desde el entorno de desarrollo.
 * @param prompt el texto del diálogo de contraseña. Se pide en cada conexión, para que salga en el idioma que la
 *   persona tenga elegido en ese momento.
 */
class MacElevatedEngineLauncher(
    private val programCommand: List<String>,
    private val extraFlags: List<String>,
    private val prompt: suspend () -> String,
) : EngineLauncher {
    override suspend fun launch(port: Int, tokenFile: Path): EngineProcess =
        ProcessEngineProcess.start(osascriptCommand(engineCommand(programCommand, port, tokenFile, extraFlags), prompt()))

    companion object {
        /**
         * `osascript` que ejecuta [command] como root, pidiendo antes la contraseña con el diálogo del sistema, que
         * muestra [prompt]. Cada argumento se entrecomilla para la shell y el conjunto se escapa para AppleScript.
         */
        fun osascriptCommand(command: List<String>, prompt: String): List<String> {
            val shellLine = command.joinToString(" ", transform = ::shellQuote)
            val script = "do shell script ${appleScriptString(shellLine)} " +
                "with prompt ${appleScriptString(prompt)} with administrator privileges"
            return listOf("/usr/bin/osascript", "-e", script)
        }

        /** Entre comillas simples nada se interpreta; una comilla simple se cierra, se escapa y se reabre. */
        fun shellQuote(argument: String): String = "'" + argument.replace("'", "'\\''") + "'"

        fun appleScriptString(text: String): String = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        /**
         * Propiedad del sistema con la ruta del lanzador de una app empaquetada con `jpackage`. La define el propio
         * lanzador; sin ella se está ejecutando desde el entorno de desarrollo.
         */
        const val JPACKAGE_APP_PATH_PROPERTY = "jpackage.app-path"

        /** Lanzador para el proceso actual. */
        fun forCurrentProcess(mainClass: String, prompt: suspend () -> String) = MacElevatedEngineLauncher(
            programCommand = currentProgram(JPACKAGE_APP_PATH_PROPERTY, mainClass),
            extraFlags = EngineArguments.extraFlags(),
            prompt = prompt,
        )
    }
}
