package com.minecraftlive.relay

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LatestOnlyThrottleTest {
    @Test
    fun `keeps only latest payload`() {
        val throttle = LatestOnlyThrottle<Int>()
        throttle.offer(1)
        throttle.offer(2)
        throttle.offer(3)

        assertEquals(3, throttle.drain())
        assertNull(throttle.drain())
    }

    @Test
    fun `merges payloads when offered with merger`() {
        val throttle = LatestOnlyThrottle<List<Int>>()
        throttle.offer(listOf(1, 2)) { prev, next -> prev + next }
        throttle.offer(listOf(3, 4)) { prev, next -> prev + next }

        assertEquals(listOf(1, 2, 3, 4), throttle.drain())
        assertNull(throttle.drain())
    }
}
