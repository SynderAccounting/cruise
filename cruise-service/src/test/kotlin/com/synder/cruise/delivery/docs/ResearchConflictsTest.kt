package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.domain.ResearchConflict
import com.synder.cruise.delivery.docs.repository.ResearchConflictRepository
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.AgentDocument
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.service.DeliveryBotComment
import com.synder.cruise.delivery.service.PhasePromptBuilder
import com.synder.cruise.delivery.service.SessionWorkspaceManager
import com.synder.cruise.delivery.service.TaskJiraStatusService
import com.synder.cruise.delivery.service.noPersonalTokens
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.delivery.service.textAppendedTo
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.integration.jira.JiraPostedComment
import com.synder.cruise.notifications.jiraNotifier
import com.synder.cruise.notifications.slack.repository.SlackQuestionRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import java.io.File
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito

/**
 * The conflicts a Research run names between the task's sources: parsed from research.md's "Open questions and
 * conflicts" section, recorded once per run, posted to Jira for the assignee (or the reporter) and shown on the card
 * while the run they belong to is current.
 */
class ResearchConflictsTest {
    @TempDir lateinit var worktree: File

    /** Whether the session's working copy is there for [workspace] to give — off, the reader is asked. */
    private var withWorktree = false
    private val oneConflict =
        """
        ## Open questions and conflicts
        - Conflict: refund timing (ticket) vs sync window (code) — which wins — proceeding with: ticket
        """.trimIndent()

    private val twoConflicts =
        """
        ## Open questions and conflicts
        - Conflict: refund timing (ticket) vs sync window (code) — which wins — proceeding with: ticket
        - Conflict: currency rounding (ticket) vs existing rule (code) — rounding mode — proceeding with: existing rule
        """.trimIndent()

    private val anotherConflict =
        """
        ## Open questions and conflicts
        - Conflict: the other conflict
        """.trimIndent()

    // ── The repository, as a list ─────────────────────────────────────────────────

    private val rows = mutableListOf<ResearchConflict>()
    private var findFails = false
    private var queries = 0

    private val repository: ResearchConflictRepository =
        Mockito.mock(ResearchConflictRepository::class.java) { call ->
            when (call.method.name) {
                "findFirstByTaskIdOrderByCreatedAtDesc" -> {
                    if (findFails) throw IllegalStateException("the database is gone")
                    queries++
                    rows.filter { it.taskId == call.arguments[0] }.maxByOrNull { it.createdAt ?: Instant.MIN }
                }
                "save" -> {
                    val row = call.arguments[0] as ResearchConflict
                    if (row.id == null) row.stamped()
                    if (rows.none { it === row }) rows += row
                    row
                }
                else -> null
            }
        }

    /** Sets [BaseEntity]'s id/createdAt/updatedAt the way a save would — reflection, as the entity gives no setter. */
    private fun ResearchConflict.stamped(at: Instant = Instant.now()): ResearchConflict =
        apply {
            val base = BaseEntity::class.java
            base.getDeclaredField("id").apply { isAccessible = true }.set(this, UUID.randomUUID())
            base.getDeclaredField("createdAt").apply { isAccessible = true }.set(this, at)
            base.getDeclaredField("updatedAt").apply { isAccessible = true }.set(this, at)
        }

    // ── Jira: an issue to mention from, a comment to post ───────────────────────────

    private var issueAnswer: () -> JiraIssue = { issue() }
    private var postAnswer: () -> JiraPostedComment = { JiraPostedComment(id = "10001", created = Instant.parse("2026-10-19T10:00:00Z")) }

    /** Every comment posted: issueKey, text, the first account mentioned — in order. */
    private val postedTexts = mutableListOf<Triple<String, String, String?>>()

    private val jira: JiraClient =
        Mockito.mock(JiraClient::class.java) { call ->
            when (call.method.name) {
                "getIssue" -> issueAnswer()
                "addMultilineCommentWithMentions" -> {
                    @Suppress("UNCHECKED_CAST")
                    val mentions = call.arguments[2] as List<String>
                    postedTexts += Triple(call.arguments[0] as String, call.arguments[1] as String, mentions.firstOrNull())
                    postAnswer()
                }
                else -> null
            }
        }

