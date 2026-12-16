package org.uci.proxy.core.packet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PrefixMaskTest {
    @Test
    fun `the prefix mask covers the first bits and clamps outside 0 to 32`() {
        assertEquals(0, prefixMask(0))
        assertEquals(parseIpv4("255.255.255.0"), prefixMask(24))
        assertEquals(-1, prefixMask(32))
        assertEquals(0, prefixMask(-3))
        assertEquals(-1, prefixMask(40))
    }

    @Test
    fun `parseOrNull normalizes the block and reads a single address as a slash 32`() {
        assertEquals(Ipv4Route.parse("10.0.0.0/8"), Ipv4Route.parseOrNull("10.1.2.3/8"))
        assertEquals(Ipv4Route.parse("1.1.1.1/32"), Ipv4Route.parseOrNull("1.1.1.1"))
        assertEquals(Ipv4Route(0, 0), Ipv4Route.parseOrNull("8.8.8.8/0"))
    }

    @Test
    fun `parseOrNull rejects what is not a block`() {
        assertNull(Ipv4Route.parseOrNull("10.0.0.0/33"))
        assertNull(Ipv4Route.parseOrNull("10.0.0.0/-1"))
        assertNull(Ipv4Route.parseOrNull("10.0.0.0/x"))
        assertNull(Ipv4Route.parseOrNull("10.0.0/8"))
        assertNull(Ipv4Route.parseOrNull("uci.cu"))
    }

    @Test
    fun `parse rejects a prefix outside 0 to 32`() {
        assertFailsWith<IllegalArgumentException> { Ipv4Route.parse("10.0.0.0/33") }
        assertFailsWith<IllegalArgumentException> { Ipv4Route.parse("10.0.0.0/-1") }
        assertEquals(Ipv4Route(0, 0), Ipv4Route.parse("0.0.0.0/0"))
        assertEquals(32, Ipv4Route.parse("1.1.1.1/32").prefixLength)
    }
}
