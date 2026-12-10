package com.biteric.songfixer.ads

/**
 * When a full-screen ad may show after a batch finishes: not in the first minutes after the app
 * opens, and not soon after the last one. [now] is a monotonic clock in milliseconds.
 */
class AdPacing(
    private val now: () -> Long,
    private val firstAfterMs: Long = 2 * 60_000L,
    private val betweenMs: Long = 4 * 60_000L,
) {
    private val startedAt = now()
    private var lastShownAt: Long? = null

    /** A batch finished and its result was read; true when an ad may show now. */
    fun mayShow(): Boolean {
        val last = lastShownAt
        return if (last == null) now() - startedAt >= firstAfterMs else now() - last >= betweenMs
    }

    /** An ad went on screen; the wait starts again. */
    fun onShown() {
        lastShownAt = now()
    }
}
