package com.minecraftlive.relay

import java.util.concurrent.atomic.AtomicReference

class LatestOnlyThrottle<T> {
    private val latest = AtomicReference<T?>(null)

    fun offer(value: T) {
        latest.set(value)
    }

    fun offer(value: T, merge: (previous: T, incoming: T) -> T) {
        latest.accumulateAndGet(value) { prev, next ->
            if (prev == null || next == null) next else merge(prev, next)
        }
    }

    fun drain(): T? {
        return latest.getAndSet(null)
    }
}
