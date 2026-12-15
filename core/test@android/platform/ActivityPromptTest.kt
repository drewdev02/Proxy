package org.uci.proxy.core.platform

import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ActivityPromptTest {
    private var launches = 0
    private var answer: ((Boolean) -> Unit)? = null

    /** Un aviso con una Activity que cuenta cuántas veces abre el diálogo y guarda cómo contestarlo. */
    private fun prompt(scheduler: TestCoroutineScheduler) = ActivityPrompt(StandardTestDispatcher(scheduler)).apply {
        attach { onResult ->
            launches++
            answer = onResult
        }
    }

    @Test
    fun `overlapping requests share one dialog and its answer`() = runTest {
        val prompt = prompt(testScheduler)

        val first = async { prompt.show() }
        val second = async { prompt.show() }
        runCurrent()
        answer!!(true)

        assertTrue(first.await())
        assertTrue(second.await())
        assertEquals(1, launches)
    }

    @Test
    fun `a request after the answer opens the dialog again`() = runTest {
        val prompt = prompt(testScheduler)
        val first = async { prompt.show() }
        runCurrent()
        answer!!(false)
        assertFalse(first.await())

        val second = async { prompt.show() }
        runCurrent()
        answer!!(true)

        assertTrue(second.await())
        assertEquals(2, launches)
    }

    @Test
    fun `when the activity goes away everyone waiting gets a refusal`() = runTest {
        val prompt = prompt(testScheduler)
        val first = async { prompt.show() }
        val second = async { prompt.show() }
        runCurrent()

        prompt.detach()

        assertFalse(first.await())
        assertFalse(second.await())
    }

    @Test
    fun `without an activity there is no dialog`() = runTest {
        val prompt = ActivityPrompt(StandardTestDispatcher(testScheduler))

        assertFalse(prompt.show())
    }
}
