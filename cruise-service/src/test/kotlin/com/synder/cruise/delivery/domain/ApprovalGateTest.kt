package com.synder.cruise.delivery.domain

import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Bot reviewers approve pull requests exactly as people do, and their verdicts are not trusted yet — so the
 * count alone may not release a task. An empty bot list is the pre-feature behaviour, deliberately: the field
 * is filled after deploy, and until then nothing may change.
 */
class ApprovalGateTest {
    private val bots = setOf("review-bot-one", "review-bot-two")

    @Test
    fun `two bot approvals do not release the task`() {
        val target = target(2, "review-bot-one, review-bot-two")

        assertThat(ApprovalGate.approved(listOf(target), threshold = 2, bots = bots)).isFalse()
    }

    @Test
    fun `a bot and a human do`() {
        val target = target(2, "review-bot-one, alice")

        assertThat(ApprovalGate.approved(listOf(target), threshold = 2, bots = bots)).isTrue()
    }

    @Test
    fun `one human is still short of the threshold`() {
        val target = target(1, "alice")

        assertThat(ApprovalGate.approved(listOf(target), threshold = 2, bots = bots)).isFalse()
    }

    /** The rows that predate the migration: the monitor fills them on its next pass over the task. */
    @Test
    fun `approvals with nobody recorded are held`() {
        val target = target(2, null)

        assertThat(ApprovalGate.approved(listOf(target), threshold = 2, bots = bots)).isFalse()
    }

    /** …but only once somebody has said which accounts are bots. */
    @Test
    fun `an empty bot list is exactly the old behaviour, unrecorded approvers included`() {
        val target = target(2, null)

        assertThat(ApprovalGate.approved(listOf(target), threshold = 2, bots = emptySet())).isTrue()
    }

    /** A list of nothing but blanks is an empty list, not a list that matches everybody. */
    @Test
    fun `a bot list of blanks gates nothing`() {
        val target = target(2, null)

        assertThat(ApprovalGate.approved(listOf(target), threshold = 2, bots = setOf(" ", "@"))).isTrue()
    }

    @Test
    fun `bot logins match whatever the case and the at sign`() {
        val target = target(2, "@Review-bot-one, @Review-bot-two")

        assertThat(
            ApprovalGate.approved(listOf(target), threshold = 2, bots = setOf("@review-bot-one", "review-bot-two")),
        ).isFalse()
    }

    @Test
    fun `every pull request needs its own human`() {
        val fine = target(2, "alice, review-bot-one")
        val botsOnly = target(2, "review-bot-one, review-bot-two")

        assertThat(ApprovalGate.approved(listOf(fine, botsOnly), threshold = 2, bots = bots)).isFalse()
    }

    @Test
    fun `a target without a pull request cannot block`() {
        val withPr = target(2, "alice, review-bot-one")
        val noPr = target(0, null, pr = null)

        assertThat(ApprovalGate.approved(listOf(withPr, noPr), threshold = 2, bots = bots)).isTrue()
    }

    @Test
    fun `nothing with a pull request is not approval`() {
        assertThat(ApprovalGate.approved(emptyList(), threshold = 2, bots = bots)).isFalse()
    }

    @Test
    fun `the human count is what the card shows`() {
        assertThat(ApprovalGate.humanCount("review-bot-one, alice, @Review-bot-two", bots)).isEqualTo(1)
        assertThat(ApprovalGate.humanCount("review-bot-one", bots)).isZero()
        assertThat(ApprovalGate.humanCount(null, bots)).isZero()
        assertThat(ApprovalGate.humanCount("alice, bob", emptySet())).isEqualTo(2)
    }

    private fun target(
        approvals: Int,
        approvedBy: String?,
        pr: String? = "https://github.com/o/r/pull/1",
    ) = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "backend", branch = "b").apply {
        prUrl = pr
        approvalCount = approvals
        this.approvedBy = approvedBy
    }
}
