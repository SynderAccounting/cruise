package com.synder.cruise.delivery.dto

import java.util.UUID

/**
 * A task's choice of one phase's skills: whether the phase runs with skills ([enabled]), and which skills of the
 * project's offer for it the task turns off ([skipped], replacing what it turned off before; empty: the project's choice).
 * Either may be left out, not both.
 */
data class TaskPhaseSkillsRequest(
    val enabled: Boolean? = null,
    val skipped: List<UUID?>? = null,
)
