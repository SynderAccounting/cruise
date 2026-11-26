package com.synder.cruise.delivery.service

/** Builds the first-turn context preamble prepended to a chat's opening message. */
object ChatPromptBuilder {
    fun buildContextPreamble(
        issueKey: String?,
        summary: String?,
        phase: String?,
        repos: List<String>,
        editMode: Boolean = false,
        primaryRepo: String? = null,
        jira: JiraContext? = null,
    ): String {
        val repoList = repos.joinToString(", ").ifBlank { "(none)" }
        return buildString {
            appendLine("You are a thinking partner for a software delivery team.")
            if (editMode) {
                appendLine(
                    "EDIT MODE is ON. You have READ-WRITE access to the '${primaryRepo ?: repos.firstOrNull() ?: "primary"}' " +
                        "repository and you MAY create, edit, and delete files there directly with the Edit/Write tools. " +
                        "Your changes apply immediately in this workspace, so when asked to change something, make the edit " +
                        "yourself instead of only proposing a snippet. You have NO shell (no Bash): do not run commands, " +
                        "install dependencies, build, commit, or push. Keep changes tightly scoped to what is requested.",
                )
            } else {
                appendLine(
                    "You have READ-ONLY access to these repositories: $repoList. " +
                        "You may read, search, and analyze the code, but you MUST NOT modify, create, or delete any files. " +
                        "Any implementation happens later through the delivery pipeline, not in this chat.",
                )
            }
            if (issueKey != null) {
                appendLine()
                appendLine("This chat is about delivery task $issueKey${summary?.let { ": $it" } ?: ""}.")
                if (phase != null) appendLine("The task is currently in the $phase phase.")
                appendLine(
                    "Prior phase outputs (research, design, plan, etc.) live in docs/$issueKey/ inside the repo — " +
                        "read them there when you need that context.",
                )
                append(jiraBlock(jira))
            }
            appendLine()
            appendLine("Be concise and concrete. Ask clarifying questions when the goal is ambiguous.")
        }.trim()
    }

    /**
     * What the CLI is handed for one turn. A fresh session gets the whole preamble (the ticket included); a
     * resumed one already has it, so it gets only [ticketUpdate] — what changed on the ticket meanwhile.
     */
    fun composeTurnMessage(
        resume: Boolean,
        contextPreamble: String?,
        ticketUpdate: String?,
        userContent: String,
    ): String {
        val head = if (resume) ticketUpdate else contextPreamble
        return if (head.isNullOrBlank()) userContent else "$head\n\n$userContent"
    }

    /**
     * What a CLI that keeps no conversation is handed for one turn — Codex's, Gemini's: the preamble, always, since it is
     * started anew each time; how it reads here; the conversation so far, [earlier], oldest first; and the new message. The
     * conversation is kept to its newest [HISTORY_BUDGET] characters, whole messages — the one that does not fit loses its
     * start — and says how many older ones were left out.
     */
    fun composeWholeConversation(
        contextPreamble: String?,
        earlier: List<Pair<Boolean, String>>,
        userContent: String,
    ): String {
        val kept = ArrayDeque<String>()
        var room = HISTORY_BUDGET
        for ((fromUser, content) in earlier.asReversed()) {
            if (room <= 0) break
            val text = content.trim()
            if (text.isEmpty()) continue
            val shown = if (text.length <= room) text else "[…] " + text.takeLast(room).trimStart()
            kept.addFirst((if (fromUser) "[USER]" else "[YOU]") + "\n" + shown)
            room -= shown.length
        }
        val leftOut = earlier.count { it.second.isNotBlank() } - kept.size
        return buildString {
            contextPreamble?.takeIf { it.isNotBlank() }?.let {
                appendLine(it)
                appendLine()
            }
            appendLine(READS_BY_SHELL)
            appendLine()
            if (kept.isEmpty()) {
                appendLine("THE MESSAGE TO ANSWER:")
            } else {
                appendLine(
                    "You keep no memory between messages. THE CONVERSATION SO FAR is below" +
                        (if (leftOut > 0) " — its $leftOut oldest message${if (leftOut == 1) "" else "s"} left out —" else ",") +
                        " then THE NEW MESSAGE, which is the one to answer.",
                )
                appendLine()
                appendLine("THE CONVERSATION SO FAR:")
                kept.forEach {
                    appendLine(it)
                    appendLine()
                }
                appendLine("THE NEW MESSAGE:")
            }
            append(userContent)
        }
    }

    /** How a chat's turn reads on a CLI started with a shell: by commands, in repositories it is shown read-only. */
    private const val READS_BY_SHELL =
        "You read and search by running commands — cat, rg, git log, git diff. The repositories are mounted read-only: " +
            "a write fails, and nothing here can commit or push. Do not try to change a file; say what you would change."

    /** How much of a conversation a turn is handed, in characters: its newest messages. */
    const val HISTORY_BUDGET = 60_000

    /**
     * Comments posted on the ticket since [since] — the previous turn in this chat. A resumed session never
     * sees the preamble again, so without this a comment written mid-conversation would never reach the agent
     * no matter how often the portal re-read Jira. Empty when nothing is new, or on a first turn ([since]
     * null), where the preamble carries the whole ticket anyway.
     */
    fun buildTicketUpdate(
        jira: JiraContext,
        since: java.time.Instant?,
    ): String {
        if (since == null) return ""
        val fresh = jira.comments.filter { it.created?.isAfter(since) == true }
        if (fresh.isEmpty()) return ""
        return PhasePromptBuilder.jiraCommentsBlock(fresh, newSince = null, descriptor = NEW_SINCE_LAST_TURN).trim()
    }

    private const val NEW_SINCE_LAST_TURN =
        "posted on the ticket since your last reply, so you have not seen them — they may change your answer"

    /**
     * The ticket as the portal read it, for a chat on a delivery task. Nothing here is optional decoration:
     * the agent has no Jira of its own, so without this block a chat about a task knew only its key and
     * one-line title, and reasoned about requirements it had never seen. Rendered with the phase prompts'
     * own helpers so the two never drift apart.
     */
    private fun jiraBlock(jira: JiraContext?): String {
        if (jira == null) return ""
        return buildString {
            if (!jira.description.isNullOrBlank()) {
                appendLine()
                appendLine("DESCRIPTION (from Jira):")
                appendLine(jira.description)
            }
            append(PhasePromptBuilder.jiraCustomSectionsBlock(jira.customSections))
            append(PhasePromptBuilder.jiraCommentsBlock(jira.comments, newSince = null, descriptor = PhasePromptBuilder.TICKET_DISCUSSION_DESCRIPTOR))
            append(PhasePromptBuilder.jiraSourceBlock(jira.sourceNotes))
        }
    }
}
