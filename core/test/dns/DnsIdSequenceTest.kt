package org.uci.proxy.core.dns

import kotlin.test.Test
import kotlin.test.assertEquals

class DnsIdSequenceTest {
    @Test
    fun `starts at 1 and wraps from 0xFFFF back to 1 and never gives 0`() {
        val ids = DnsIdSequence()
        assertEquals(1, ids.next())
        assertEquals(2, ids.next())
        repeat(0xFFFF - 3) { ids.next() }
        assertEquals(0xFFFF, ids.next())
        assertEquals(1, ids.next())
    }
}
