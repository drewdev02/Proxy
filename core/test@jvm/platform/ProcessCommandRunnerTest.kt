package org.uci.proxy.core.platform

import org.uci.proxy.core.port.PlatformKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Órdenes reales del sistema. Usan `sh` y `sleep`, así que en Windows no hacen nada. */
class ProcessCommandRunnerTest {
    private val onWindows = JvmPlatformInfo.fromSystemProperties().kind == PlatformKind.WINDOWS

    @Test
    fun `the output and exit code of a command come back`() {
        if (onWindows) return

        val result = ProcessCommandRunner().run(listOf("sh", "-c", "read linea; echo \"hola \$linea\"; exit 3"), "mundo\n")

        assertEquals(3, result.exitCode)
        assertEquals("hola mundo\n", result.output)
    }

    @Test
    fun `a command that hangs is stopped when the time limit runs out`() {
        if (onWindows) return
        val started = TimeSource.Monotonic.markNow()

        val result = ProcessCommandRunner(timeout = 300.milliseconds).run(listOf("sleep", "30"), null)

        assertEquals(-1, result.exitCode)
        assertTrue(result.output.startsWith("tiempo agotado"), result.output)
        assertTrue(started.elapsedNow() < 5.seconds, "tardó ${started.elapsedNow()}")
    }

    @Test
    fun `a large input that the command never reads does not hold back the time limit`() {
        if (onWindows) return
        val started = TimeSource.Monotonic.markNow()

        // Mucho más de lo que cabe en la tubería: escribirla se bloquea hasta que la orden lea, y esta no lee.
        val result = ProcessCommandRunner(timeout = 300.milliseconds).run(listOf("sleep", "30"), "x".repeat(1 shl 20))

        assertEquals(-1, result.exitCode)
        assertTrue(started.elapsedNow() < 5.seconds, "tardó ${started.elapsedNow()}")
    }

    @Test
    fun `a background process that keeps the output open does not hold back a command that finished`() {
        if (onWindows) return
        val started = TimeSource.Monotonic.markNow()

        // El nieto hereda la salida y sigue vivo cuando la orden ya terminó.
        val result = ProcessCommandRunner().run(listOf("sh", "-c", "echo listo; sleep 30 &"), null)

        assertEquals(0, result.exitCode)
        assertEquals("listo\n", result.output)
        assertTrue(started.elapsedNow() < 5.seconds, "tardó ${started.elapsedNow()}")
    }
}
