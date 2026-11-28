package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.PhaseDocuments

/**
 * What a full rework does to the stored documents: the phases being re-run lose theirs, the phases
 * before the restart point keep theirs. Phase declaration order is pipeline order, so "from here on"
 * is an ordinal comparison — the same comparison the rest of the rework uses.
 */
object FullReworkDocuments {
    fun wipeFrom(
        store: PhaseDocumentStore,
        issueKey: String,
        repo: String,
        fromPhase: DeliveryPhase,
    ) {
        PhaseDocuments.byPhase
            .filterKeys { it >= fromPhase }
            .values
            .distinct()
            .forEach { fileName -> store.delete(issueKey, repo, fileName) }
    }
}
