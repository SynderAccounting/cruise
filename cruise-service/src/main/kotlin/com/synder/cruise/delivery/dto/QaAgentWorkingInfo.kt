package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import java.time.Duration
import java.time.Instant

/** A QA agent at work on a QA phase, as its heartbeat says: who, on which phase, last heard when, and its short note. */
data class QaAgentWorkingInfo(
    val agent: String,
    val phase: DeliveryPhase,
    val lastHeardAt: Instant,
    val note: String?,
    /** How many whole minutes the agent has been silent, once that passes the project's threshold; null while it is heard from. */
    val silentMinutes: Long? = null,
    /** The project's threshold the card names, `delivery.qa-agent-silence-minutes`. */
    val silenceThresholdMinutes: Int? = null,
) {
    /** This, saying how long the agent has been silent at [now] when that is [thresholdMinutes] or more. */
    fun silentAfter(
        thresholdMinutes: Int,
        now: Instant,
    ): QaAgentWorkingInfo {
        val silent = Duration.between(lastHeardAt, now).toMinutes()
        return copy(silentMinutes = silent.takeIf { it >= thresholdMinutes }, silenceThresholdMinutes = thresholdMinutes)
    }
}
