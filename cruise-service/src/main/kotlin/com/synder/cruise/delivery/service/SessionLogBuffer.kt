package com.synder.cruise.delivery.service

import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * A session's output on its way to its log, written in pieces rather than a statement a line: a write of a task's log
 * rewrites the whole text on its row, so a statement per line made each line of a long session cost more than the one
 * before it.
 *
 * The session's reader [add]s what it reads and calls [flush] whenever it is about to wait for more: the output paused, so
 * what came goes to the log now. What is pending is also written once it reaches [limit] bytes, and always before the
 * session ends ([close]). The live feed is not held back — the reader pushes every line to the card as it comes — and a
 * crash of the portal loses at most what was not written yet.
 *
 * [close] is also an abort's: what is pending is written on the aborting thread, before the stop it writes, and every line
 * added after it is written as it comes. A write is never made while the buffer is locked, so a writer waiting for the
 * task's row never holds up a line being added.
 */
class SessionLogBuffer(
    private val write: (String) -> Unit,
    private val limit: Int = FLUSH_BYTES,
) {
    private val pending = StringBuilder()
    private var pendingBytes = 0
    private var closed = false

    /** Adds [text] to what is pending, writing it all once it reaches [limit]; after [close], writes [text] at once. */
    fun add(text: String) {
        if (text.isEmpty()) return
        val due =
            synchronized(this) {
                if (closed) return@synchronized text
                pending.append(text)
                pendingBytes += utf8Length(text)
                if (pendingBytes >= limit) take() else null
            }
        due?.let(write)
    }

    /** Writes what is pending, if anything is. */
    fun flush() {
        synchronized(this) { take() }?.let(write)
    }

    /**
     * Writes what is pending and lets every later [add] through as it comes: the session ended, or is being aborted. A write
     * that fails is logged, not thrown: the ending it serves goes on.
     */
    fun close() {
        val rest =
            synchronized(this) {
                closed = true
                take()
            } ?: return
        try {
            write(rest)
        } catch (e: Exception) {
            logger.warn { "Could not write the last ${rest.length} characters of a session's output: ${e.message}" }
        }
    }

    private fun take(): String? {
        if (pending.isEmpty()) return null
        val text = pending.toString()
        pending.setLength(0)
        pendingBytes = 0
        return text
    }

    companion object {
        /** How much output waits at most before it is written, however busy the session is: 16 KB of UTF-8. */
        const val FLUSH_BYTES = 16 * 1024

        /** [text]'s length in UTF-8 bytes, counted without encoding it. */
        internal fun utf8Length(text: CharSequence): Int {
            var bytes = 0
            var i = 0
            while (i < text.length) {
                val c = text[i]
                bytes +=
                    when {
                        c.code < 0x80 -> 1
                        c.code < 0x800 -> 2
                        Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                            i++
                            4
                        }
                        else -> 3
                    }
                i++
            }
            return bytes
        }
    }
}
