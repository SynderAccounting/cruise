package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.integration.github.CiState

/**
 * What the task card's PR Info column shows about one pull request. `null` in any signal is "not known" — never
 * read, GitHub had not worked it out yet, or the read failed — and [problems] says which reads failed, one line each,
 * written for a person.
 */
data class PrStatus(
    val state: PrState?,
    val conflicts: Boolean?,
    val unresolvedThreads: Int?,
    val ciState: CiState?,
    val problems: List<String> = emptyList(),
) {
    /** Stores the snapshot on [target]. The columns hold names, so the entity needs neither enum. */
    fun applyTo(target: DeliveryRepoTarget) {
        target.prState = state?.name
        target.prConflicts = conflicts
        target.prUnresolvedThreads = unresolvedThreads
        target.prCiState = ciState?.name
    }
}
