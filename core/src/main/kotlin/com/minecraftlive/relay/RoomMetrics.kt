package com.minecraftlive.relay

import java.util.concurrent.atomic.AtomicLong

class RoomMetrics {
    private val totalSentBytes = AtomicLong(0)
    private val totalSentMessages = AtomicLong(0)
    private val totalRecvBytes = AtomicLong(0)
    private val totalRecvMessages = AtomicLong(0)

    private val windowSentBytes = AtomicLong(0)
    private val windowRecvBytes = AtomicLong(0)

    @Volatile
    private var windowStartMs: Long = System.currentTimeMillis()

    @Volatile
    private var lastBytesPerSec: Long = 0

    fun registerSent(bytes: Int) {
        totalSentBytes.addAndGet(bytes.toLong())
        totalSentMessages.incrementAndGet()
        windowSentBytes.addAndGet(bytes.toLong())
        updateWindow()
    }

    fun registerReceived(bytes: Int) {
        totalRecvBytes.addAndGet(bytes.toLong())
        totalRecvMessages.incrementAndGet()
        windowRecvBytes.addAndGet(bytes.toLong())
        updateWindow()
    }

    fun bytesPerSecond(): Long {
        updateWindow()
        return lastBytesPerSec
    }

    fun totalSentBytes(): Long = totalSentBytes.get()
    fun totalReceivedBytes(): Long = totalRecvBytes.get()
    fun totalSentMessages(): Long = totalSentMessages.get()
    fun totalReceivedMessages(): Long = totalRecvMessages.get()

    @Synchronized
    private fun updateWindow() {
        val now = System.currentTimeMillis()
        val elapsed = now - windowStartMs
        if (elapsed >= 1000L) {
            val combined = windowSentBytes.getAndSet(0) + windowRecvBytes.getAndSet(0)
            lastBytesPerSec = combined / (elapsed / 1000L).coerceAtLeast(1L)
            windowStartMs = now
        }
    }
}
