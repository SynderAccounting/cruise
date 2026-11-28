package com.synder.cruise.delivery.external

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.config.HandoverFields
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionMode
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.isAnalysisPhase
import com.synder.cruise.delivery.dto.AgentClaimResponse
import com.synder.cruise.delivery.dto.AgentHandoverRules
import com.synder.cruise.delivery.dto.AgentJiraPayload
import com.synder.cruise.delivery.dto.AgentJiraSection
import com.synder.cruise.delivery.dto.AgentLeasePayload
import com.synder.cruise.delivery.dto.AgentRepoPayload
import com.synder.cruise.delivery.dto.AgentRulesPayload
import com.synder.cruise.delivery.dto.AgentSourcesRef
import com.synder.cruise.delivery.dto.AgentTaskPayload
import com.synder.cruise.delivery.dto.AnalystClaimResponse
import com.synder.cruise.delivery.dto.AnalystRepoPayload
import com.synder.cruise.delivery.dto.AnalystRulesPayload
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.github.GitHubTaskIssue
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.JiraHandoverComposer
import com.synder.cruise.delivery.service.JiraHandoverService
import com.synder.cruise.delivery.service.JiraPhaseContextReader
import com.synder.cruise.delivery.service.PrUrls
import com.synder.cruise.sources.SourceSettings
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import mu.KotlinLogging
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

/**
 * Assembles the claim responses — the full, self-sufficient work order for each family of external
 * work: [build] for IMPLEMENT and its reworks, [buildAnalyst] for the analysis phases. The documents come from
 * [PhaseDocumentReader] — the store, the working copy a local phase left them in, the branch — and only the ones the
 * run builds on ([PhaseDocuments.handedTo]); Jira context reuses the same reader the local prompt builder trusts; the
 * rules block carries the same settings the local prompt is built from, so both executors answer to one configuration.
 * What the run is asked to do with the work already there travels as `mode`, `feedback` and `brief`.
 */
