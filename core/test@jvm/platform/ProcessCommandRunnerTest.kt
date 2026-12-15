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
}
