package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PhasePromptBuilderSkipTest {
    @Test
    fun `PLAN prompt omits design doc when DESIGN is skipped`() {
        val task =
            DeliveryTask(
                issueKey = "ACME-9",
                summary = "x",
                phase = DeliveryPhase.PLAN,
                phases = "RESEARCH,PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
            )
        val target = DeliveryRepoTarget(taskId = java.util.UUID.randomUUID(), repo = "backend", branch = "b")
        task.repoTargets.add(target)
        val prompt = PhasePromptBuilder.buildPrompt(task, target, commitDocuments = true)
        assertTrue(prompt.contains("research.md"), "expected research.md (RESEARCH is included)")
        assertFalse(prompt.contains("design.md"), "must NOT mention design.md (DESIGN skipped)")
    }
}