@Component
class AgentClaimPayloadBuilder(
    private val taskRepository: DeliveryTaskRepository,
    private val settings: DeliverySettingsResolver,
    private val jiraPhaseContextReader: JiraPhaseContextReader,
    private val documentReader: PhaseDocumentReader,
    private val mapper: ObjectMapper,
    private val handoverSettings: JiraHandoverSettings,
    private val sources: SourceSettings,
    /** Whether the task's phases read the snapshot of its sources; null only in tests that build this by hand. */
    private val snapshotReadingService: SnapshotReadingService? = null,
    /** A GitHub task's issue; null only in tests that build this by hand: no issue is named. */
    private val gitHubTaskIssue: GitHubTaskIssue? = null,
) {
    companion object {
        /** How often the agent is asked to heartbeat — a tenth of the default two-hour lease. */
        const val HEARTBEAT_SECONDS = 600

        /** Same stamp the local prompt prints on comments, so both executors read one format. */
        private val COMMENT_TIME: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC)

        /**
         * What a QA hand-over's answer is held to: the composer's own sections, texts and limits — for the fields Settings
         * has the hand-over write, and only those lists asked for.
         */
        fun handoverRules(fields: HandoverFields): AgentHandoverRules {
            val notes = HandoverField.QA_NOTES in fields
            val migration = HandoverField.MIGRATION_CONFIG in fields
            val limits =
                buildMap {
                    if (notes) {
                        put("whatToTestOnTopOfTheTicket", JiraHandoverComposer.MAX_TEST_ITEMS)
                        put("whatElseCouldBeAffected", JiraHandoverComposer.MAX_AFFECTED_ITEMS)
                    }
                    if (migration) put("migrationConfig", JiraHandoverComposer.MAX_MIGRATION_ITEMS)
                }
            return AgentHandoverRules(
                lists = limits.keys.toList(),
                qaSections = if (notes) listOf(JiraHandoverComposer.TEST_HEADING, JiraHandoverComposer.AFFECTED_HEADING) else emptyList(),
                emptyQaSection = JiraHandoverComposer.NOTHING_TO_ADD,
                noMigrations = JiraHandoverComposer.NO_MIGRATIONS,
                maxItems = limits,
                maxItemLength = JiraHandoverComposer.MAX_ITEM_CHARS,
            )
        }
    }

    fun build(exec: PhaseExecution): AgentClaimResponse {
        val task =
            exec.taskId?.let { taskRepository.findById(it).orElse(null) }
                ?: throw ResponseStatusException(HttpStatus.CONFLICT, "the execution's task no longer exists")
        val primaryRepo = PrimaryRepo.orderOf(settings)
        val baseBranch = BaseBranch.require(settings)
        val org = GitHubOrgName.require(settings)
        val rework = exec.kind == ExecutionKind.REVIEW_REWORK
        // A QA hand-over reads every pull request and changes nothing: what it is handed is what was done and said.
        val handover = exec.kind == ExecutionKind.QA_HANDOVER
        val feedback = ReworkModes.decode(mapper, exec.payloadFeedback)
        val sessionTests = settings.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)
        val targets =
            when {
                handover -> task.targetsSorted(primaryRepo).filter { PrUrls.numberOf(it.prUrl) != null }
                rework -> task.repoTargets.filter { it.repo == exec.repo }
                else -> task.scopedTargets(primaryRepo)
            }
        // What the run builds on: the documents before it, and its own last version when it is to revise it — a review
        // round always is. A start-over is handed only the earlier ones: its own last version is what was thrown away.
        val docNames =
            if (handover) {
                listOfNotNull(PhaseDocuments.of(DeliveryPhase.IMPLEMENT), PhaseDocuments.of(DeliveryPhase.REVIEW))
            } else {
                PhaseDocuments.handedTo(
                    if (rework) DeliveryPhase.REVIEW else DeliveryPhase.IMPLEMENT,
                    amend = rework || exec.mode == ExecutionMode.REQUEST_CHANGES,
                    phases = task.phasesList(),
                )
            }
        val repos =
            targets.map { target ->
                AgentRepoPayload(
                    repo = target.repo,
                    cloneUrl = sources.git().agentCloneUrlOf(org, target.repo),
                    branch = target.branch,
                    baseBranch = baseBranch,
                    // Whenever the repository has one: a rework and a start-over push to it, and even a first start
                    // retried after the agent opened it must not open a second.
                    prUrl = target.prUrl,
                    prNumber = PrUrls.numberOf(target.prUrl),
                    docs = documentReader.read(task.issueKey, target.repo, target.branch, docNames),
                    startOver = !rework && !handover && target.attemptDiscarded,
                )
            }
        return AgentClaimResponse(
            executionId = exec.id!!,
            attempt = exec.attempt,
            kind = if (exec.kind == ExecutionKind.PHASE) exec.phaseKey else exec.kind.name,
            task =
                AgentTaskPayload(
                    taskId = task.id!!,
                    issueKey = task.issueKey,
                    summary = task.summary ?: "",
                    ownerEmail = task.operatorEmail ?: task.assigneeEmail,
                    tracker = task.tracker.name,
                    trackerRef = gitHubTaskIssue?.takeIf { task.inGitHub }?.refOf(task)?.toString(),
                    closesIssues = gitHubTaskIssue?.issuesOf(task).orEmpty(),
                ),
            repos = repos,
            jira = jiraFor(task, exec, "/api/agent"),
            rules =
                AgentRulesPayload(
                    tddRequired = settings.getBoolean(DeliverySettingKeys.TDD_REQUIRED, true) && sessionTests,
                    runTests = sessionTests || feedback?.source == FeedbackSource.CI,
                    prTitleFormat = settings.getString(DeliverySettingKeys.PR_TITLE_FORMAT, "{issueKey} [AI]: {description}"),
                    prMaxFilesBackend = settings.getInt(DeliverySettingKeys.PR_MAX_FILES_BACKEND, 20),
                    prMaxLinesBackend = settings.getInt(DeliverySettingKeys.PR_MAX_LINES_BACKEND, 1000),
                    prMaxFilesFrontend = settings.getInt(DeliverySettingKeys.PR_MAX_FILES_FRONTEND, 50),
                    // What this run hands back in its result: the review summary on a round of review fixes, nothing on a
                    // hand-over — its answer is the `handover` lists.
                    documentName = if (handover) "" else PhaseDocuments.of(if (rework) DeliveryPhase.REVIEW else DeliveryPhase.IMPLEMENT).orEmpty(),
                    handover =
                        if (handover) {
                            handoverRules(JiraHandoverService.asked(handoverSettings.fields(), JiraHandoverService.qaFollows(task)))
                        } else {
                            null
                        },
                ),
            lease =
                AgentLeasePayload(
                    claimToken = exec.claimToken.orEmpty(),
                    expiresAt = exec.leaseExpiresAt ?: Instant.now(),
                    heartbeatSeconds = HEARTBEAT_SECONDS,
                ),
            mode = exec.mode.name,
            feedback = feedback,
            // What a first start keeps besides its order is its brief; a round keeps its comments watermark there.
            brief = exec.payloadGuidance.takeIf { !rework && !handover && exec.mode == ExecutionMode.INITIAL },
            sources = sourcesFor(task, exec),
        )
    }

    /**
     * The analysis work order — RESEARCH, DESIGN or PLAN. The same ticket and the same documents the
     * IMPLEMENT order carries, minus everything about pull requests: the agent reads the repositories and
     * writes one document, and the portal is what puts that document on the branch.
     *
     * The branch is named but not prepared: an analysis phase pushes nothing, so at RESEARCH it may not
     * exist anywhere yet. What the agent reads is [AnalystRepoPayload.baseBranch].
     */
    fun buildAnalyst(exec: PhaseExecution): AnalystClaimResponse {
        val task =
            exec.taskId?.let { taskRepository.findById(it).orElse(null) }
                ?: throw ResponseStatusException(HttpStatus.CONFLICT, "the execution's task no longer exists")
        val phase =
            DeliveryPhase.entries.find { it.name == exec.phaseKey }?.takeIf { it.isAnalysisPhase }
                ?: throw ResponseStatusException(HttpStatus.CONFLICT, "${exec.phaseKey} is not an analysis phase")
        val primaryRepo = PrimaryRepo.orderOf(settings)
        val baseBranch = BaseBranch.require(settings)
        val org = GitHubOrgName.require(settings)
        return AnalystClaimResponse(
            executionId = exec.id!!,
            attempt = exec.attempt,
            phase = phase.name,
            task =
                AgentTaskPayload(
                    taskId = task.id!!,
                    issueKey = task.issueKey,
                    summary = task.summary ?: "",
                    ownerEmail = task.operatorEmail ?: task.assigneeEmail,
                    tracker = task.tracker.name,
                    trackerRef = gitHubTaskIssue?.takeIf { task.inGitHub }?.refOf(task)?.toString(),
                    closesIssues = gitHubTaskIssue?.issuesOf(task).orEmpty(),
                ),
            repos =
                task.scopedTargets(primaryRepo).map { target ->
                    AnalystRepoPayload(
                        repo = target.repo,
                        cloneUrl = sources.git().agentCloneUrlOf(org, target.repo),
                        branch = target.branch,
                        baseBranch = baseBranch,
                        docs =
                            documentReader.read(
                                task.issueKey,
                                target.repo,
                                target.branch,
                                PhaseDocuments.handedTo(phase, amend = exec.mode == ExecutionMode.REQUEST_CHANGES, phases = task.phasesList()),
                            ),
                    )
                },
            // Under the analyst base path, so an agent configured with one base never leaves it.
            jira = jiraFor(task, exec, "/api/agent/analyst"),
            rules =
                AnalystRulesPayload(
                    documentName = PhaseDocuments.of(phase) ?: "${phase.name.lowercase()}.md",
                    documentSections = PhaseDocuments.sectionsOf(phase),
                    prMaxFilesBackend = settings.getInt(DeliverySettingKeys.PR_MAX_FILES_BACKEND, 20),
                    prMaxLinesBackend = settings.getInt(DeliverySettingKeys.PR_MAX_LINES_BACKEND, 1000),
                    prMaxFilesFrontend = settings.getInt(DeliverySettingKeys.PR_MAX_FILES_FRONTEND, 50),
                ),
            lease =
                AgentLeasePayload(
                    claimToken = exec.claimToken.orEmpty(),
                    expiresAt = exec.leaseExpiresAt ?: Instant.now(),
                    heartbeatSeconds = HEARTBEAT_SECONDS,
                ),
            mode = exec.mode.name,
            feedback = ReworkModes.decode(mapper, exec.payloadFeedback),
            brief = exec.payloadGuidance.takeIf { exec.mode == ExecutionMode.INITIAL },
            sources = sourcesFor(task, exec),
        )
    }

    /**
     * The snapshot the run reads, through the agent's own read API — one for every run, analysis or not. Only on a task
     * whose phases read the snapshot and that has a finished one; `jira` stays either way, for agents on older briefs.
     */
    private fun sourcesFor(
        task: DeliveryTask,
        exec: PhaseExecution,
    ): AgentSourcesRef? = snapshotReadingService?.toRead(task)?.let { AgentSourcesRef.of("/api/agent/sources/${exec.id}", it) }

    /**
     * Description + comments travel inline; attachments as cruise-proxied URLs — the agent has no
     * Jira credentials, so it fetches the bytes back through the attachments endpoint (the URL index
     * is the downloaded file's name prefix, which is Jira's listing index). A Jira hiccup must not
     * fail the claim — the agent still gets the docs, which carry the analysis.
     */
    private fun jiraFor(
        task: DeliveryTask,
        exec: PhaseExecution,
        basePath: String,
    ): AgentJiraPayload? {
        val context =
            try {
                jiraPhaseContextReader.read(task)
            } catch (e: Exception) {
                logger.warn { "external: Jira context unavailable for ${task.issueKey}: ${e.message}" }
                null
            } ?: return null
        val attachmentUrls =
            context.attachmentPaths
                .mapNotNull { File(it).name.substringBefore('-').toIntOrNull() }
                .map { "$basePath/executions/${exec.id}/attachments/$it" }
        return AgentJiraPayload(
            description = context.description,
            // Stamped and oldest-first, like the local prompt renders them: requirements arrive as
            // comments the description was never updated with, and the newest one wins.
            comments = context.comments.map { "[${it.created?.let(COMMENT_TIME::format) ?: "unknown time"}] ${it.author ?: "?"}: ${it.text}" },
            attachmentUrls = attachmentUrls,
            issueType = context.issueType,
            affectedProducts = context.affectedProducts,
            sections = context.customSections.map { AgentJiraSection(it.label, it.text) },
            sourceNotes = context.sourceNotes,
        )
    }
}
