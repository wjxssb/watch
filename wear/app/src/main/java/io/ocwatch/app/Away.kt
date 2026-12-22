package io.ocwatch.app

import android.os.SystemClock

/**
 * Work that must not be cut off when the app goes away: a message on its way, keys being typed on the PC, a recording
 * being fetched. While any is held the app stays, for [MOST_MS] at the longest, so nothing that hangs keeps it in
 * memory for good.
 */
object Held {
    const val MOST_MS = 10 * 60_000L
    private val since = HashMap<Any, Long>()

    @Synchronized fun on(what: Any) { since[what] = SystemClock.elapsedRealtime() }
    @Synchronized fun off(what: Any) { since.remove(what) }
    @Synchronized fun any(now: Long = SystemClock.elapsedRealtime()): Boolean = since.values.any { now - it < MOST_MS }

    suspend fun <T> during(block: suspend () -> T): T {
        val key = Any()
        on(key)
        try { return block() } finally { off(key) }
    }
}
