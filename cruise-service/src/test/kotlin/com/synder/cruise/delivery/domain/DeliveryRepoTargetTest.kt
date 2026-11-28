package com.synder.cruise.delivery.domain

import java.util.UUID
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The PR Info snapshot describes one pull request, and goes when that pull request does. */
class DeliveryRepoTargetTest {
    @Test
    fun `forgetting the PR status clears every signal`() {
        val target =
            DeliveryRepoTarget(
                taskId = UUID.randomUUID(),
                repo = "core",
                branch = "ACME-1-AI-x",
                prState = "OPEN",
                prConflicts = true,
                prUnresolvedThreads = 2,
                prCiState = "FAILURE",
                recommendedReviewers = "alice",
            )

        target.forgetPrStatus()

        assertNull(target.prState)
        assertNull(target.prConflicts)
        assertNull(target.prUnresolvedThreads)
        assertNull(target.prCiState)
        assertNull(target.recommendedReviewers)
    }
}
