package org.uci.proxy.core.fakes

import java.io.File
import java.net.ServerSocket
import java.net.Socket

/** La raíz del repositorio, buscada desde el directorio de trabajo hacia arriba; null si la prueba corre fuera de él. */
fun repositoryRoot(): File? = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
    .firstOrNull { File(it, "project.yaml").isFile && File(it, "tools").isDirectory }

/** Un puerto TCP libre en este momento. */
fun freePort(): Int = ServerSocket(0).use { it.localPort }

/** La red de Tailscale de pruebas (`testnet`): su servidor de control, una clave para entrar y el nodo de salida. */
class TestNet(val controlUrl: String, val authKey: String, val exitNode: String)

/**
 * Los procesos auxiliares de una prueba (la red de pruebas de Tailscale, el proxy NTLM de pruebas). [close] los para y
 * espera a que terminen.
 */
class TestProcesses : AutoCloseable {
    private val processes = mutableListOf<Process>()

    /** El ejecutable de la red de pruebas que compiló `tools/tsbridge/build.sh testnet`, o null si no está. */
    fun testNetExecutable(root: File? = repositoryRoot()): File? =
        root?.let { r -> TESTNET_NAMES.map { File(r, "build/tsbridge/$it") }.firstOrNull { it.exists() } }

    /** Arranca la red de pruebas, que manda lo que sale por el nodo de salida a [redirect] (`host:puerto`). */
    fun startTestNet(executable: File, redirect: String): TestNet {
        val process = ProcessBuilder(executable.path, "-redirect", redirect).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        processes += process
        val line = process.inputStream.bufferedReader().readLine() ?: error("la red de pruebas no arrancó")
        fun field(name: String) = Regex("\"$name\":\"([^\"]*)\"").find(line)?.groupValues?.get(1) ?: error("falta $name en $line")
        return TestNet(field("controlUrl"), field("authKey"), field("exitNode"))
    }

    /**
     * Arranca `tools/test_proxy.py` con NTLM y salida directa (sin `--redirect`, que mandaría también el control de
     * Tailscale al origen) y espera a que escuche. @return su puerto.
     */
    fun startNtlmProxy(root: File? = repositoryRoot()): Int {
        val port = freePort()
        val script = File(root, "tools/test_proxy.py")
        val python = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
        val process = ProcessBuilder(python, "-u", script.path, "--auth", "ntlm", "--port", "$port", "--upstream")
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.INHERIT).start()
        processes += process
        val deadline = System.currentTimeMillis() + PROXY_START_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return port
            Thread.sleep(100)
        }
        error("el proxy de pruebas no escucha en $port")
    }

    override fun close() {
        processes.forEach { it.destroy() }
        processes.forEach { it.waitFor() }
        processes.clear()
    }

    private companion object {
        const val PROXY_START_TIMEOUT_MS = 15_000L
        val TESTNET_NAMES = if (System.getProperty("os.name").startsWith("Windows")) listOf("testnet.exe", "testnet") else listOf("testnet", "testnet.exe")
    }
}
