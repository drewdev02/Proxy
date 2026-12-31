package org.uci.proxy.core.ovpn

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Con procesos de verdad: esta misma JVM lanzada otra vez. */
class BrowserProcessTest {
    private fun command(children: Int) = listOf(
        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        "-cp",
        System.getProperty("java.class.path"),
        SleepingProcess::class.java.name,
        children.toString(),
    )

    @Test
    fun `stopping it also stops its children and nothing else`() = runBlocking {
        val other = JvmBrowserProcess.start(command(children = 0))
        val process = JvmBrowserProcess.start(command(children = 1))
        try {
            val handle = ProcessHandle.of(process.id.pid).get()
            val child = withTimeout(20.seconds) {
                var found: ProcessHandle? = null
                while (found == null) {
                    found = handle.children().findFirst().orElse(null)
                    delay(50)
                }
                found
            }

            process.stop(graceMs = 0)

            assertFalse(process.isAlive, "el proceso sigue vivo")
            assertFalse(child.isAlive, "su hijo sigue vivo: ${child.info()}")
            withTimeout(10.seconds) { process.awaitExit() }
            assertTrue(other.isAlive)
        } finally {
            process.stop(0)
            other.stop(0)
        }
        assertFalse(other.isAlive)
    }
}

/** Se queda dormido, con tantos hijos como diga su argumento. */
object SleepingProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        repeat(args[0].toInt()) {
            ProcessBuilder(ProcessHandle.current().info().command().get(), "-cp", System.getProperty("java.class.path"), javaClass.name, "0").start()
        }
        Thread.sleep(60_000)
    }
}
