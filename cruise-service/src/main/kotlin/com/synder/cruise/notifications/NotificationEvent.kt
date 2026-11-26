package com.synder.cruise.notifications

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask

/**
 * A moment Cruise announces ([EventType]), with what its messages may say: [fields] for their text — the task's own come
 * from the notifier — the issue it is about ([subject], for an issue-addressed event), and the people it names.
 */
data class NotificationEvent(
    val type: EventType,
    val task: DeliveryTask,
    val fields: Map<String, String> = emptyMap(),
    val subject: IssueRef? = null,
    /** The person a question is for. */
    val asked: Person? = null,
    /** Who approved, as an email. */
    val approver: String? = null,
    /** The phase of a phase's event. */
    val phase: DeliveryPhase? = null,
    /** Channels this event's messages leave out, whatever the settings say: the task's Jira issue Cruise was told to leave alone. */
    val skip: Set<String> = emptySet(),
)
