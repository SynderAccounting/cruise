package com.synder.cruise.delivery.service

import java.util.concurrent.atomic.AtomicBoolean
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/** Runs a session's cleanup exactly once, on whichever terminal path fires first; never throws. */
class CleanupRunner(
    private val cleanup: ((SessionOutcome) -> Unit)?,
) {
    private val done = AtomicBoolean(false)

    fun runOnce(outcome: SessionOutcome) {
        if (cleanup != null && done.compareAndSet(false, true)) {
            try {
                cleanup.invoke(outcome)
            } catch (e: Exception) {
                logger.warn { "Session cleanup failed: ${e.message}" }
            }
        }
    }
}
