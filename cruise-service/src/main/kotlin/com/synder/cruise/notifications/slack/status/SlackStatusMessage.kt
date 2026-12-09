package com.synder.cruise.notifications.slack.status

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.status.PullRequestLine
import com.synder.cruise.delivery.status.TaskStatus
import com.synder.cruise.notifications.phaseTitle

/**
 * A [TaskStatus] as Slack shows it: a few lines in Slack's own markup, then buttons to the task in Cruise and in Jira — and,
 * on the status pinned in the task's channel of a Jira task, one that posts a decision to Jira. It names people and never
 * mentions them: an edited status or a reply about it pings nobody.
 */
object SlackStatusMessage {
    /** The button that posts a decision to Jira; its value is the task's id. */
    const val DECISION_ACTION = "post-decision"

    /** Slack takes no more in a section's text. */
    private const val MAX_TEXT = 2900

    /** The line a notification or a screen reader gets: the key, the phase, how it stands. */
    fun summary(status: TaskStatus): String = "${status.issueKey} · ${phaseTitle(status.phase)} · ${status.state.words}"

    /** The status in Slack's markup. */
    fun body(status: TaskStatus): String {
        val key = status.cruiseUrl?.let { "<$it|${escape(status.issueKey)}>" } ?: escape(status.issueKey)
        val since = status.since?.let { " · since <!date^${it.epochSecond}^{date_short_pretty} {time}|$it>" }.orEmpty()
        val lines = mutableListOf("*$key* · ${phaseTitle(status.phase)} · ${status.state.words}$since")
        if (status.title.isNotBlank()) lines += escape(status.title)
        status.pullRequests.forEach { lines += "• ${prLine(it)}" }
        status.stops.forEach { lines += "• Stopped: ${escape(it)}" }
        status.question?.let { lines += "• ${escape(it)}" }
        status.waitingOn?.let { lines += "• Waiting on: ${escape(it)}" }
        status.next?.let { lines += "• Next: ${phaseTitle(it)}" }
        return lines.joinToString("\n").take(MAX_TEXT)
    }

    /**
     * The status as Slack's blocks, in JSON: the [body], its buttons and — [pinned] in the task's channel — a line saying Cruise
     * keeps it up to date, with the decision button for a Jira task.
     */
    fun blocks(
        status: TaskStatus,
        pinned: Boolean,
        mapper: ObjectMapper,
        words: List<String> = emptyList(),
    ): String {
        val buttons =
            listOfNotNull(
                status.cruiseUrl?.let { link("Open in Cruise", it, "open-cruise") },
                status.jiraUrl?.let { link("Open in Jira", it, "open-jira") },
                status.taskId?.takeIf { pinned && status.jiraUrl != null }?.let {
                    mapOf("type" to "button", "text" to plain("Post decision to Jira"), "action_id" to DECISION_ACTION, "value" to it.toString())
                },
            )
        val blocks =
            listOfNotNull(
                mapOf("type" to "section", "text" to mapOf("type" to "mrkdwn", "text" to body(status))),
                buttons.takeIf { it.isNotEmpty() }?.let { mapOf("type" to "actions", "elements" to it) },
                if (pinned) {
                    val ask = words.firstOrNull()?.let { "mention Cruise, or post *${escape(it)}*" } ?: "mention Cruise"
                    mapOf(
                        "type" to "context",
                        "elements" to listOf(mapOf("type" to "mrkdwn", "text" to "Cruise keeps this up to date. Ask for it any time: $ask.")),
                    )
                } else {
                    null
                },
            )
        return mapper.writeValueAsString(blocks)
    }

    private fun prLine(pr: PullRequestLine): String {
        val name = escape("${pr.repo}${pr.number?.let { " #$it" }.orEmpty()}")
        val facts =
            when (pr.state) {
                "merged" -> listOf("merged")
                "closed" -> listOf("closed")
                else ->
                    listOfNotNull(
                        "${pr.approvals} of ${pr.approvalsNeeded} approvals",
                        pr.round?.let { round -> "review round $round${pr.rounds?.let { "/$it" }.orEmpty()}" },
                        CI_WORDS[pr.ci],
                        "merge conflicts".takeIf { pr.conflicts },
                    )
            }
        return "<${pr.url}|$name>: ${facts.joinToString(" · ")}"
    }

    private fun link(
        text: String,
        url: String,
        actionId: String,
    ) = mapOf("type" to "button", "text" to plain(text), "url" to url, "action_id" to actionId)

    private fun plain(text: String) = mapOf("type" to "plain_text", "text" to text)

    /** Text as Slack shows it as it is: its markup's three characters escaped, so nothing in it links or mentions. */
    internal fun escape(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private val CI_WORDS = mapOf("SUCCESS" to "CI passing", "FAILURE" to "CI failing", "PENDING" to "CI running")
}
