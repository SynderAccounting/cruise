package com.synder.cruise.delivery.service

import com.synder.cruise.integration.jira.JiraComment

/**
 * The prefix the portal puts on every Jira comment it writes, and the test that recognises one again.
 *
 * Both directions need the same string: the flows that comment on an issue, and the flows that read an
 * issue's comments back and must not treat the portal's own bookkeeping ("PR created in …") as human input.
 */
object DeliveryBotComment {
    const val MARKER = "Cruise Developer"

    /**
     * Names the portal has signed comments with before. Recognition has to outlive a rename, because the
     * comments do: everything already on an issue keeps the name it was written under, and reading is the
     * direction where a miss has consequences. [QaCommentReworkService] triggers on human comments newer than
     * the task's watermark, and its own "reworked per QA comment" note is written AFTER that watermark — so a
     * marker it no longer recognises makes it rework a task from its own text, once per scan.
     *
     * Only [MARKER] is ever written. This list is append-only; nothing may be removed from it.
     */
    private val LEGACY_MARKERS = listOf("AI Delivery Bot")

    fun isBot(comment: JiraComment): Boolean = comment.text.trimStart().let { text -> (LEGACY_MARKERS + MARKER).any { text.startsWith(it) } }
}
