package com.synder.cruise.delivery.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A person who comments on a pull request gets an answer, every time. The judging rules used to send "asked for
 * nothing" away unanswered whoever wrote it, and a session read a reviewer's "Any feedback?" as exactly that.
 */
class PhasePromptBuilderReviewRepliesTest {
    @Test
    fun `the judging rules answer every person, and leave unanswered only a bot that asked for nothing`() {
        val rules = PhasePromptBuilder.REVIEW_COMMENT_JUDGEMENT

        assertThat(rules).contains("A HUMAN ALWAYS GETS AN ANSWER")
        assertThat(rules).contains("\"any feedback?\"")
        assertThat(rules).contains("From a BOT, such a comment gets no reply")
        assertThat(rules).doesNotContain("No reply, no change")
    }

    @Test
    fun `the bug-fix review prompt answers every person and marks its replies`() {
        val prompt = PhasePromptBuilder.buildBugFixReviewPrompt(repo = "backend", fixBranch = "ACME-2-AI-fix", documentsOnBranch = true)

        assertThat(prompt).contains("A HUMAN is always answered")
        assertThat(prompt).contains(PortalReplies.MARKER)
        assertThat(prompt).contains("A HUMAN ALWAYS GETS AN ANSWER")
    }

    /** GitHub takes a reply only on a thread's first comment; a follow-up ("any feedback?") is a reply of its own. */
    @Test
    fun `the fix review prompt sends a reply to the thread's first comment`() {
        val prompt = PhasePromptBuilder.buildBugFixReviewPrompt("backend", "ACME-2-AI-fix", documentsOnBranch = true)

        assertThat(prompt).contains("FIRST comment", "no reply to a reply")
    }

    /** The session reads the comments itself: one written in the conversation is found there, and answered there by name. */
    @Test
    fun `the fix review prompt reads the conversation too, and answers it with an @-mention`() {
        val prompt = PhasePromptBuilder.buildBugFixReviewPrompt("backend", "ACME-2-AI-fix", documentsOnBranch = true)

        assertThat(prompt).contains("/issues/<n>/comments", "gh pr comment <n> --body \"@<user> <your reply>\"")
    }

    @Test
    fun `the fix review prompt lists the comments a person is still owed an answer on`() {
        val owed =
            com.synder.cruise.integration.github.GitHubReviewComment(
                12L,
                "alexey",
                "Any feedback?",
                "A.groovy",
                "2026-10-06T08:00:00Z",
                inReplyToId = 10L,
            )

        val prompt = PhasePromptBuilder.buildBugFixReviewPrompt("backend", "ACME-2-AI-fix", stillUnanswered = listOf(owed), documentsOnBranch = true)

        assertThat(prompt).contains("STILL UNANSWERED", "id=12", "thread=10", "Any feedback?")
    }
}
