package org.uci.proxy.core.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BoundedLinkedMapTest {
    @Test
    fun `when full it forgets the oldest entry`() {
        val map = BoundedLinkedMap<String, Int>(max = 2)
        map["a"] = 1
        map["b"] = 2
        map["c"] = 3

        assertEquals(2, map.size)
        assertFalse("a" in map)
        assertEquals(2, map["b"])
        assertEquals(3, map["c"])
    }

    @Test
    fun `saving an existing key again makes it the newest`() {
        val map = BoundedLinkedMap<String, Int>(max = 2)
        map["a"] = 1
        map["b"] = 2
        map["a"] = 10
        map["c"] = 3

        assertEquals(10, map["a"])
        assertNull(map["b"])
        assertTrue("c" in map)
    }

    @Test
    fun `remove and clear`() {
        val map = BoundedLinkedMap<Int, String>(max = 3)
        map[1] = "uno"
        map[2] = "dos"

        assertEquals("uno", map.remove(1))
        assertNull(map.remove(1))
        map.clear()
        assertEquals(0, map.size)
    }
}
