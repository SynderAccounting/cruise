package com.synder.cruise.delivery.needshuman

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.needshuman.service.AgentStopLineFlags
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions

/** An agent's stop lines become one flag a kind and repository, its lines together; text with none stops nothing. */
class AgentStopLineFlagsTest {
    private val flags = Mockito.mock(NeedsHumanFlagsService::class.java)
    private val stopLineFlags = AgentStopLineFlags(flags)
    private val task = DeliveryTask(issueKey = "ACME-142", summary = "Refund memo")

    @Test
    fun `two lines of a kind about one repository are one flag that says both`() {
        val raised =
            stopLineFlags.raise(
                task,
                listOf(
                    "api" to "NEEDS HUMAN: the sandbox needs a 2FA code\nNEEDS HUMAN: product must choose the wording.",
                    "web" to "PLAN CONFLICT: added an HTTP client",
                ),
                "forge",
            )

        assertThat(raised).isTrue()
        verify(
            flags,
        ).raise(task, NeedsHumanReason.AGENT_ASKED, "the sandbox needs a 2FA code.\nproduct must choose the wording.", "forge", "api", null, true)
        verify(flags).raise(task, NeedsHumanReason.PLAN_CONFLICT, "added an HTTP client.", "forge", "web", null, true)
        verifyNoMoreInteractions(flags)
    }

    @Test
    fun `text with no stop line stops nothing`() {
        assertThat(stopLineFlags.raise(task, listOf("api" to "Done. Needs human review as usual."), "forge")).isFalse()
        verifyNoInteractions(flags)
    }
}
