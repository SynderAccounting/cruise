package com.synder.cruise.notifications

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.isQaPhase

/**
 * The messages Cruise sends with no settings at all — what it has always sent. Their texts were the code's literals; the
 * channel adds its own signature (`Cruise Developer:` on Jira and GitHub), which is how Cruise knows its own comments.
 */
object BuiltInMessages {
    private val JIRA = ChannelIds.JIRA
    private val GITHUB = ChannelIds.GITHUB
    private val SLACK = ChannelIds.SLACK

    /** What a task Cruise stopped for a person says on Jira, in a development phase and in a QA one alike. */
    private const val NEEDS_HUMAN_TEXT =
        "Cruise stopped — {{reason}}: {{detail}} It waits for a person to let it go on or to take the task over: {{taskUrl}}"

    val ALL: List<NotificationMessage> =
        listOf(
            // A task that needs a person tells its assignee; in a QA phase, the people in the issue's QA field too. Two
            // messages on one event, apart by phase, so a stop is one comment either way.
            NotificationMessage(
                id = "needs-human",
                event = EventType.NEEDS_HUMAN,
                text = NEEDS_HUMAN_TEXT,
                to = mapOf(JIRA to Destination(mention = listOf(MentionRole.ASSIGNEE))),
                phases = DeliveryPhase.entries.filter { it != DeliveryPhase.DONE && !it.isQaPhase }.toSet(),
                builtIn = true,
            ),
            NotificationMessage(
                id = "needs-human-qa",
                event = EventType.NEEDS_HUMAN,
                text = NEEDS_HUMAN_TEXT,
                to = mapOf(JIRA to Destination(mention = listOf(MentionRole.ASSIGNEE, MentionRole.QA))),
                phases = DeliveryPhase.entries.filter { it.isQaPhase }.toSet(),
                builtIn = true,
            ),
            NotificationMessage(
                id = "research-question",
                event = EventType.RESEARCH_CONFLICTS,
                text =
                    "Research found {{count}} conflict(s) between the task's sources and needs clarification — " +
                        "please settle them here:\n{{conflicts}}",
                to = mapOf(JIRA to Destination(mention = listOf(MentionRole.ASKED))),
                builtIn = true,
            ),
            NotificationMessage(
                id = "pr-opened",
                event = EventType.PR_OPENED,
                text = "PR created in {{repo}} — {{prUrl}}",
                to = mapOf(JIRA to Destination(), GITHUB to Destination()),
                builtIn = true,
                tellsAuthor = true,
            ),
            // Why the issue has the assignee it has: said once, where the assignee was set.
            NotificationMessage(
                id = "assignee-set",
                event = EventType.ASSIGNEE_SET,
                text =
                    "Assigned to {{assignee}}: the implement agent recommended them as the reviewer for {{repo}}, and the issue had " +
                        "no assignee. {{assignee}} owns the task from Implement on.",
                to = mapOf(JIRA to Destination()),
                builtIn = true,
            ),
            NotificationMessage(
                id = "qa-verdict",
                event = EventType.QA_VERDICT,
                text = "QA agent finished: {{verdict}}{{note}}",
                to = mapOf(JIRA to Destination(), GITHUB to Destination()),
                builtIn = true,
                tellsAuthor = true,
            ),
            NotificationMessage(
                id = "qa-question",
                event = EventType.QA_QUESTION,
                text = "QA agent asks {{audience}} (round {{round}}/{{maxRounds}}): {{question}}",
                to = mapOf(JIRA to Destination(mention = listOf(MentionRole.ASKED))),
                builtIn = true,
            ),
            NotificationMessage(
                id = "qa-handed-over",
                event = EventType.QA_HANDED_OVER,
                text = "{{reason}}. Testing continues in Jira{{closes}}.",
                to = mapOf(JIRA to Destination()),
                builtIn = true,
            ),
            NotificationMessage(
                id = "qa-rework-finished",
                event = EventType.QA_REWORK_FINISHED,
                text = "{{outcome}}",
                to = mapOf(JIRA to Destination()),
                builtIn = true,
            ),
            NotificationMessage(
                id = "bug-fix-opened",
                event = EventType.BUG_FIX_OPENED,
                text = "fix PR(s) opened — {{prUrls}}",
                to = mapOf(JIRA to Destination()),
                builtIn = true,
            ),
            NotificationMessage(
                id = "bug-fix-merged-with-comments",
                event = EventType.BUG_FIX_MERGED_WITH_COMMENTS,
                text =
                    "{{count}} review comment(s) on {{repo}}#{{prNumber}} could not be addressed after {{attempts}} attempts; " +
                        "merged anyway on {{approvals}} approval(s) with green CI and no requested changes",
                to = mapOf(JIRA to Destination()),
                builtIn = true,
            ),
            NotificationMessage(
                id = "task-done",
                event = EventType.TASK_DONE,
                text = "{{gate}} approved by {{approver}} on the delivery portal — {{outcome}}.",
                to = mapOf(JIRA to Destination(), GITHUB to Destination()),
                builtIn = true,
                tellsAuthor = true,
            ),
            NotificationMessage(
                id = "task-closed-by-hand",
                event = EventType.TASK_CLOSED_BY_HAND,
                text = "{{note}} — {{outcome}}.",
                to = mapOf(JIRA to Destination(), GITHUB to Destination()),
                builtIn = true,
                tellsAuthor = true,
            ),
            // Where the task is talked over, said once on its issue: the channel and a link to the status pinned in it.
            NotificationMessage(
                id = "task-channel-opened",
                event = EventType.TASK_CHANNEL_OPENED,
                text = "Questions about this task are talked over in Slack, in {{channel}}: {{channelUrl}}",
                to = mapOf(JIRA to Destination()),
                builtIn = true,
            ),
            NotificationMessage(
                id = "task-picked-up",
                event = EventType.TASK_PICKED_UP,
                text = "Picked up in Cruise as {{issueKey}}: {{taskUrl}}",
                to = mapOf(GITHUB to Destination()),
                builtIn = true,
            ),
            NotificationMessage(
                id = "task-linked",
                event = EventType.TASK_LINKED,
                text = "Already in work in Cruise as {{issueKey}}: {{taskUrl}}",
                to = mapOf(JIRA to Destination(), GITHUB to Destination()),
                builtIn = true,
            ),
            NotificationMessage(
                id = "task-folded",
                event = EventType.TASK_FOLDED,
                text = "{{foldedKey}} was the same work as {{issueKey}} — it goes on there: {{taskUrl}}",
                to = mapOf(GITHUB to Destination()),
                builtIn = true,
            ),
            NotificationMessage(
                id = "prompt-changed",
                event = EventType.PROMPT_CHANGED,
                text = "{{what}}. Its next session runs it under your GitHub token — read it on the task's Settings tab.",
                to = mapOf(SLACK to Destination(mention = listOf(MentionRole.OWNER), via = SlackVia.DM)),
                builtIn = true,
                fixed = setOf(SLACK),
            ),
        )

    private val BY_ID = ALL.associateBy { it.id }

    fun byId(id: String): NotificationMessage? = BY_ID[id]
}
