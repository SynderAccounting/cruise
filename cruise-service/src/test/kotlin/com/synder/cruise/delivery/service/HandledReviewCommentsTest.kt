package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryBugFixPr
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.github.GitHubReviewComment
import com.synder.cruise.sources.collector.withId
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * What tells a pull request's new comments from the ones handled: their ids once kept, the count's word until then — and
 * the count's word only once, so that a comment deleted afterwards shifts nothing.
 */
class HandledReviewCommentsTest {
    private val pr = "https://github.com/acme-org/backend/pull/7"

    private fun comment(id: Long) =
        GitHubReviewComment(id = id, user = "carol", body = "comment $id", path = "a.kt", createdAt = "2026-01-0${id}T00:00:00Z")

    private fun comments(vararg ids: Long) = ids.map(::comment)

    private fun target(
        counted: Int,
        kept: String?,
    ) = DeliveryRepoTarget(
        taskId = UUID.randomUUID(),
        repo = "backend",
        branch = "ACME-1-AI",
        prUrl = pr,
        reviewCommentsHandled = counted,
        reviewHandledCommentIds = kept,
    )

    @Test
    fun `a pull request that keeps no ids takes the first so many comments as handled, and those past the count are new`() {
        assertThat(HandledReviewComments.handled(null, 2, comments(1, 2, 3))).containsExactlyInAnyOrder(1L, 2L)
    }

    @Test
    fun `once ids are kept they alone decide, whatever the count says`() {
        assertThat(HandledReviewComments.handled("1,3", 0, comments(1, 2, 3))).containsExactlyInAnyOrder(1L, 3L)
        assertThat(HandledReviewComments.handled(HandledReviewComments.NONE, 5, comments(1, 2, 3))).isEmpty()
    }

    @Test
    fun `an older comment deleted shifts nothing, and the one posted after it is new`() {
        val read = comments(2, 3)

        assertThat(read.filterNot { it.id in HandledReviewComments.handled("1,2", 2, read) }.map { it.id }).containsExactly(3L)
    }

    @Test
    fun `ids added to a pull request that keeps none leave it to its count, and are joined to kept ones`() {
        assertThat(HandledReviewComments.adding(null, listOf(1L))).isNull()
        assertThat(HandledReviewComments.adding(HandledReviewComments.NONE, listOf(2L, 1L))).isEqualTo("1,2")
        assertThat(HandledReviewComments.adding("3", emptyList())).isEqualTo("3")
    }

    @Test
    fun `all of a read handled seeds a target that keeps no ids, and joins the kept ones otherwise`() {
        val unseeded = target(counted = 0, kept = null).also { HandledReviewComments.allHandled(it, comments(1, 2)) }
        val seeded = target(counted = 4, kept = "5").also { HandledReviewComments.allHandled(it, comments(1)) }

        assertThat(unseeded.reviewHandledCommentIds).isEqualTo("1,2")
        assertThat(unseeded.reviewCommentsHandled).isEqualTo(2)
        assertThat(seeded.reviewHandledCommentIds).isEqualTo("1,5")
        assertThat(seeded.reviewCommentsHandled).describedAs("the count is the read's, as it always was").isEqualTo(1)
    }

    @Test
    fun `an agent's round marks what it was queued with, and answers the comments new before it`() {
        val target = target(counted = 1, kept = "1")

        val answered = HandledReviewComments.roundAnswered(target, 3, listOf(1L, 2L, 3L), comments(2, 3, 4))

        assertThat(target.reviewHandledCommentIds).isEqualTo("1,2,3")
        assertThat(target.reviewCommentsHandled).isEqualTo(3)
        assertThat(answered.map { it.id }).containsExactly(2L, 3L, 4L)
    }

    @Test
    fun `a round queued before the ids goes by its count, and one on a pull request that keeps none leaves it to the count`() {
        val seeded = target(counted = 1, kept = "1")
        val unseeded = target(counted = 1, kept = null)

        val answered = HandledReviewComments.roundAnswered(seeded, 2, null, comments(1, 2, 3))
        HandledReviewComments.roundAnswered(unseeded, 2, null, comments(1, 2, 3))

        assertThat(seeded.reviewHandledCommentIds).isEqualTo("1,2")
        assertThat(answered.map { it.id }).containsExactly(2L, 3L)
        assertThat(unseeded.reviewHandledCommentIds).isNull()
        assertThat(unseeded.reviewCommentsHandled).isEqualTo(2)
    }

    @Test
    fun `another pull request starts with none handled, and the same one spelt otherwise keeps its own`() {
        val replaced =
            target(
                counted = 2,
                kept = "1,2",
            ).also { HandledReviewComments.onPullRequest(it, "https://github.com/acme-org/backend/pull/8") }
        val respelt = target(counted = 2, kept = "1,2").also { HandledReviewComments.onPullRequest(it, "https://github.com/ACME-ORG/backend/pull/7") }
        val first = target(counted = 2, kept = null).apply { prUrl = null }.also { HandledReviewComments.onPullRequest(it, pr) }

        assertThat(replaced.reviewHandledCommentIds).isEqualTo(HandledReviewComments.NONE)
        assertThat(respelt.reviewHandledCommentIds).isEqualTo("1,2")
        assertThat(
            first.reviewHandledCommentIds,
        ).describedAs("the count was kept for no pull request of this one").isEqualTo(HandledReviewComments.NONE)
    }

    /** The pass's copy was loaded before a session's end moved the count: the seed is the task's as it is, from its count then. */
    @Test
    fun `a monitor pass seeds the task as it is now, from the count it holds then, and its copy follows`() {
        val tasks = mock(DeliveryTaskRepository::class.java)
        val worked = DeliveryTask(issueKey = "ACME-1").withId().apply { repoTargets.add(target(counted = 1, kept = null)) }
        val fresh = DeliveryTask(issueKey = "ACME-1").withId(worked.id!!).apply { repoTargets.add(target(counted = 2, kept = null)) }
        `when`(tasks.findById(worked.id!!)).thenReturn(Optional.of(fresh))

        val handled = HandledReviewComments.handledOn(worked.repoTargets.single(), comments(1, 2, 3), MonitorWrites(taskWriter(tasks), worked))

        assertThat(handled).containsExactlyInAnyOrder(1L, 2L)
        assertThat(fresh.repoTargets.single().reviewHandledCommentIds).isEqualTo("1,2")
        assertThat(worked.repoTargets.single().reviewHandledCommentIds).isEqualTo("1,2")
    }

    @Test
    fun `a fix pull request is seeded on its row as it is now, and its copy follows`() {
        val prs = mock(DeliveryBugFixPrRepository::class.java)
        val copy = DeliveryBugFixPr(UUID.randomUUID(), "backend", "fix", "base", pr, reviewCommentsHandled = 0).withId()
        val row = DeliveryBugFixPr(copy.bugFixId, "backend", "fix", "base", pr, reviewCommentsHandled = 1).withId(copy.id!!)
        `when`(prs.findById(copy.id!!)).thenReturn(Optional.of(row))

        val handled = HandledReviewComments.handledOn(copy, comments(1, 2), bugFixWriter(mock(DeliveryBugFixRepository::class.java), prs))

        assertThat(handled).containsExactly(1L)
        assertThat(row.reviewHandledCommentIds).isEqualTo("1")
        assertThat(copy.reviewHandledCommentIds).isEqualTo("1")
    }
}
