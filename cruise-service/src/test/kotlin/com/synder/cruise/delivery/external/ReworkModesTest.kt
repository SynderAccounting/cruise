package com.synder.cruise.delivery.external

import com.synder.cruise.configuration.JacksonConfiguration
import com.synder.cruise.delivery.domain.DeliveryFeedback
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionMode
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.dto.AgentFeedback
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.service.PhaseGuidance
import java.time.Instant
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The rules every way of handing work back to an agent shares: which mode a run gets, what its request says, and what
 * an agent built on the old brief reads instead.
 */
class ReworkModesTest {
    private val mapper = JacksonConfiguration().objectMapper()
    private val taskId = UUID.randomUUID()

    private fun target(
        prUrl: String? = null,
        discarded: Boolean = false,
    ) = DeliveryRepoTarget(taskId = taskId, repo = "core", branch = "ACME-1-AI-x", prUrl = prUrl).apply { attemptDiscarded = discarded }

    @Test
    fun `a discarded attempt makes IMPLEMENT start over whatever the run carries`() {
        val targets = listOf(target(prUrl = "https://github.com/o/core/pull/7", discarded = true))

        assertEquals(ExecutionMode.FULL_REWORK, ReworkModes.forImplement(targets, PhaseGuidance.Kind.CHANGES))
        assertEquals(ExecutionMode.FULL_REWORK, ReworkModes.forImplement(targets, null))
    }

    @Test
    fun `a change request amends IMPLEMENT, and so does a brief on a pull request that exists`() {
        assertEquals(ExecutionMode.REQUEST_CHANGES, ReworkModes.forImplement(listOf(target()), PhaseGuidance.Kind.CHANGES))
        assertEquals(
            ExecutionMode.REQUEST_CHANGES,
            ReworkModes.forImplement(listOf(target(prUrl = "https://github.com/o/core/pull/7")), PhaseGuidance.Kind.BRIEF),
        )
    }

    @Test
    fun `a first start stays INITIAL, brief or not`() {
        assertEquals(ExecutionMode.INITIAL, ReworkModes.forImplement(listOf(target()), null))
        assertEquals(ExecutionMode.INITIAL, ReworkModes.forImplement(listOf(target()), PhaseGuidance.Kind.BRIEF))
    }

    @Test
    fun `an analysis phase starts over only on a full rework relaunch`() {
        assertEquals(ExecutionMode.FULL_REWORK, ReworkModes.forAnalysis(fullReworkRelaunch = true, guidanceKind = PhaseGuidance.Kind.CHANGES))
        assertEquals(ExecutionMode.REQUEST_CHANGES, ReworkModes.forAnalysis(fullReworkRelaunch = false, guidanceKind = PhaseGuidance.Kind.CHANGES))
        assertEquals(ExecutionMode.INITIAL, ReworkModes.forAnalysis(fullReworkRelaunch = false, guidanceKind = PhaseGuidance.Kind.BRIEF))
    }

    @Test
    fun `previous requests are newest first, capped, and leave out the one the run carries`() {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "s", phase = DeliveryPhase.IMPLEMENT)
        val base = Instant.parse("2026-09-01T00:00:00Z")
        (1..12).forEach { i ->
            task.feedbackHistory.add(
                DeliveryFeedback(taskId = taskId, phase = DeliveryPhase.IMPLEMENT, author = "a", comment = "request $i")
                    .apply { createdAt = base.plusSeconds(i.toLong()) },
            )
        }

        val previous = ReworkModes.previousRequests(task, current = "request 12")

        assertEquals(ReworkModes.PREVIOUS_LIMIT, previous.size)
        assertEquals("request 11", previous.first().text)
        assertTrue(previous.none { it.text == "request 12" })
    }

    @Test
    fun `a comments round's watermark reads back as it was kept`() {
        val kept = ReworkModes.watermark(mapper, listOf(11L, 12L, 14L, 15L))

        assertEquals(4, ReworkModes.watermarkOf(mapper, kept))
        assertEquals(listOf(11L, 12L, 14L, 15L), ReworkModes.commentIdsOf(mapper, kept))
    }

    /** A round queued before the ids were kept has its count alone: its result goes by that count. */
    @Test
    fun `a watermark with no ids, none or broken JSON reads as no ids`() {
        assertNull(ReworkModes.commentIdsOf(mapper, """{"totalComments":2}"""))
        assertNull(ReworkModes.commentIdsOf(mapper, null))
        assertNull(ReworkModes.commentIdsOf(mapper, "not json"))
    }

    /** A round queued before the work order lost its old field kept the whole comments JSON: its count still reads. */
    @Test
    fun `a watermark kept inside an older round's JSON still reads, and none or broken JSON reads as 0`() {
        assertEquals(5, ReworkModes.watermarkOf(mapper, """{"totalComments":5,"scope":null,"comments":[]}"""))
        assertEquals(0, ReworkModes.watermarkOf(mapper, null))
        assertEquals(0, ReworkModes.watermarkOf(mapper, "not json"))
    }

    @Test
    fun `feedback survives the database round trip, and a broken payload reads as none`() {
        val feedback =
            AgentFeedback(
                source = FeedbackSource.CI,
                text = "red",
                requestedAt = Instant.parse("2026-09-25T10:00:00Z"),
                ciHeadSha = "abc",
            )

        assertEquals(feedback, ReworkModes.decode(mapper, ReworkModes.encode(mapper, feedback)))
        assertNull(ReworkModes.decode(mapper, "{not json"))
        assertNull(ReworkModes.encode(mapper, null))
    }

    @Test
    fun `a run is handed the documents before its phase, and its own when it revises it`() {
        val phases = DeliveryPhase.entries.filter { it != DeliveryPhase.DESIGN }

        assertEquals(listOf("research.md", "plan.md"), PhaseDocuments.before(DeliveryPhase.IMPLEMENT, phases))
        assertEquals(
            listOf("research.md", "plan.md", "implement.md"),
            PhaseDocuments.handedTo(DeliveryPhase.IMPLEMENT, amend = true, phases = phases),
        )
        assertEquals(
            listOf("research.md", "plan.md", "implement.md", "review.md"),
            PhaseDocuments.handedTo(DeliveryPhase.REVIEW, amend = true, phases = phases),
        )
    }
}
