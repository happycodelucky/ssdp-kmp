package com.happycodelucky.ssdp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class SsdpClientOptionsTest {
    @Test
    fun defaultsLeaveBindInterfaceNull() {
        assertNull(SsdpClientOptions().bindInterface)
    }

    @Test
    fun valueEqualityAndToString() {
        val a = SsdpClientOptions(bindInterface = "en0")
        val b = SsdpClientOptions(bindInterface = "en0")
        val c = SsdpClientOptions(bindInterface = "en1")

        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
        assertEquals("SsdpClientOptions(bindInterface=en0)", a.toString())
    }
}
