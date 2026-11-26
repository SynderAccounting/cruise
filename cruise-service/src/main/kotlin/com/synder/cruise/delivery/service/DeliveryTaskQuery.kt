package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.domain.PhaseStatus
import java.time.LocalDate

/** What the pipeline list can be narrowed by. An empty list or a null means "don't narrow by this". */
data class DeliveryTaskQuery(
    val phases: List<DeliveryPhase> = emptyList(),
    /** Stages of the pipeline; combined with [phases] by AND, so selecting both narrows to the overlap. */
    val groups: List<PhaseGroup> = emptyList(),
    val phaseStatuses: List<PhaseStatus> = emptyList(),
    val jiraStatuses: List<String> = emptyList(),
    val issueTypes: List<String> = emptyList(),
    val repos: List<String> = emptyList(),
    /** Matched against the issue key and the summary, case-insensitively. */
    val search: String? = null,
    /** When set, only tasks belonging to this person — see [DeliveryTaskSpecs.mine]. */
    val mine: TaskOwner? = null,
    /** True for only the tasks waiting in the auto-start queue; null does not filter on it at all. */
    val queued: Boolean? = null,
    /**
     * Only tasks completed on these days, both included, in UTC — a month or a week of the Dashboard's "Over time", so
     * the list a bar opens is as long as the bar. Null does not filter on completion at all.
     */
    val completedIn: ClosedRange<LocalDate>? = null,
)