    private fun issue(
        assignee: String? = null,
        assigneeAccountId: String? = null,
        reporterAccountId: String? = null,
    ) = JiraIssue(
        key = "ACME-700",
        summary = "Amazon report is missing refunds",
        status = "In Progress",
        issueType = "Task",
        assignee = assignee,
        assigneeAccountId = assigneeAccountId,
        reporterAccountId = reporterAccountId,
        qaUsers = emptyList(),
        score = null,
        flagged = false,
        flagComment = null,
        parentKey = null,
        fixVersions = emptyList(),
        migrationConfigChanges = null,
        subtasks = emptyList(),
        timeSpentSeconds = null,
        aggregateTimeSpentSeconds = null,
        affectedProducts = emptyList(),
        affectedProjects = emptyList(),
        customFields = emptyMap(),
    )

    // ── The settings resolver: every setting answers its own default ───────────────

    private val settings: DeliverySettingsResolver =
        Mockito.mock(DeliverySettingsResolver::class.java) { call -> if (call.method.name == "getString") call.arguments[1] else null }

    private val taskLog by lazy { taskLogSpy() }

    private val workspace: SessionWorkspaceManager =
        Mockito.mock(SessionWorkspaceManager::class.java) { call ->
            if (call.method.name == "sessionDirOrNull" && withWorktree) worktree else null
        }

    private val links = Mockito.mock(TaskLinkRepository::class.java)

    private fun system(reader: PhaseDocumentReader = Mockito.mock(PhaseDocumentReader::class.java)) =
        ResearchConflicts(
            repository,
            reader,
            workspace,
            jira,
            taskLog,
            settings,
            jiraNotifier(jira, settings, taskLog, links),
            Mockito.mock(SlackQuestionRepository::class.java),
            noPersonalTokens(),
            TaskJiraStatusService(jira, settings, links),
        )

    private fun task(
        phase: DeliveryPhase = DeliveryPhase.RESEARCH,
        issueKey: String = "ACME-700",
        status: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
    ): DeliveryTask =
        DeliveryTask(issueKey = issueKey, phase = phase, phaseStatus = status).apply {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(this, UUID.randomUUID())
        }

    // ── parse: the `Conflict:` lines of the "Open questions and conflicts" section ─

    @Test
    fun `conflict lines are collected in several forms, open questions and look-alikes are not, and a later heading ends the section`() {
        val markdown =
            """
            # Research

            ## Open questions and conflicts
            - Conflict: a vs b — x — proceeding with: y
            - **Conflict:** c vs d
            * Conflict — e
              continuation
            - Open question: something is unclear
            - Conflicts found: none
            - Conflict between X and Y: not the required form

            # Overview
            - Conflict: not here, the section already ended
            """.trimIndent()

        assertThat(ResearchConflicts.parse(markdown)).containsExactly(
            "a vs b — x — proceeding with: y",
            "c vs d",
            "e continuation",
        )
    }

    @Test
    fun `None found means no conflicts`() {
        assertThat(ResearchConflicts.parse("## Open questions and conflicts\nNone found.\n")).isEmpty()
    }

    @Test
    fun `a document with no such section has no conflicts`() {
        assertThat(ResearchConflicts.parse("# Research\nEverything lines up.\n")).isEmpty()
    }

    @Test
    fun `the heading is recognized at any heading level and in any case`() {
        assertThat(ResearchConflicts.parse("### open questions and conflicts\n- Conflict: a vs b\n")).containsExactly("a vs b")
    }

    // ── The heading text is shared with PhasePromptBuilder's prompt ────────────────

    @Test
    fun `the heading PhasePromptBuilder asks a Research session for is the one the parser looks for`() {
        assertThat(ResearchConflicts.HEADING).isEqualTo("Open questions and conflicts")
        val task = DeliveryTask(issueKey = "ACME-700", phase = DeliveryPhase.RESEARCH)
        val target = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "core", branch = "ACME-700-AI-x")
        val snapshot = PhaseSnapshot(1, SnapshotStatus.READY, Path.of("/opt/repos/.sources/ACME-700/snap-1"), Instant.now(), null)

        val prompt = PhasePromptBuilder.buildPrompt(task = task, target = target, snapshot = snapshot, commitDocuments = true)

