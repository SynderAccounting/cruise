package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask

/**
 * Whether the Jira issue is further along than the phase the portal is on.
 *
 * The two legitimately disagree. A person can drag the issue anywhere in Jira at any time, and a rework
 * sends the card back to an earlier phase while the status it already announced stays where it was — so a
 * ticket can read "Ready for Review" while the card says Implement, with nothing in the portal explaining
 * why. This says when that is the case, so the card can.
 */
object JiraPhaseGap {
    /** The earliest phase the portal should be on once the issue reaches the status mapped to this key. */
    private val EXPECTED_PHASE =
        mapOf(
            "implementDone" to DeliveryPhase.REVIEW,
            "reviewReady" to DeliveryPhase.PREPARATION,
            "done" to DeliveryPhase.DONE,
        )

    /**
     * The task's Jira status when it is ahead of [DeliveryTask.phase], else null.
     *
     * @param statusMap the configured `delivery.jira-status-map` — the same mapping the portal transitions by,
     *   so a renamed workflow status is understood in both directions.
     */
    fun aheadStatus(
        task: DeliveryTask,
        statusMap: Map<String, String>,
    ): String? {
        val jiraStatus =
            task.jiraStatus
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        val expected =
            EXPECTED_PHASE
                .filterKeys { key -> statusMap[key]?.trim()?.equals(jiraStatus, ignoreCase = true) == true }
                .values
                .maxByOrNull { it.ordinal }
                ?: return null
        // Declaration order is pipeline order; a phase this issue type skips simply never matches.
        return if (task.phase.ordinal < expected.ordinal) jiraStatus else null
    }
}
