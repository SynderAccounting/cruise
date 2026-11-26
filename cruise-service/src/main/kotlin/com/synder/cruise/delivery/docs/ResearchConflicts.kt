package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.domain.ResearchConflict
import com.synder.cruise.delivery.docs.repository.ResearchConflictRepository
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.AgentDocument
import com.synder.cruise.delivery.dto.ResearchConflictsView
import com.synder.cruise.delivery.service.SessionWorkspaceManager
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.delivery.service.TaskJiraStatusService
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.Person
import com.synder.cruise.notifications.QuestionKind
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.notifications.slack.domain.SlackQuestion
import com.synder.cruise.notifications.slack.repository.SlackQuestionRepository
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The conflicts a Research run named between the task's sources — the `Conflict:` lines of its research.md's
 * "Open questions and conflicts" section, which [com.synder.cruise.delivery.service.PhasePromptBuilder] asks a local
 * session for and the analyst brief §4.4 an external one. Any is a question only a person can settle: the conflicts are
 * recorded and asked as the project's notifications say ([EventType.RESEARCH_CONFLICTS]: on the Jira issue mentioning the
 * assignee, else the reporter, by default; in the task's Slack channel, where a reply in the thread answers it) — once: a rerun
 * naming the same ones, already asked about, asks nothing new — and the autopilot runs no phase on top of them. Open questions stay in the document; the
 * next phase settles them with an assumption. A check that fails holds the autopilot too: a person looks then.
 */