        assertThat(prompt).contains("## ${ResearchConflicts.HEADING}")
    }

    // ── record: what a run with conflicts does ──────────────────────────────────────

    @Test
    fun `conflicts are recorded and posted to Jira, mentioning the assignee`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        val task = task().apply { autopilot = true }

        val result = system().record(task, listOf("core" to twoConflicts), ResearchConflicts.LOCAL)

        assertThat(result).isTrue()
        val row = rows.single()
        assertThat(row.foundBy).isEqualTo(ResearchConflicts.LOCAL)
        assertThat(row.conflicts.lines()).containsExactly(
            "refund timing (ticket) vs sync window (code) — which wins — proceeding with: ticket",
            "currency rounding (ticket) vs existing rule (code) — rounding mode — proceeding with: existing rule",
        )
        assertThat(row.asked).isEqualTo("the assignee (Kate)")
        assertThat(row.jiraCommentId).isEqualTo("10001")
        assertThat(row.jiraPostedAt).isEqualTo(Instant.parse("2026-10-19T10:00:00Z"))

        val (issueKey, text, mention) = postedTexts.single()
        assertThat(issueKey).isEqualTo("ACME-700")
        assertThat(mention).isEqualTo("acc-kate")
        assertThat(text).startsWith("${DeliveryBotComment.MARKER}: Research found 2 conflict(s) between the task's sources and needs clarification")
        assertThat(text).contains("- refund timing (ticket) vs sync window (code) — which wins — proceeding with: ticket")

        assertThat(taskLog.textAppendedTo(task))
            .contains("--- Research named 2 conflict(s) between the task's sources — asked the assignee (Kate) in Jira (comment 10001);")
            .contains("the autopilot waits for a person")
    }

    @Test
    fun `no assignee mentions the reporter instead`() {
        issueAnswer = { issue(reporterAccountId = "acc-reporter") }
        val task = task()

        system().record(task, listOf("core" to oneConflict), ResearchConflicts.LOCAL)

        assertThat(rows.single().asked).isEqualTo("the reporter")
        assertThat(postedTexts.single().third).isEqualTo("acc-reporter")
    }

    @Test
    fun `an issue that cannot be read for the mention still posts the comment, mentioning nobody`() {
        issueAnswer = { throw RuntimeException("Jira is unreachable") }
        val task = task()

        val result = system().record(task, listOf("core" to oneConflict), ResearchConflicts.LOCAL)

        assertThat(result).isTrue()
        val row = rows.single()
        assertThat(row.asked).isNull()
        assertThat(postedTexts.single().third).isNull()
        assertThat(row.jiraCommentId).isEqualTo("10001")
    }

    @Test
    fun `a Jira post that fails is recorded as an error, and the autopilot still holds`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        postAnswer = { throw RuntimeException("Jira is down") }
        val task = task().apply { autopilot = true }

        val result = system().record(task, listOf("core" to oneConflict), ResearchConflicts.LOCAL)

        assertThat(result).isTrue()
        val row = rows.single()
        assertThat(row.jiraCommentId).isNull()
        assertThat(row.jiraError).isEqualTo("ACME-700: Jira is down")
        assertThat(taskLog.textAppendedTo(task)).contains("could not ask anybody: ACME-700: Jira is down", "the autopilot waits for a person")
    }

    @Test
    fun `the same conflicts as the previous run post no new comment`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        val task = task()
        val sut = system()
        sut.record(task, listOf("core" to twoConflicts), ResearchConflicts.LOCAL)
        assertThat(postedTexts).hasSize(1)

        val result = sut.record(task, listOf("core" to twoConflicts), ResearchConflicts.LOCAL)

        assertThat(result).isTrue()
        assertThat(postedTexts).hasSize(1)
        assertThat(rows).hasSize(2)
        val latest = rows.last()
        assertThat(latest.jiraCommentId).isEqualTo("10001")
        assertThat(latest.asked).isEqualTo("the assignee (Kate)")
        assertThat(taskLog.textAppendedTo(task))
            .contains("Research named the same 2 conflict(s) as before — the question already stands")
    }

    @Test
    fun `no conflicts in the documents means nothing is saved, posted or logged`() {
        val task = task()

        val result = system().record(task, listOf("core" to "## Open questions and conflicts\nNone found.\n"), ResearchConflicts.LOCAL)

        assertThat(result).isFalse()
        assertThat(rows).isEmpty()
        assertThat(postedTexts).isEmpty()
        assertThat(taskLog.textAppendedTo(task)).isEmpty()
    }

    @Test
    fun `two repositories prefix their conflict lines with the repository name`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        val task = task()
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-700-AI-x"))
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "web", branch = "ACME-700-AI-x"))

        system().record(task, listOf("core" to oneConflict, "web" to anotherConflict), ResearchConflicts.LOCAL)

        assertThat(rows.single().conflicts.lines()).containsExactly(
            "[core] refund timing (ticket) vs sync window (code) — which wins — proceeding with: ticket",
            "[web] the other conflict",
        )
    }

    // ── afterLocalResearch / afterExternalResearch: where the documents come from ──

    @Test
    fun `afterLocalResearch reads research-md of every scoped repository through the reader`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        val task = task()
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-700-AI-x"))
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "web", branch = "ACME-700-AI-x"))
        val reader =
            Mockito.mock(PhaseDocumentReader::class.java) { call ->
                if (call.method.name != "read") {
                    null
                } else {
                    when (call.arguments[1] as String) {
                        "core" -> mapOf(ResearchConflicts.DOCUMENT to oneConflict)
                        "web" -> mapOf(ResearchConflicts.DOCUMENT to anotherConflict)
                        else -> emptyMap<String, String>()
                    }
                }
            }

        val result = system(reader).afterLocalResearch(task)

        assertThat(result).isTrue()
        val row = rows.single()
        assertThat(row.foundBy).isEqualTo(ResearchConflicts.LOCAL)
        assertThat(row.conflicts.lines()).containsExactly(
            "[core] refund timing (ticket) vs sync window (code) — which wins — proceeding with: ticket",
            "[web] the other conflict",
        )
    }

    @Test
    fun `afterLocalResearch with no conflicts anywhere reports none`() {
        val task = task()
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-700-AI-x"))
        val reader =
            Mockito.mock(PhaseDocumentReader::class.java) { call ->
                if (call.method.name == "read") mapOf(ResearchConflicts.DOCUMENT to "## Open questions and conflicts\nNone found.\n") else null
            }

        assertThat(system(reader).afterLocalResearch(task)).isFalse()
        assertThat(rows).isEmpty()
    }

    @Test
    fun `afterExternalResearch takes only the research-md documents, defaulting a null filename and a null repo`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        val task = task()
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-700-AI-x"))
        val documents =
            listOf(
                // No filename: the phase's own document — research.md — is meant.
                AgentDocument(repo = null, filename = null, content = oneConflict),
                // A different document altogether: not Research's conflicts section.
                AgentDocument(repo = "core", filename = "other.md", content = twoConflicts),
            )

        val result = system().afterExternalResearch(task, documents, "mac-1")

        assertThat(result).isTrue()
        val row = rows.single()
        assertThat(row.foundBy).isEqualTo("mac-1")
        assertThat(row.conflicts).isEqualTo("refund timing (ticket) vs sync window (code) — which wins — proceeding with: ticket")
    }

    @Test
    fun `a null agent name is recorded as the external agent`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        val task = task()
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-700-AI-x"))

        system().afterExternalResearch(task, listOf(AgentDocument(content = oneConflict)), null)

        assertThat(rows.single().foundBy).isEqualTo("external agent")
    }

    // ── cardInfo: what the card shows while RESEARCH is current ────────────────────

    @Test
    fun `cardInfo shows the current run's conflicts while the task is in RESEARCH`() {
        val task = task(phase = DeliveryPhase.RESEARCH)
        val started = Instant.parse("2026-10-19T09:00:00Z")
        task.phaseTimings.add(DeliveryPhaseTiming(taskId = task.id!!, phase = DeliveryPhase.RESEARCH, startedAt = started))
        val row =
            ResearchConflict(task.id!!, "a vs b", "local")
                .apply {
                    asked = "the assignee (Kate)"
                    jiraCommentId = "10001"
                }.stamped(at = started.plusSeconds(60))
        rows += row

        val view = system().cardInfo(task)

        assertThat(view).isNotNull()
        assertThat(view!!.conflicts).containsExactly("a vs b")
        assertThat(view.foundBy).isEqualTo("local")
        assertThat(view.askedAt).isEqualTo(row.createdAt)
        assertThat(view.asked).isEqualTo("the assignee (Kate)")
        assertThat(view.posted).isTrue()
        assertThat(view.jiraError).isNull()
    }

    @Test
    fun `a row from before the current run's start is not shown - it belongs to the run Request Changes replaced`() {
        val task = task(phase = DeliveryPhase.RESEARCH)
        val started = Instant.parse("2026-10-19T09:00:00Z")
        task.phaseTimings.add(DeliveryPhaseTiming(taskId = task.id!!, phase = DeliveryPhase.RESEARCH, startedAt = started))
        rows += ResearchConflict(task.id!!, "a vs b", "local").stamped(at = started.minusSeconds(60))

        assertThat(system().cardInfo(task)).isNull()
    }

    @Test
    fun `a task outside RESEARCH is never even queried`() {
        val task = task(phase = DeliveryPhase.DESIGN)

        assertThat(system().cardInfo(task)).isNull()
        assertThat(queries).isEqualTo(0)
    }

    // ── Review fixes: retries, the card's run, the working copy, the parser, failures ─

    @Test
    fun `a post that failed is tried again when the next run names the same conflicts`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        postAnswer = { throw RuntimeException("Jira is down") }
        val task = task()
        val sut = system()
        sut.record(task, listOf("core" to oneConflict), ResearchConflicts.LOCAL)
        postAnswer = { JiraPostedComment(id = "10002", created = Instant.parse("2026-10-19T11:00:00Z")) }

        sut.record(task, listOf("core" to oneConflict), ResearchConflicts.LOCAL)

        assertThat(postedTexts).hasSize(2)
        assertThat(rows.last().jiraCommentId).isEqualTo("10002")
        assertThat(taskLog.textAppendedTo(task)).doesNotContain("the question already stands")
    }

    @Test
    fun `the card shows nothing while the run is not waiting for approval, or after a Full rework cleared its clock`() {
        val running = task(status = PhaseStatus.RUNNING)
        running.phaseTimings.add(DeliveryPhaseTiming(taskId = running.id!!, phase = DeliveryPhase.RESEARCH, startedAt = Instant.now()))
        rows += ResearchConflict(running.id!!, "a vs b", "local").stamped()
        val reworked = task()
        reworked.phaseTimings.add(DeliveryPhaseTiming(taskId = reworked.id!!, phase = DeliveryPhase.RESEARCH, startedAt = null))
        rows += ResearchConflict(reworked.id!!, "c vs d", "local").stamped()

        assertThat(system().cardInfo(running)).isNull()
        assertThat(system().cardInfo(reworked)).isNull()
    }

    @Test
    fun `the card's time is when Jira took the comment`() {
        val task = task()
        val started = Instant.parse("2026-10-19T09:00:00Z")
        task.phaseTimings.add(DeliveryPhaseTiming(taskId = task.id!!, phase = DeliveryPhase.RESEARCH, startedAt = started))
        rows +=
            ResearchConflict(task.id!!, "a vs b", "local")
                .apply {
                    jiraCommentId = "10001"
                    jiraPostedAt = Instant.parse("2026-10-19T08:00:00Z")
                }.stamped(at = started.plusSeconds(60))

        assertThat(system().cardInfo(task)!!.askedAt).isEqualTo(Instant.parse("2026-10-19T08:00:00Z"))
    }

    @Test
    fun `a local run's research-md is read from its working copy before the store`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        val task = task()
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-700-AI-x"))
        withWorktree = true
        File(worktree, "docs/ACME-700").mkdirs()
        File(worktree, "docs/ACME-700/${ResearchConflicts.DOCUMENT}").writeText(oneConflict)
        // What the store still holds: an earlier run's document.
        val reader =
            Mockito.mock(PhaseDocumentReader::class.java) { call ->
                if (call.method.name == "read") mapOf(ResearchConflicts.DOCUMENT to anotherConflict) else null
            }

        system(reader).afterLocalResearch(task)

        assertThat(rows.single().conflicts).isEqualTo("refund timing (ticket) vs sync window (code) — which wins — proceeding with: ticket")
    }

    @Test
    fun `a sub-heading inside the section does not end it, a heading of its level does`() {
        val markdown =
            """
            ## Open questions and conflicts
            ### Conflicts
            - Conflict: a vs b
            ### Open questions
            - Open question: c
            ## Overview
            - Conflict: not here
            """.trimIndent()

        assertThat(ResearchConflicts.parse(markdown)).containsExactly("a vs b")
    }

    @Test
    fun `numbered lines, numbered conflicts and a numbered heading with a colon count`() {
        val markdown =
            """
            ## 1. Open questions and conflicts:
            1. Conflict: a vs b
            2) Conflict 2: c vs d
            - Conflict 3 — e vs f
            """.trimIndent()

        assertThat(ResearchConflicts.parse(markdown)).containsExactly("a vs b", "c vs d", "e vs f")
    }

    @Test
    fun `a Conflict line that says there is none is not a conflict`() {
        val markdown =
            """
            ## Open questions and conflicts
            - Conflict: none
            - Conflict: None found.
            - **Conflict:** N/A
            - Conflict: no conflicts
            - Open question: what about refunds — proceeding with: ignore them
            """.trimIndent()

        assertThat(ResearchConflicts.parse(markdown)).isEmpty()
    }

    @Test
    fun `what a fenced block holds is not read, and its comment lines end nothing`() {
        val markdown =
            """
            ## Open questions and conflicts
            ```
            # a shell comment
            - Conflict: an example, not a finding
            ```
            - Conflict: a vs b
            """.trimIndent()

        assertThat(ResearchConflicts.parse(markdown)).containsExactly("a vs b")
    }

    @Test
    fun `prefixes follow the task's repositories, not the documents read`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        val task = task()
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-700-AI-x"))
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "web", branch = "ACME-700-AI-x"))

        system().record(task, listOf("web" to anotherConflict), ResearchConflicts.LOCAL)

        assertThat(rows.single().conflicts).isEqualTo("[web] the other conflict")
    }

    @Test
    fun `a check that fails holds the autopilot and says so in the log`() {
        findFails = true
        val task = task()
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-700-AI-x"))
        val reader =
            Mockito.mock(PhaseDocumentReader::class.java) { call ->
                if (call.method.name ==
                    "read"
                ) {
                    mapOf(ResearchConflicts.DOCUMENT to oneConflict)
                } else {
                    null
                }
            }

        assertThat(system(reader).afterLocalResearch(task)).isTrue()
        assertThat(postedTexts).isEmpty()
        assertThat(taskLog.textAppendedTo(task)).contains("Research's conflicts could not be checked (the database is gone)")
    }

    @Test
    fun `with the autopilot off the log does not speak for it`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        val task = task()

        system().record(task, listOf("core" to oneConflict), ResearchConflicts.LOCAL)

        assertThat(taskLog.textAppendedTo(task)).contains("Research named 1 conflict(s)").doesNotContain("the autopilot")
    }

    @Test
    fun `a comment Jira took without an id still counts as posted`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        postAnswer = { JiraPostedComment(id = null, created = null) }
        val task = task()

        system().record(task, listOf("core" to oneConflict), ResearchConflicts.LOCAL)

        assertThat(rows.single().jiraCommentId).isEqualTo("unknown")
        assertThat(rows.single().jiraError).isNull()
    }

    @Test
    fun `an external document is research-md as the writer files it, and its repository in any case`() {
        issueAnswer = { issue(assignee = "Kate", assigneeAccountId = "acc-kate") }
        val task = task()
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "core", branch = "ACME-700-AI-x"))
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "web", branch = "ACME-700-AI-x"))
        val documents =
            listOf(
                AgentDocument(repo = " ", filename = " research.md ", content = oneConflict),
                AgentDocument(repo = "WEB", filename = "docs/ACME-700/research.md", content = anotherConflict),
                AgentDocument(repo = "core", filename = "Research.md", content = twoConflicts),
            )

        system().afterExternalResearch(task, documents, "mac-1")

        assertThat(rows.single().conflicts.lines()).containsExactly(
            "[core] refund timing (ticket) vs sync window (code) — which wins — proceeding with: ticket",
            "[web] the other conflict",
        )
    }
}
