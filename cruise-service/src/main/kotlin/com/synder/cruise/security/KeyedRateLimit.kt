package com.synder.cruise.security

import java.time.Duration
import java.time.Instant

/**
 * Calls counted per key in fixed windows: a key may make [perKey] calls a [window], and all keys together [overall], so a
 * caller spreading its calls over many keys still meets a ceiling. A refused call is not counted, so knocking on does not
 * push a caller's window further out.
 *
 * A window that is over holds nothing the next call needs, so it is dropped — once a [window] at most, not on every call.
 * Only allowed calls open windows, so the map holds no more than a few times [overall] keys: a flood of new keys runs into
 * the ceiling, not into memory.
 */
class KeyedRateLimit(
    private val perKey: Int,
    private val overall: Int,
    private val window: Duration = Duration.ofMinutes(1),
    private val now: () -> Instant = Instant::now,
) {
    private class Window(
        val start: Instant,
    ) {
        var calls = 0
    }

    private val windows = HashMap<String, Window>()
    private var everybody = Window(Instant.EPOCH)
    private var droppedAt = Instant.EPOCH

    /** Counts a call by [key]: null when it may go ahead, otherwise how long until it may. */
    @Synchronized
    fun acquire(key: String): Duration? {
        val at = now()
        dropFinished(at)
        val own = windows[key]?.takeIf { isOpen(it, at) } ?: Window(at)
        if (!isOpen(everybody, at)) everybody = Window(at)
        val wait = listOfNotNull(waitFor(own, perKey, at), waitFor(everybody, overall, at)).maxOrNull()
        if (wait != null) return wait
        own.calls++
        everybody.calls++
        windows[key] = own
        return null
    }

    /** How many keys are being counted. */
    @Synchronized
    internal fun keysCounted(): Int = windows.size

    private fun isOpen(
        counted: Window,
        at: Instant,
    ): Boolean = at < counted.start + window

    private fun waitFor(
        counted: Window,
        limit: Int,
        at: Instant,
    ): Duration? = if (counted.calls < limit) null else Duration.between(at, counted.start + window)

    private fun dropFinished(at: Instant) {
        if (at < droppedAt + window) return
        windows.values.removeIf { !isOpen(it, at) }
        droppedAt = at
    }
}