@Component
class ResearchConflicts(
    private val repository: ResearchConflictRepository,
    private val reader: PhaseDocumentReader,
    private val workspace: SessionWorkspaceManager,
    private val jira: JiraClient,
    private val taskLog: TaskLog,
    private val settings: DeliverySettingsResolver,
    private val notifierService: NotifierService,
    private val slackQuestions: SlackQuestionRepository,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val taskJiraStatusService: TaskJiraStatusService,
) {
    /** After a local RESEARCH: the research.md of every repository in scope. True when it named conflicts. */
    fun afterLocalResearch(task: DeliveryTask): Boolean =
        safely(task) {
            record(task, scoped(task).mapNotNull { target -> localDocument(task, target)?.let { target.repo to it } }, LOCAL)
        }

    /** After an external analyst's RESEARCH: the research.md documents it reported. True when they named conflicts. */
    fun afterExternalResearch(
        task: DeliveryTask,
        documents: List<AgentDocument>,
        agent: String?,
    ): Boolean =
        safely(task) {
            val targets = scoped(task)
            val research =
                documents
                    .filter { isResearch(it.filename) }
                    .mapNotNull { document ->
                        // The repository as the writer files it: a blank one is the first of the work order, any other in any case.
                        val named = document.repo?.trim().orEmpty()
                        val repo =
                            if (named.isEmpty()) targets.firstOrNull()?.repo else targets.find { it.repo.equals(named, true) }?.repo ?: named
                        repo?.let { it to document.content }
                    }
            record(task, research, agent ?: "external agent")
        }

    /** The card's conflicts: those of the Research run that waits for approval now; null in any other phase or state. */
    fun cardInfo(task: DeliveryTask): ResearchConflictsView? {
        if (task.phase != DeliveryPhase.RESEARCH || task.phaseStatus != PhaseStatus.WAITING_APPROVAL) return null
        // No start on the clock — a Full rework clears it — and no run of the current attempt has ended yet.
        val started = task.phaseTimings.find { it.phase == DeliveryPhase.RESEARCH }?.startedAt ?: return null
        val latest = repository.findFirstByTaskIdOrderByCreatedAtDesc(task.id!!) ?: return null
        val at = latest.createdAt ?: return null
        // A row from before the current run's start belongs to the run Request Changes or a Full rework replaced.
        if (at.isBefore(started)) return null
        val slack = slackQuestionOf(latest)
        return ResearchConflictsView(
            conflicts = latest.conflicts.lines().filter { it.isNotBlank() },
            foundBy = latest.foundBy,
            askedAt = latest.jiraPostedAt ?: at,
            asked = latest.asked,
            posted = latest.jiraCommentId != null,
            jiraError = latest.jiraError,
            askedInSlack = slack != null,
            answer = slack?.answerText,
            answeredBy = slack?.answeredBy,
            answeredAt = slack?.answeredAt,
        )
    }

    internal fun record(
        task: DeliveryTask,
        documents: List<Pair<String, String>>,
        foundBy: String,
    ): Boolean {
        // Prefixed by the task's repositories, not by the documents read: a rework of one of two names its lines the same.
        val many = task.repoTargets.size > 1
        val lines = documents.flatMap { (repo, markdown) -> parse(markdown).map { if (many) "[$repo] $it" else it } }
        if (lines.isEmpty()) return false
        val text = lines.joinToString("\n")
        val autopilot = if (task.autopilot) "; $HOLD" else ""
        val previous = repository.findFirstByTaskIdOrderByCreatedAtDesc(task.id!!)
        // The same conflicts, already asked about: the question stands. One whose post failed is asked again.
        if (previous != null && previous.conflicts == text && asked(previous)) {
            repository.save(
                ResearchConflict(task.id!!, text, foundBy).apply {
                    asked = previous.asked
                    jiraCommentId = previous.jiraCommentId
                    jiraPostedAt = previous.jiraPostedAt
                },
            )
            taskLog.append(
                task,
                "\n--- Research named the same ${lines.size} conflict(s) as before — the question already stands$autopilot ---\n",
            )
            return true
        }
        // Saved before the question: a database that fails then fails before anybody is asked.
        val row = repository.save(ResearchConflict(task.id!!, text, foundBy))
        val where = ask(task, lines, row)
        repository.save(row)
        taskLog.append(task, "\n--- Research named ${lines.size} conflict(s) between the task's sources — $where$autopilot ---\n")
        return true
    }

    /** Whether [row]'s conflicts reached somebody: a Jira comment, or a question in the task's Slack channel. */
    private fun asked(row: ResearchConflict): Boolean = row.jiraCommentId != null || slackQuestionOf(row) != null

    /**
     * The Slack question [row]'s conflicts were asked by: the task's last Research question, when it was asked for [row] or for an
     * earlier run that named the very same conflicts (a rerun asks nothing new, and its row takes the question over).
     */
    fun slackQuestionOf(row: ResearchConflict): SlackQuestion? {
        val question = slackQuestions.findFirstByTaskIdAndKindOrderByAskedAtDesc(row.taskId, QuestionKind.RESEARCH) ?: return null
        if (question.refId == row.id) return question
        return question.takeIf { repository.findById(question.refId).map { it.conflicts == row.conflicts }.orElse(false) }
    }

    /**
     * The question, as the project's notifications send it: whom it asks is the Jira issue's assignee, else its reporter. What
     * Jira recorded goes on [row]; a question in the task's Slack channel is recorded for its thread. Answers where it was asked,
     * for the log.
     */
    private fun ask(
        task: DeliveryTask,
        lines: List<String>,
        row: ResearchConflict,
    ): String {
        val issueKey = taskJiraStatusService.jiraKeyOf(task)
        val issue =
            issueKey?.let { key ->
                runCatching { jira.getIssue(key) }
                    .onFailure { logger.warn { "${task.issueKey}: could not read $key for the mention: ${it.message}" } }
                    .getOrNull()
            }
        val accountId = issue?.assigneeAccountId ?: issue?.reporterAccountId
        row.asked =
            when {
                issue?.assigneeAccountId != null -> "the assignee" + (issue.assignee?.let { " ($it)" } ?: "")
                issue?.reporterAccountId != null -> "the reporter"
                else -> null
            }
        val result =
            notifierService.notify(
                NotificationEvent(
                    EventType.RESEARCH_CONFLICTS,
                    task,
                    mapOf("count" to lines.size.toString(), "conflicts" to lines.joinToString("\n") { "- $it" }),
                    asked = Person(jiraAccountId = accountId, email = task.assigneeEmail ?: taskGitHubIdentityService.ownerOf(task)),
                ),
            )
        result.jiraComment?.let { posted ->
            // Jira took the comment: one it answered without an id is still on the issue.
            row.jiraCommentId = posted.id ?: UNKNOWN_COMMENT
            row.jiraPostedAt = posted.created
        }
        val slack = result.slackMessage
        if (slack != null) {
            slackQuestions.save(SlackQuestion(task.id!!, QuestionKind.RESEARCH, row.id!!, slack.channelId, slack.ts))
        }
        if (row.jiraCommentId == null && slack == null) {
            row.jiraError = (result.failure ?: if (task.inJira) NOT_SENT else NO_ISSUE).take(MAX_ERROR)
            logger.warn { "${task.issueKey}: Research's conflicts reached nobody: ${row.jiraError}" }
            return "could not ask anybody: ${row.jiraError}"
        }
        return listOfNotNull(
            row.jiraCommentId?.let { "asked ${row.asked ?: "nobody in particular"} in Jira (comment $it)" },
            slack?.let { "asked in the task's Slack channel" },
        ).joinToString(" and ")
    }

    /**
     * Research's document as the local session left it: in its working copy first — the store may still hold an earlier run's
     * copy, such as an external analyst's, filed as the portal's own — else wherever readers find it.
     */
    private fun localDocument(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ): String? {
        val written =
            workspace
                .sessionDirOrNull(target.repo, target.branch)
                ?.let { workingCopy -> AgentFiles.readText(File(workingCopy, "docs/${task.issueKey}/$DOCUMENT"), workingCopy) }
        if (written != null) return written
        return runCatching { reader.read(task.issueKey, target.repo, target.branch, listOf(DOCUMENT))[DOCUMENT] }
            .onFailure { logger.warn { "${task.issueKey}: could not read $DOCUMENT of ${target.repo} for its conflicts: ${it.message}" } }
            .getOrNull()
    }

    /** [work], or — when it fails — a line in the task's log, and true: a Research nobody could check waits for a person too. */
    private fun safely(
        task: DeliveryTask,
        work: () -> Boolean,
    ): Boolean =
        try {
            work()
        } catch (e: Exception) {
            logger.error(e) { "${task.issueKey}: Research's conflicts could not be checked" }
            runCatching {
                taskLog.append(
                    task,
                    "\n--- Research's conflicts could not be checked (${e.message}) — a person decides: Approve or Request Changes ---\n",
                )
            }
            true
        }

    private fun scoped(task: DeliveryTask) = task.scopedTargets(PrimaryRepo.orderOf(settings))

    companion object {
        const val HEADING = "Open questions and conflicts"
        const val DOCUMENT = "research.md"
        const val LOCAL = "local"

        /** What the log says of the autopilot after a Research that named conflicts. */
        const val HOLD = "the autopilot waits for a person: Approve or Request Changes"
        private const val MAX_ERROR = 500
        private const val UNKNOWN_COMMENT = "unknown"

        private const val ITEM = "(?:[-*+]|\\d+[.)])"
        private val HEADING_LINE =
            Regex("^(#{1,6})\\s*(?:\\d+[.)]\\s*)?(?:\\*\\*)?${Regex.escape(HEADING)}(?:\\*\\*)?\\s*:?\\s*$", RegexOption.IGNORE_CASE)
        private val ANY_HEADING = Regex("^(#{1,6})\\s")
        private val CONFLICT =
            Regex("^$ITEM\\s+(?:\\*\\*)?conflict(?:\\s*\\d+)?(?:\\*\\*)?\\s*[:—–-]\\s*(?:\\*\\*)?\\s*(.+)$", RegexOption.IGNORE_CASE)
        private val BULLET = Regex("^$ITEM\\s+")
        private val FENCE = Regex("^(?:```|~~~)")

        /** Why a task made in Cruise's conflicts are asked nowhere but its card. */
        const val NO_ISSUE = "this task was made in Cruise and has no Jira issue to ask on — settle them with its owner"

        /** Why a Jira task's conflicts were asked nowhere: the project's notifications send the question to no channel it can use. */
        const val NOT_SENT = "the project's notifications send Research's question to no channel that is connected"

        /** What a Conflict line says when it means there is none — it is no conflict, and nothing goes to Jira. */
        private val NOTHING = Regex("^(?:none|n/?a|nothing|no conflicts?)(?:\\s+found)?\\s*[.!]?$", RegexOption.IGNORE_CASE)

        /** The writer's own rule ([AgentDocumentWriter]): no name, a blank one or a path is the phase's document. */
        private fun isResearch(filename: String?): Boolean {
            val name = filename?.trim()?.takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains('\\') && !it.contains("..") }
            return (name ?: DOCUMENT) == DOCUMENT
        }

        /**
         * The `Conflict:` entries of [markdown]'s "Open questions and conflicts" section — none when it has no such section. The
         * section runs to the next heading of its own level or above: a sub-heading inside it does not end it, and what a fenced
         * block holds is not read.
         */
        fun parse(markdown: String): List<String> {
            val lines = markdown.lines()
            val start = lines.indexOfFirst { HEADING_LINE.matches(it.trim()) }
            if (start < 0) return emptyList()
            val level = HEADING_LINE.find(lines[start].trim())!!.groupValues[1].length
            val found = mutableListOf<StringBuilder>()
            var current: StringBuilder? = null
            var fenced = false
            for (raw in lines.drop(start + 1)) {
                val line = raw.trim()
                if (FENCE.containsMatchIn(line)) fenced = !fenced
                val heading = if (fenced) null else ANY_HEADING.find(line)
                if (heading != null && heading.groupValues[1].length <= level) break
                val said =
                    if (fenced || heading != null) {
                        null
                    } else {
                        CONFLICT
                            .find(line)
                            ?.groupValues
                            ?.get(1)
                            ?.trim()
                            ?.trim('*')
                            ?.trim()
                    }
                current =
                    when {
                        fenced || heading != null || FENCE.containsMatchIn(line) -> null
                        said != null && said.isNotEmpty() && !NOTHING.matches(said) -> StringBuilder(said).also { found += it }
                        line.isEmpty() || BULLET.containsMatchIn(line) -> null
                        raw.first().isWhitespace() -> current?.append(' ')?.append(line)
                        else -> null
                    }
            }
            return found.map { it.toString().trim() }.filter { it.isNotEmpty() }
        }
    }
}
