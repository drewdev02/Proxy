package org.uci.proxy

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SingleInstanceTest {
    private val dir = Files.createTempDirectory("proxyuci-instancia")
    private val opened = mutableListOf<SingleInstance>()

    private fun instance() = SingleInstance(dir).also(opened::add)

    @AfterTest
    fun cleanUp() = opened.forEach { it.release() }

    @Test
    fun `the first instance runs and the second asks it to show itself and stops`() {
        val shown = CountDownLatch(1)
        assertTrue(instance().acquire { shown.countDown() }, "la primera sigue")

        assertFalse(instance().acquire { error("la segunda no recibe nada") }, "la segunda sale")
        assertTrue(shown.await(5, TimeUnit.SECONDS), "la primera recibió «mostrar»")
    }

    @Test
    fun `every later launch asks again`() {
        val shown = CountDownLatch(2)
        assertTrue(instance().acquire { shown.countDown() })

        assertFalse(instance().acquire {})
        assertFalse(instance().acquire {})
        assertTrue(shown.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `when the first one quits the next one runs`() {
        val first = instance()
        assertTrue(first.acquire {})
        first.release()

        assertTrue(instance().acquire {}, "sin instancia en marcha, la nueva sigue")
    }
}
