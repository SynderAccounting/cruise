package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.github.GitHubReviewComment
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReviewCommentNoiseFilterServiceTest {
    @Mock lateinit var settingsResolver: DeliverySettingsResolver

    private fun filterWith(vararg rules: String): ReviewCommentNoiseFilterService {
        `when`(
            settingsResolver.getList(DeliverySettingKeys.REVIEW_COMMENT_NOISE_RULES, emptyList()),
        ).thenReturn(rules.toList())
        return ReviewCommentNoiseFilterService(settingsResolver)
    }

    private fun comment(
        user: String,
        body: String,
    ): GitHubReviewComment = GitHubReviewComment(id = 1L, user = user, body = body, path = null, createdAt = "2026-01-01T00:00:00Z")

    /** The code names no reviewer: with no rule saved, nothing is dropped. */
    @Test
    fun `with no rules nothing is noise`() {
        val filter = filterWith()

        assertFalse(filter.isNoise(comment("review-bot-two", "## Final recommendation\nEverything looks solid.\n**APPROVE**")))
        assertFalse(filter.isNoise(comment("any-bot", "Quality Gate passed")))
    }

    @Test
    fun `a rule of a login and two phrases marks that reviewer's approve recommendation as noise`() {
        val filter = filterWith(*TestWorkflow.NOISE_RULES.toTypedArray())

        assertTrue(
            filter.isNoise(
                comment("review-bot-two", "## Final recommendation\nEverything looks solid.\n**APPROVE**"),
            ),
        )
        assertFalse(
            filter.isNoise(
                comment("review-bot-two", "## Final recommendation\nNull check missing in FooService.\n**REQUEST_CHANGES**"),
            ),
            "a change request from the same bot must stay actionable",
        )
    }

    @Test
    fun `a rule of a login and one phrase marks that reviewer's approve-with-comments verdict as noise`() {
        val filter = filterWith(*TestWorkflow.NOISE_RULES.toTypedArray())

        assertTrue(
            filter.isNoise(
                comment(
                    "review-bot-one",
                    "## Approve with Comments\n\nThe core fix looks correct, and I do not see any blocking issues.",
                ),
            ),
        )
        assertFalse(
            filter.isNoise(comment("review-bot-one", "## Request Changes\n\nThe rounding is wrong for mixed coupons.")),
            "a different verdict from review-bot-one must stay actionable",
        )
    }

    @Test
    fun `an author-only rule silences every comment of that author`() {
        val filter = filterWith("helper-bot")

        assertTrue(filter.isNoise(comment("helper-bot", "CI pipeline report: all checks passed")))
        assertTrue(filter.isNoise(comment("Helper-Bot", "anything at all")), "author match is case-insensitive")
        assertFalse(filter.isNoise(comment("alice", "please fix the null check")))
    }

    @Test
    fun `a multi-phrase rule requires every phrase`() {
        val filter = filterWith("review-bot-one: Verdict + no changes needed")

        assertTrue(filter.isNoise(comment("review-bot-one", "Verdict: NO CHANGES NEEDED, great work")))
        assertFalse(
            filter.isNoise(comment("review-bot-one", "Verdict: two blockers found")),
            "one phrase alone must not match",
        )
    }

    @Test
    fun `a wildcard author applies the phrase to anyone`() {
        val filter = filterWith("*: Quality Gate passed")

        assertTrue(filter.isNoise(comment("sonarcloud", "Quality Gate passed — 0 new issues")))
        assertTrue(filter.isNoise(comment("some-other-bot", "quality gate PASSED")))
        assertFalse(filter.isNoise(comment("sonarcloud", "Quality Gate failed")))
    }

    @Test
    fun `human comments never match other authors rules`() {
        val filter = filterWith("review-bot-two: APPROVE")

        assertFalse(filter.isNoise(comment("ruslan", "I APPROVE of the direction but fix the naming please")))
    }

    @Test
    fun `blank and malformed rules are ignored instead of matching everything`() {
        val filter = filterWith("", "  ", ": ", "*:", "*")

        assertFalse(filter.isNoise(comment("alice", "please fix this")))
        assertFalse(filter.isNoise(comment("any-bot", "status update")))
    }
}
