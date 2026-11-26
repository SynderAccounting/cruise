package com.synder.cruise.notifications

import com.synder.cruise.delivery.domain.DeliveryPhase

/**
 * One message of a project: when [event] happens (in one of [phases], when the event is a phase's and some are named),
 * [text] goes to every channel of [to], mentioning there whom its destination names. A built-in message is what Cruise
 * sends with no settings at all; the project may change it, switch it off and reset it. A custom one ([builtIn] false) is
 * the project's own.
 */
data class NotificationMessage(
    val id: String,
    val event: EventType,
    val text: String,
    val to: Map<String, Destination>,
    val enabled: Boolean = true,
    val phases: Set<DeliveryPhase> = emptySet(),
    val builtIn: Boolean = false,
    /** Channels the message always goes to, whatever the settings say — the owner's notice of a changed prompt. */
    val fixed: Set<String> = emptySet(),
    /**
     * A task with no tracker and no linked issue tells its author in Slack when none of [to] reached it, while the project lets
     * it (`delivery.slack-task-notices`).
     */
    val tellsAuthor: Boolean = false,
) {
    fun appliesTo(phase: DeliveryPhase?): Boolean = enabled && (phases.isEmpty() || phase == null || phase in phases)
}
