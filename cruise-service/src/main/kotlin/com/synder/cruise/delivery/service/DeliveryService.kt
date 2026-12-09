package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.config.RepoNames
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentSources
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.docs.ResearchConflicts
import com.synder.cruise.delivery.domain.ApprovalGate
import com.synder.cruise.delivery.domain.DeliveryFeedback
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.LogArchiveReason
import com.synder.cruise.delivery.domain.PhaseDocuments
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.SkippedSkills
import com.synder.cruise.delivery.domain.TaskBugSource
import com.synder.cruise.delivery.domain.TaskLink
import com.synder.cruise.delivery.domain.TaskSource
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.domain.reposCsvToNames
import com.synder.cruise.delivery.dto.CreateCruiseTaskRequest
import com.synder.cruise.delivery.dto.DeleteDeliveryTaskResult
import com.synder.cruise.delivery.dto.DeliveryFilterOptionsResponse
import com.synder.cruise.delivery.dto.DeliveryTaskPageResponse
import com.synder.cruise.delivery.dto.DeliveryTaskResponse
import com.synder.cruise.delivery.dto.ExternalRunInfo
import com.synder.cruise.delivery.dto.FeedbackInfo
import com.synder.cruise.delivery.dto.InsightInfo
import com.synder.cruise.delivery.dto.JiraHandoverByHandRequest
import com.synder.cruise.delivery.dto.JiraHandoverForm
import com.synder.cruise.delivery.dto.PhaseDocumentResponse
import com.synder.cruise.delivery.dto.PhaseGroupInfo
import com.synder.cruise.delivery.dto.PhaseTimingInfo
import com.synder.cruise.delivery.dto.QaClarificationView
import com.synder.cruise.delivery.dto.RepoTargetInfo
import com.synder.cruise.delivery.dto.ReportBugRequest
import com.synder.cruise.delivery.dto.TaskBugResponse
import com.synder.cruise.delivery.dto.TaskLinkInfo
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.QaAgentActivity
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import com.synder.cruise.delivery.needshuman.service.PhaseStopLines
import com.synder.cruise.delivery.needshuman.service.PrGrowthGuard
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.prompts.service.PromptTemplateSource
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubIssue
import com.synder.cruise.integration.github.GitHubIssueRef
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.phaseTitle
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.notifications.slack.service.TaskSlackChannelsService
import com.synder.cruise.security.Caller
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.skills.domain.RunSkills
import com.synder.cruise.skills.service.ProjectMappedSkills
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.nio.channels.ClosedByInterruptException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.RejectedExecutionException
import java.util.stream.Collectors
import mu.KotlinLogging
import org.springframework.data.domain.PageRequest
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

/** What the log says when the autopilot leaves a task in its last phase, for a person to close. */
fun autopilotStopsAtLastPhase(phase: DeliveryPhase): String =
    "the autopilot stops at $phase: it is this task's last phase, and closing the task is a person's call — approve it to close the task"

/**
 * What the end of a repository's session writes onto its task once the wrap-up is done: branch, pull request, review and PR Info state, any GitHub token
 * problem; for a new pull request, that none of its comments is handled yet and that nothing is owed or spent on CI fixes there. New insights are added as
 * their own rows.
 */
private val SESSION_WRAP_UP =
    OwnedFields(
        taskFields =
            listOf(
                DeliveryTask::githubTokenError,
                DeliveryTask::githubTokenErrorAt,
                DeliveryTask::jiraStatus,
                DeliveryTask::jiraTransitionError,
            ),
        targetFields =
            listOf(
                DeliveryRepoTarget::branchCreated,
                DeliveryRepoTarget::prUrl,
                DeliveryRepoTarget::reviewHandledCommentIds,
                DeliveryRepoTarget::reviewMonitorActive,
                DeliveryRepoTarget::reviewDocGenerated,
                DeliveryRepoTarget::reviewDocAttempts,
                DeliveryRepoTarget::reviewersRequested,
                DeliveryRepoTarget::recommendedReviewers,
                DeliveryRepoTarget::earlyReviewersRequested,
                DeliveryRepoTarget::reviewDocFromAgent,
                DeliveryRepoTarget::prState,
                DeliveryRepoTarget::prConflicts,
                DeliveryRepoTarget::prUnresolvedThreads,
                DeliveryRepoTarget::prCiState,
                DeliveryRepoTarget::prReviewRounds,
                DeliveryRepoTarget::reviewOwedCommentIds,
                DeliveryRepoTarget::ciFixAttempts,
            ),
    )

/** What a phase start's hooks own on the task: the first phase's Jira move and label and the REVIEW watch, written onto the task as it is. */
private val PHASE_START_HOOKS =
    OwnedFields(
        taskFields = listOf(DeliveryTask::jiraStatus, DeliveryTask::jiraTransitionError),
        targetFields =
            listOf(
                DeliveryRepoTarget::reviewMonitorActive,
                DeliveryRepoTarget::reviewDocGenerated,
                DeliveryRepoTarget::reviewDocAttempts,
            ),
    )

@Service
class DeliveryService(
    private val repository: DeliveryTaskRepository,
    private val jiraClient: JiraClient,
    private val agentSessionManager: AgentSessionManager,
    private val gitHubClient: GitHubClient,
    private val deliveryLifecycleService: DeliveryLifecycleService,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val phasesResolver: DeliveryPhasesResolver,
    private val workspaceManager: SessionWorkspaceManager,
    private val phaseDocuments: PhaseDocumentWorkspace,
    private val repoTargetRepository: DeliveryRepoTargetRepository,
    private val repoTargetTeardownService: RepoTargetTeardownService,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val taskGitHubTroubleService: TaskGitHubTroubleService,
    private val qaDeployService: QaDeployService,
    private val jiraPhaseContextReader: JiraPhaseContextReader,
    private val reviewHandoffService: ReviewHandoffService,
    private val bugFixRepository: DeliveryBugFixRepository,
    private val bugFixPrRepository: DeliveryBugFixPrRepository,
    private val phaseExecutor: PhaseExecutor,
    private val externalAgentDispatchService: ExternalAgentDispatchService,
    private val phaseExecutorPolicyService: PhaseExecutorPolicyService,
    private val executionRepository: PhaseExecutionRepository,
    private val documentStore: PhaseDocumentStore,
    private val storageTargets: DocumentStorageTargets,
    private val phaseTimeline: PhaseTimeline,
    private val taskLog: TaskLog,
    private val taskWriter: DeliveryTaskWriter,
    private val phaseStarts: PhaseStarts,
    private val jiraHandoverService: JiraHandoverService,
    /** Whether a phase reads the snapshot of its task's sources besides the Jira excerpt; null only in tests (excerpt only). */
    private val snapshotReadingService: SnapshotReadingService? = null,
    /** Research conflicts between the task's sources, posted to Jira and held for a person; null only in tests. */
    private val researchConflicts: ResearchConflicts? = null,
    /** Local-session gate: a local start is refused before it takes a place or writes anything; null only in tests. */
    private val localSessions: LocalSessionPolicy? = null,
    /** Whether the organization has QA; without it no task gets a QA phase. Null only in tests (QA on). */
    private val qa: QaFeature? = null,
    /** Which QA agent says it is at work on a task's QA phase, for the card; null only in tests. */
    private val qaAgentActivity: QaAgentActivity? = null,
    /** A person's Approve of REVIEW also approves the task's pull requests on GitHub; null only in tests. */
    private val gitHubApproveOnApprovalService: GitHubApproveOnApprovalService? = null,
    /** The project's prompt templates ([com.synder.cruise.delivery.prompts.service.PromptTemplateResolverService]). Null only in tests: the code's own. */
    private val promptTemplates: PromptTemplateSource? = null,
    /** The keys of tasks made in Cruise. Null only in tests that build the service by hand: they make none. */
    private val taskKeys: TaskKeys? = null,
    /** The bugs of tasks made in Cruise. Null only in tests that build the service by hand: they have none. */
    private val cruiseBugsService: CruiseBugsService? = null,
    /** Tasks' links to tracker items. Null only in tests that build the service by hand: they make no GitHub task. */
    private val taskLinks: TaskLinkRepository? = null,
    /** The settings each task runs on ([TaskSettingsSnapshotsService]). Null only in tests that build the service by hand: none is recorded. */
    private val taskSettingsSnapshotsService: TaskSettingsSnapshotsService? = null,
    /** How the task's people are told. Null only in tests that build the service by hand: nobody is. */
    private val notifierService: NotifierService? = null,
    /** The tasks' Slack channels, archived when a task is done or deleted. Null only in tests that build the service by hand. */
    private val taskSlackChannelsService: TaskSlackChannelsService? = null,
    /** The skills the project gives each phase, which its prompt lists the usable ones of ([ProjectMappedSkills]). Null only in tests: no phase gets any. */
    private val mappedSkills: ProjectMappedSkills? = null,
    /** What the cards of a list read besides the tasks, read once for the list. Null only in tests: each card reads its own. */
    private val taskCardReads: TaskCardReads? = null,
    /** Says a phase that ended waits for a person ([EventType.PHASE_WAITING]). Null only in tests that build the service by hand. */
    private val phaseWaitingNotice: PhaseWaitingNotice? = null,
    /** The flags that stop a task for a person: they hold the autopilot. Null only in tests that build the service by hand. */
    private val needsHumanFlagsService: NeedsHumanFlagsService? = null,
    /** Reads the stop lines an agent leaves in a phase's document. Null only in tests that build the service by hand. */
    private val phaseStopLines: PhaseStopLines? = null,
    /** Takes a pull request's files as its baseline when Review begins. Null only in tests that build the service by hand. */
    private val prGrowthGuard: PrGrowthGuard? = null,
) {
    private val reposBasePath: String
        get() = deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")

    companion object {
        // Keyed by name because that is what PhaseDocumentResponse carries and the UI tabs match on. [PhaseDocuments] is the one source: the tab shows a
        // document only if the writer used that name.
        private val PHASE_DOC_NAMES = PhaseDocuments.byPhase.mapKeys { (phase, _) -> phase.name }
        private val BUG_ISSUE_TYPES = setOf("bug", "acceptance bug")

        /** The type a task made in Cruise gets when the form names none: a plain task's phases. */
        const val DEFAULT_CRUISE_ISSUE_TYPE = "Task"

        /** Why a task cannot be made as "tested by the developer" in a project of an organization with QA that named no label. */
        const val NO_DEV_TESTING_LABEL =
            "This project names no dev-testing label, so a task cannot be marked as tested by its developer. " +
                "Choose the label in Project settings → QA → Dev-testing Jira label."

        /** Statuses an in-place rework accepts: Claude has stopped. A FAILED phase keeps its branch and PR, so feedback beats a full rework. */
        private val REWORKABLE_STATUSES = setOf(PhaseStatus.WAITING_APPROVAL, PhaseStatus.FAILED)

        /** The status a task takes on entering [nextPhase]. QA phases are human-driven, so the task waits for approval, not a queue slot. */
        fun statusOnEntering(nextPhase: DeliveryPhase): PhaseStatus =
            when {
                nextPhase == DeliveryPhase.DONE -> PhaseStatus.COMPLETED
                nextPhase.isQaPhase -> PhaseStatus.WAITING_APPROVAL
                else -> PhaseStatus.PENDING
            }

        /** Whether [QaPhasePermission] decides this approval: only a PERSON's QA approval; an agent's PASSED answers to the manager's setting. */
        fun qaApprovalGateApplies(
            phase: DeliveryPhase,
            humanApprover: Boolean,
        ): Boolean = phase.isQaPhase && humanApprover

        /**
         * Starts the clock of a QA phase nothing else starts (TESTING, TEST_RESULT: no session, no Start). PREPARATION is excluded: its timings row tells the
         * card whether to offer Start QA or Approve. Takes the id because [BaseEntity.id] is a JPA-assigned `val`.
         */
        fun stampHumanPhaseStart(
            task: DeliveryTask,
            taskId: UUID,
            phase: DeliveryPhase,
        ) {
            if (phase != DeliveryPhase.TESTING && phase != DeliveryPhase.TEST_RESULT) return
            stampPhaseStart(task, taskId, phase)
        }

        /** Starts [phase]'s clock unless it is already running — for a phase no session starts. */
        fun stampPhaseStart(
            task: DeliveryTask,
            taskId: UUID,
            phase: DeliveryPhase,
        ) {
            val existing = task.phaseTimings.find { it.phase == phase }
            if (existing == null) {
                task.phaseTimings.add(DeliveryPhaseTiming(taskId = taskId, phase = phase, startedAt = Instant.now()))
            } else if (existing.startedAt == null) {
                existing.startedAt = Instant.now()
            }
        }

        /** How deep [interrupted] looks into a failure's causes. */
        private const val MAX_CAUSES = 16

        /** True for Jira sub-tasks that should appear in the task's Bugs tab. */
        fun isAcceptanceBug(issueType: String): Boolean = issueType.trim().lowercase() in BUG_ISSUE_TYPES

        private val SESSION_TIME_FORMAT =
            DateTimeFormatter
                .ofPattern("yyyy-MM-dd HH:mm:ss")
                .withZone(ZoneOffset.UTC)

        /** Session boundary in the log; the UTC time goes AFTER the closing `===` because [DeliveryLifecycleService.scopedSessionLog] prefix-matches it. */
        fun sessionStartLine(
            repo: String,
            phase: DeliveryPhase,
            at: Instant,
        ): String = "${DeliveryLifecycleService.sessionStartMarker(repo, phase)} ${SESSION_TIME_FORMAT.format(at)} UTC"
    }

    @Transactional(readOnly = true)
    fun getById(id: UUID): DeliveryTaskResponse = withLinks(listOf(findOrThrow(id).toResponse())).single()

    /**
     * One page of the pipeline list. Filtering, search and "mine" run in SQL; paginating a client-filtered list would slice the wrong set.
     *
     * Its statements do not grow with its cards. Besides the tasks — with their count, each of their collections in one batch — and their links
     * in one statement, the page reads once for all its cards ([TaskCardReads]), each part only when a card needs it:
     * - every run of each task;
     * - the tasks' GitHub owners: who of them reaches the project and who saved a token for it, two statements a project;
     * - the settings the cards read, unset ones included, from memory after the first read;
     * - the latest QA hand-over of the tasks in the phase a hand-over leaves, RUNNING or WAITING_APPROVAL;
     * - the Research conflicts of the tasks whose Research waits for approval, and their Research questions in Slack once a card shows conflicts;
     * - for the tasks in REVIEW, who runs it: the project's active agents, and whether its organization runs sessions here, which the persistence
     *   context keeps after the first read.
     *
     * Each task's runs answer, with no statement, whether an agent's run is open on its IMPLEMENT RUNNING, which agent implemented it while it is
     * in REVIEW, and whether anything ran since its hand-over failed. The one read a card makes on its own is no statement: a FAILED IMPLEMENT
     * with a pull request in some of its repositories looks for implement.md of the others, on disk first and then in the document store. No
     * task's log is read.
     */
    @Transactional(readOnly = true)
    fun page(
        query: DeliveryTaskQuery,
        page: Int,
        size: Int,
        sort: DeliveryTaskSort = DeliveryTaskSort(),
    ): DeliveryTaskPageResponse {
        // The pageable carries no sort: DeliveryTaskSpecs owns the ordering (enum columns need a CASE the Pageable cannot express), and a sorted pageable
        // would override what the spec set.
        val pageable = PageRequest.of(page.coerceAtLeast(0), size.coerceIn(1, 200))
        val result = repository.findAll(DeliveryTaskSpecs.of(query, sort), pageable)
        val cards = cardsOf(result.content)
        return DeliveryTaskPageResponse(
            items = withLinks(result.content.map { it.toResponse(cards, includeQueueHold = false) }),
            totalElements = result.totalElements,
            totalPages = result.totalPages,
            page = pageable.pageNumber,
        )
    }

    /** The card is addressed by issue key in the URL, which a paged list can no longer find. */
    @Transactional(readOnly = true)
    fun getByIssueKey(issueKey: String): DeliveryTaskResponse =
        withLinks(
            listOf(
                (
                    repository.findByIssueKey(issueKey)
                        ?: throw NotFoundException("Delivery task not found: $issueKey")
                ).toResponse(),
            ),
        ).single()

    /** [responses] with their tasks' links, read in one query for them all. */
    private fun withLinks(responses: List<DeliveryTaskResponse>): List<DeliveryTaskResponse> {
        val links = taskLinks ?: return responses
        if (responses.isEmpty()) return responses
        val byTask = links.findByTaskIdIn(responses.map { UUID.fromString(it.id) }).groupBy { it.taskId }
        return responses.map { response ->
            byTask[UUID.fromString(response.id)]
                ?.sortedBy { it.createdAt }
                ?.map { TaskLinkInfo(it.id.toString(), it.provider.name, it.externalId, it.url, it.primary, it.state.name) }
                ?.let { response.copy(links = it) }
                ?: response
        }
    }

    /** Distinct values for the list filters, across all tasks — not just the page on screen. */
    @Transactional(readOnly = true)
    fun filterOptions(): DeliveryFilterOptionsResponse =
        DeliveryFilterOptionsResponse(
            jiraStatuses = repository.distinctJiraStatuses(),
            issueTypes = repository.distinctIssueTypes(),
            repos = repository.distinctRepos(),
            groups = phaseGroups(),
        )

    /** The pipeline's stages — what the card frames and what the list filters by: without QA, an organization has no QA stage. */
    fun phaseGroups(): List<PhaseGroupInfo> =
        PhaseGroup.entries
            .filter { it != PhaseGroup.QA || qa?.enabled() != false }
            .map { PhaseGroupInfo(it.name, it.label, it.phases) }

    @Transactional(readOnly = true)
    fun acceptanceBugs(id: UUID): List<TaskBugResponse> {
        val task = findOrThrow(id)
        // A task made in Cruise keeps its bugs in Cruise.
        if (!task.inJira) return cruiseBugsService?.list(task).orEmpty()
        val jql = "parent = ${JiraClient.jqlValue(task.issueKey)} ORDER BY created ASC"
        return jiraClient
            .searchIssues(jql, maxResults = 100)
            .issues
            .filter { isAcceptanceBug(it.issueType) }
            .map { TaskBugResponse(it.key, it.summary, it.status, it.issueType, it.assignee, it.description) }
    }

    /** Task [id]'s log past [after] characters, or the whole of it when it was replaced since ([TaskLog.since]). */
    @Transactional(readOnly = true)
    fun logSince(
        id: UUID,
        after: Int,
        epoch: Int?,
    ): TaskLogSlice = taskLog.since(id, after, epoch) ?: throw NotFoundException("Delivery task not found: $id")

    @Transactional
    fun createFromJira(
        issueKey: String,
        startedBy: String?,
        source: TaskSource = TaskSource.JIRA,
    ): DeliveryTaskResponse {
        if (repository.existsByIssueKey(issueKey)) {
            throw IllegalArgumentException("Task for $issueKey already exists")
        }

        val issue = jiraClient.getIssue(issueKey)
        // Jira finds an issue by its key in any case and answers with the key as it spells it: that one is the task's, so
        // "acme-12" makes ACME-12, and a task ACME-12 has already is not made a second time.
        val key = issue.key
        if (key != issueKey && repository.existsByIssueKey(key)) {
            throw IllegalArgumentException("Task for $key already exists")
        }

        // Validate Jira issue
        if (issue.issueType.equals("Epic", ignoreCase = true)) {
            throw IllegalArgumentException("Cannot create delivery task for Epic ($key)")
        }
        val projectKey = deliverySettingsResolver.jiraProjectKey()
        if (!key.startsWith("$projectKey-", ignoreCase = true)) {
            logger.warn { "$key is not from $projectKey project — creating anyway" }
        }

        val repos = extractRepos(issue)
        val branch = branchName(key, issue.summary)

        // A task re-created after a delete starts blank: local leftovers of a same-key attempt (worktree, local branch, remote-tracking ref) are discarded.
        // Remote state stays: an open PR/branch is the "attach" flow.
        for (repo in repos) {
            runCatching { repoTargetTeardownService.teardown(repo, branch, prUrl = null, deleteRemoteBranch = false) }
                .onFailure { logger.warn { "Pre-create scrub failed for $repo/$branch: ${it.message}" } }
        }

        // The labels decide more than who may press Start QA: a dev-tested issue gets no QA phases at all.
        val phases = phasesResolver.phasesFor(issue.issueType, issue.labels)
        val task =
            DeliveryTask(
                issueKey = key,
                summary = issue.summary,
                issueType = issue.issueType,
                phases = phases.joinToString(",") { it.name },
                phase = phases.first(),
                phaseStatus = PhaseStatus.PENDING,
                startedBy = startedBy,
                assignee = issue.assignee,
                assigneeEmail = issue.assigneeEmail,
                startedAt = Instant.now(),
                jiraStatus = issue.status,
                jiraLabels = issue.labels.joinToString(",").ifBlank { null },
                testServer = issue.testServer,
                source = source,
            )
        taskWriter.create(task) { stored ->
            for (repo in repos) {
                stored.repoTargets.add(
                    DeliveryRepoTarget(
                        taskId = stored.id!!,
                        repo = repo,
                        branch = branch,
                    ),
                )
            }
        }
        logger.info { "Created delivery task for $key → repos: $repos" }
        return task.toResponse()
    }

    /**
     * A task made in Cruise: no Jira issue behind it ([TaskTracker.NONE]), the project's next key ([TaskKeys]), phases from the issue type and dev-testing
     * label, repositories from the project's (first is primary). Starting it is the caller's next step.
     */
    @Transactional
    fun createInCruise(
        request: CreateCruiseTaskRequest,
        startedBy: String?,
        source: TaskSource = TaskSource.CRUISE,
    ): DeliveryTaskResponse {
        val keys = taskKeys ?: throw IllegalStateException("Tasks made in Cruise need TaskKeys")
        val title = request.title.trim()
        require(title.isNotEmpty()) { "A task needs a title" }
        val available = availableRepos()
        val named =
            request.repos
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        val unknown = named.filterNot { it in available }
        require(unknown.isEmpty()) { "Not a repository of this project: ${unknown.joinToString(", ")}" }
        // None named: a one-repository project takes it; with several, the task waits for the author to choose on its card, whose Start asks first.
        val repos = named.ifEmpty { listOfNotNull(available.singleOrNull()) }
        val issueType = request.issueType?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CRUISE_ISSUE_TYPE
        val labels =
            if (request.devTested) {
                val devTestingLabel = deliverySettingsResolver.getString(DeliverySettingKeys.QA_DEV_TESTING_LABEL, "").trim()
                require(devTestingLabel.isNotEmpty() || qa?.enabled() != true) { NO_DEV_TESTING_LABEL }
                listOfNotNull(devTestingLabel.takeIf { it.isNotEmpty() })
            } else {
                emptyList()
            }
        val task =
            taskOfOwnKey(
                keys = keys,
                title = title,
                issueType = issueType,
                labels = labels,
                repos = repos,
                startedBy = startedBy,
                source = source,
                tracker = TaskTracker.NONE,
                description = request.description?.trim()?.takeIf { it.isNotEmpty() },
            )
        logger.info { "Created Cruise task ${task.issueKey} (${source.name}) → repos: $repos" }
        return task.toResponse()
    }

    /**
     * A task made from GitHub issue [ref], stored in one transaction with its primary link so it never exists without its issue. Its text stays the issue's,
     * read live at each phase start.
     */
    fun createFromGitHub(
        issue: GitHubIssue,
        ref: GitHubIssueRef,
        issueType: String,
        startedBy: String,
    ): DeliveryTask {
        val keys = taskKeys ?: throw IllegalStateException("Tasks from GitHub need TaskKeys")
        val links = taskLinks ?: throw IllegalStateException("Tasks from GitHub need their links")
        val task =
            taskOfOwnKey(
                keys = keys,
                title = issue.title.trim().ifEmpty { ref.toString() },
                issueType = issueType,
                labels = issue.labels,
                repos = listOf(ref.repo),
                startedBy = startedBy,
                source = TaskSource.GITHUB,
                tracker = TaskTracker.GITHUB,
                description = null,
            ) { stored ->
                links.save(
                    TaskLink(
                        taskId = stored.id!!,
                        provider = LinkProvider.GITHUB,
                        externalId = ref.toString(),
                        url = issue.htmlUrl,
                        primary = true,
                        linkedBy = startedBy,
                    ),
                )
            }
        logger.info { "Created GitHub task ${task.issueKey} from $ref → repo: ${ref.repo}" }
        return task
    }

    /** Every GitHub issue linked to [task], `org/repo#n` — what its pull requests close. A copy is found by its key. */
    internal fun gitHubIssuesOf(task: DeliveryTask): List<String> {
        val id = task.id ?: repository.findByIssueKey(task.issueKey)?.id ?: return emptyList()
        return taskLinks
            ?.findByTaskIdOrderByCreatedAtAsc(id)
            .orEmpty()
            .filter { it.provider == LinkProvider.GITHUB }
            .map { it.externalId }
    }

    /** The GitHub issue [task] reports to (its primary link, `org/repo#n`); null for other tasks. A copy with no id is found by its key. */
    internal fun gitHubRefOf(task: DeliveryTask): String? {
        if (!task.inGitHub) return null
        val id = task.id ?: repository.findByIssueKey(task.issueKey)?.id ?: return null
        return taskLinks?.findByTaskIdAndPrimaryTrue(id)?.externalId
    }

    /** A task with a project-own key ([TaskKeys]): phases from [issueType]/[labels], a branch per repo, plus what [complete] adds, in one transaction. */
    private fun taskOfOwnKey(
        keys: TaskKeys,
        title: String,
        issueType: String,
        labels: List<String>,
        repos: List<String>,
        startedBy: String?,
        source: TaskSource,
        tracker: TaskTracker,
        description: String?,
        complete: (DeliveryTask) -> Unit = {},
    ): DeliveryTask {
        val issueKey = keys.next()
        val branch = branchName(issueKey, title)
        val phases = phasesResolver.phasesFor(issueType, labels)
        val task =
            DeliveryTask(
                issueKey = issueKey,
                summary = title,
                issueType = issueType,
                phases = phases.joinToString(",") { it.name },
                phase = phases.first(),
                phaseStatus = PhaseStatus.PENDING,
                startedBy = startedBy,
                startedAt = Instant.now(),
                jiraLabels = labels.joinToString(",").ifBlank { null },
                source = source,
                tracker = tracker,
                description = description,
            )
        return taskWriter.create(task) { stored ->
            for (repo in repos) {
                stored.repoTargets.add(DeliveryRepoTarget(taskId = stored.id!!, repo = repo, branch = branch))
            }
            complete(stored)
        }
    }

    /** Report bug on the card: a bug of task [id], made in Cruise and in a QA phase, filed by [reportedBy]. */
    fun reportBug(
        id: UUID,
        request: ReportBugRequest,
        reportedBy: String?,
    ): TaskBugResponse {
        val bugs = cruiseBugsService ?: throw IllegalStateException("Bugs of tasks made in Cruise need CruiseBugsService")
        val bug = bugs.report(findOrThrow(id), request.title, request.description, TaskBugSource.PERSON, reportedBy)
        return TaskBugResponse(bug.bugKey, bug.summary, bug.status, CruiseBugsService.BUG_TYPE, null, bug.description)
    }

    /** Replaces the text of a task made in Cruise; a Jira task's text is Jira's to change. */
    fun updateDescription(
        id: UUID,
        description: String?,
    ): DeliveryTaskResponse {
        val text = description?.trim()?.takeIf { it.isNotEmpty() }
        val task =
            taskWriter.update(id) { task ->
                require(!task.inJira) { "${task.issueKey} is a Jira issue: change its description in Jira" }
                require(!task.inGitHub) { "${task.issueKey} is a GitHub issue's task: change its text on the issue" }
                task.description = text
                task
            } ?: throw NotFoundException("Delivery task not found: $id")
        return task.toResponse()
    }

    /**
     * Approve, and with [autoStart] Approve & Run Next ([advance]); not one transaction, since the Jira, GitHub and git work after the short move writes for
     * itself. [approvedBy] is the approving person's email, null for autopilots; only a person's Approve approves the PRs on GitHub.
     */
    fun advancePhase(
        id: UUID,
        autoStart: Boolean = false,
        approvedBy: String? = null,
    ): DeliveryTaskResponse = advance(id, autoStart, humanApprover = true, approvedBy = approvedBy)

    /**
     * A QA agent's PASSED verdict closing the task (`delivery.qa-agent-resolution-mode` = auto-approve-on-pass). It takes the operator's own path so Jira
     * move, comment, timings and DONE are the same events; only [QaPhasePermission] is skipped, since the authority is the manager's setting, not ROLE_AGENT.
     */
    fun approveQaOnAgentPass(id: UUID): DeliveryTaskResponse = advance(id, autoStart = false, humanApprover = false)

    /**
     * A QA person's Approve of QA phase task [id], pressed for them by the QA agent ([com.synder.cruise.delivery.external.service.QaAgentService.approveFor]). It is
     * the card's button ([advancePhase]), with the QA gate asked about [approval]'s person and their project roles. The log line, audit row and done comment
     * credit the person through the agent ([RelayedQaApproval]).
     */
    fun approveQaRelayed(
        id: UUID,
        approval: RelayedQaApproval,
    ): DeliveryTaskResponse = advance(id, autoStart = false, humanApprover = true, relayed = approval)

    /** A QA agent handing PREPARATION to people: a human Approve's move minus [QaPhasePermission]; the agent's registered verdict is the authority. */
    @Audited(action = "qa handover", module = "delivery")
    fun advanceOnQaHandover(id: UUID): DeliveryTaskResponse {
        val task = findOrThrow(id)
        check(task.phase == DeliveryPhase.PREPARATION) {
            "${task.issueKey} is in ${task.phase} — only PREPARATION is handed onward"
        }
        // Advancing a Preparation with no Testing after it would fall through to DONE and close the issue.
        val seq = task.phasesList()
        check(seq.getOrNull(seq.indexOf(task.phase) + 1) == DeliveryPhase.TESTING) {
            "${task.issueKey} has no TESTING phase after PREPARATION — a hand-over must not close the task"
        }
        val response = advance(id, autoStart = false, humanApprover = false)
        AuditNote.set("${task.issueKey}: handed over to people by a QA agent — PREPARATION → TESTING")
        return response
    }

    /**
     * The Jira sync closing a task a QA agent handed to people ([DeliveryTask.qaHandedOverAt]) once Jira shows the mapped done status: the one place where
     * Jira decides a task is done. A QA task a side session left RUNNING is refused and retried next sync. Later QA phases are dropped in the move's own
     * transaction so [advance] lands on DONE.
     */
    @Audited(action = "close on jira done", module = "delivery")
    fun closeOnJiraDone(
        id: UUID,
        jiraStatus: String,
    ): DeliveryTaskResponse {
        val task = findOrThrow(id)
        check(task.qaHandedOverAt != null) { "${task.issueKey} was not handed over to people" }
        check(task.phase.isQaPhase) { "${task.issueKey} is in ${task.phase}, not a QA phase" }
        check(task.phaseStatus == PhaseStatus.WAITING_APPROVAL || task.phaseStatus == PhaseStatus.COMPLETED) {
            "Cannot advance: ${task.issueKey} is ${task.phaseStatus} in ${task.phase} — a side session may still be running; the sync will try again"
        }
        val response =
            advance(id, autoStart = false, humanApprover = false, announceDone = false) { fresh ->
                val seq = fresh.phasesList()
                seq.drop(seq.indexOf(fresh.phase) + 1).filter { it.isQaPhase }.forEach { fresh.dropPhase(it) }
            }
        AuditNote.set("${task.issueKey}: closed — Jira reached $jiraStatus")
        logger.info { "${task.issueKey} closed: Jira reached $jiraStatus while the task was handed over to people" }
        return response
    }

    /**
     * Moves the task to the next phase: the one mover behind Approve, the autopilot, a QA hand-over and the Jira-driven close.
     *
     * Decided on the task as loaded; the move is one short transaction on the task as it is now ([movePhase]), refused if somebody moved or stopped it
     * meanwhile. The slow follow-up (Jira, review hand-off, worktree release, next start) runs outside any transaction ([afterTheMove]), or it would hold the
     * row lock while Jira and GitHub answer.
     *
     * [announceDone] = false skips the done announcement when Jira already says done ([closeOnJiraDone]). [relayed] is a QA person's approval pressed by an
     * agent: their roles pass the gate and the audit row, log and comment are theirs.
     */
    private fun advance(
        id: UUID,
        autoStart: Boolean,
        humanApprover: Boolean,
        announceDone: Boolean = true,
        relayed: RelayedQaApproval? = null,
        approvedBy: String? = null,
        alsoOnMove: (DeliveryTask) -> Unit = {},
    ): DeliveryTaskResponse {
        val task = findOrThrow(id)
        // A relayed approval is a QA person's, of a QA phase: nothing else may be approved on someone's behalf.
        check(relayed == null || task.phase.isQaPhase) { "${task.issueKey} is in ${task.phase} — only a QA phase is approved through a QA agent" }
        check(relayed == null || TenantContext.get()?.projectId.let { it == null || it == task.projectId }) {
            "${task.issueKey} is not in the project this request runs in — an approval cannot be relayed across projects"
        }
        // Does NOT claim the task: approving is a review action, and moving someone else's task onto the approver's GitHub account put whole tasks' PRs under
        // whoever pressed Approve. Start/continue claims; setOwner hands over.

        val canAdvanceNormally =
            task.phaseStatus == PhaseStatus.WAITING_APPROVAL || task.phaseStatus == PhaseStatus.COMPLETED
        val canForceFromFailed =
            task.phaseStatus == PhaseStatus.FAILED && isImplementEffectivelyComplete(task)
        if (!canAdvanceNormally && !canForceFromFailed) {
            throw IllegalStateException("Cannot advance: current phase status is ${task.phaseStatus}")
        }
        if (qaApprovalGateApplies(task.phase, humanApprover)) {
            val devTestingLabel =
                deliverySettingsResolver.getString(
                    DeliverySettingKeys.QA_DEV_TESTING_LABEL,
                    "",
                )
            // A relayed approval uses the person's roles in the task's project, and takes the role itself: the dev-testing label, which lets anyone press the
            // button, names nobody.
            val roles = relayed?.approver?.roles ?: QaPhasePermission.currentRoles()
            val labels = if (relayed == null) task.jiraLabelsList() else emptyList()
            if (!QaPhasePermission.allowed(roles, labels, devTestingLabel)) {
                throw AccessDeniedException(
                    QaPhasePermission.refusal(devTestingLabel, action = "Approving the QA phase"),
                )
            }
        }

        if (jiraHandoverService.appliesTo(task)) {
            val trigger = if (autoStart) JiraHandoverTrigger.APPROVE_AND_RUN_NEXT else JiraHandoverTrigger.APPROVE
            val approver = approvedBy ?: JiraHandoverService.AUTOPILOT
            AuditNote.set("${task.issueKey}: approved ${task.phase} — handing over to QA")
            return jiraHandoverService.start(id, trigger, approver).toResponse()
        }

        val move =
            taskWriter.update(id) { fresh ->
                // The decision above was made on the task as it was loaded; anything somebody did since stands.
                if (fresh.phase != task.phase || fresh.phaseStatus != task.phaseStatus) {
                    throw IllegalStateException("Cannot advance: ${fresh.issueKey} is ${fresh.phaseStatus} in ${fresh.phase} now")
                }
                alsoOnMove(fresh)
                movePhase(fresh, id)
            } ?: throw NotFoundException("Delivery task not found: $id")
        // What the audit row says. Only this code knows the phase being LEFT; the response carries the one entered.
        if (relayed == null) {
            AuditNote.set("${move.task.issueKey}: approved ${move.from} → ${move.to}")
        } else {
            // The person's decision, so the row is theirs: they were checked as able to approve in this very project.
            AuditNote.set(relayed.auditSummary(move.from, move.task.issueKey))
            AuditNote.actingFor(relayed.approver.email)
        }
        logger.info { "Advanced ${move.task.issueKey} to phase ${move.to}${relayed?.let { " — approved by ${it.credit}" }.orEmpty()}" }
        // The move replaced the log: the next phase's opens with who approved the one before it.
        relayed?.let { taskLog.append(id, "${it.logLine} — ${move.from} → ${move.to}\n") }
        afterTheMove(
            move,
            leftReviewByHand = canAdvanceNormally && move.from == DeliveryPhase.REVIEW,
            autoStart,
            announceDone,
            relayed,
            approvedBy,
        )
        return findOrThrow(id).toResponse()
    }

    /** What [movePhase] did: the task as it wrote it, the phase it left, the one it entered, and the status it entered with. */
    private class PhaseMove(
        val task: DeliveryTask,
        val from: DeliveryPhase,
        val to: DeliveryPhase,
        val status: PhaseStatus,
        /** An agent-run REVIEW: no session starts it, the monitor drives it. */
        val reviewByAgent: Boolean,
    )

    /**
     * The move itself, on [task] — the copy [DeliveryTaskWriter.update] loaded — with everything a new phase resets. [to] is the
     * phase after this one; Close as done passes DONE.
     */
    private fun movePhase(
        task: DeliveryTask,
        id: UUID,
        to: DeliveryPhase = task.phaseAfter(),
    ): PhaseMove {
        val from = task.phase
        val nextPhase = to

        // Defensive: ensure the phase we're leaving has completedAt stamped.
        task.phaseTimings.find { it.phase == from && it.completedAt == null }?.let {
            it.completedAt = Instant.now()
        }
        // A task going straight to DONE has no QA start to end its review watch, so it ends here. Into QA the watch continues (afterTheMove,
        // QaDeployService.markQaStarted).
        if (nextPhase == DeliveryPhase.DONE) {
            task.repoTargets.forEach { it.reviewMonitorActive = false }
        }
        task.phase = nextPhase
        // An agent-run REVIEW has no session to start it: the monitor drives it, and the task waits like a QA phase.
        val reviewByAgent = nextPhase == DeliveryPhase.REVIEW && reviewByAgent(task)
        task.phaseStatus = if (reviewByAgent) PhaseStatus.WAITING_APPROVAL else statusOnEntering(nextPhase)
        taskLog.replace(task, null, LogArchiveReason.PHASE_MOVED_ON, phase = from)
        if (nextPhase == DeliveryPhase.DONE) task.completedAt = Instant.now()
        task.watchdogRestarts = 0
        task.reconcileResumes = 0
        task.reworkRepos = null
        // A start of the phase left behind is no start of the next one.
        task.startRequest = null
        // Clearing the scope widens scopedTargets, so a stale index would still be in range; reset it explicitly.
        task.currentRepoIndex = 0
        // TESTING and TEST_RESULT have no session and no Start button — this is their only clock.
        stampHumanPhaseStart(task, id, nextPhase)
        if (reviewByAgent) stampPhaseStart(task, id, DeliveryPhase.REVIEW)
        return PhaseMove(task, from, nextPhase, task.phaseStatus, reviewByAgent)
    }

    /**
     * The end of a QA hand-over whose fields are on the Jira issue [writtenTo]: the approval's move, made on the task as it is, only while the hand-over attempt
     * is still running (a Stop meanwhile stands). The rest is the usual [afterTheMove]: a person's approval takes the issue to QUEUED FOR TEST, the autopilot's
     * only while auto-transitions are on, and a task with no QA phases closes.
     */
    fun completeJiraHandover(
        id: UUID,
        texts: JiraHandoverTexts,
        by: String,
        dropped: List<String>,
        writtenTo: String,
    ) {
        var ended: JiraHandover? = null
        val move =
            taskWriter.update(id) { fresh ->
                ended = jiraHandoverService.endAsWritten(fresh, texts, by) ?: return@update null
                movePhase(fresh, id)
            }
        val approval = ended?.trigger
        if (move == null || approval == null) {
            taskLog.append(id, "\n[hand-over] the fields are on the Jira issue $writtenTo, but the task changed meanwhile — it stays where it is\n")
            logger.info { "Hand-over of $id written to $writtenTo, but the task is no longer handing over — no move" }
            return
        }
        val title = JiraHandoverService.title(qaFollows = move.to.isQaPhase)
        taskLog.append(id, handoverWrittenLog(title, writtenTo, texts, by, dropped))
        logger.info { "${move.task.issueKey}: ${title.lowercase()} written to $writtenTo by $by — ${move.from} → ${move.to}" }
        afterTheMove(
            move,
            leftReviewByHand = approval != JiraHandoverTrigger.AUTOPILOT,
            autoStart = approval == JiraHandoverTrigger.APPROVE_AND_RUN_NEXT,
            announceDone = true,
            // Whose approval this was: the person who asked for the hand-over — never the autopilot's.
            approvedBy = ended?.requestedBy?.takeIf { approval != JiraHandoverTrigger.AUTOPILOT && it != JiraHandoverService.AUTOPILOT },
        )
        if (approval == JiraHandoverTrigger.AUTOPILOT) {
            movingJira(
                move.task,
                "Jira transition after the autopilot's hand-over",
            ) { deliveryLifecycleService.onReviewApprovedByAutopilot(move.task) }
        }
    }

    /** What the new phase's log says about the hand-over: the issue, each field exactly as written, and what was left out. */
    private fun handoverWrittenLog(
        title: String,
        writtenTo: String,
        texts: JiraHandoverTexts,
        by: String,
        dropped: List<String>,
    ): String =
        buildString {
            append("--- $title WRITTEN TO JIRA $writtenTo ($by) ---\n")
            texts.notes?.let { append(handoverFieldLine("Notes for QA", HandoverField.QA_NOTES in texts.kept)).append(it).append("\n\n") }
            texts.migration?.let {
                append(handoverFieldLine("Migration config changes", HandoverField.MIGRATION_CONFIG in texts.kept)).append(it).append('\n')
            }
            if (dropped.isNotEmpty()) {
                append("\nLeft out (${dropped.size}):\n")
                dropped.forEach { append("- ").append(it).append('\n') }
            }
            append("---\n")
        }

    /** The heading of a field in the hand-over's log: a field kept as a person wrote it says so, and that the text is Cruise's own. */
    private fun handoverFieldLine(
        label: String,
        kept: Boolean,
    ): String = if (kept) "$label — left as a person wrote it on the issue; Cruise's version, not written:\n" else "$label:\n"

    /** What Fill in by hand opens with ([JiraHandoverService.byHandForm]). */
    fun handoverForm(id: UUID): JiraHandoverForm = jiraHandoverService.byHandForm(findOrThrow(id).id!!)

    /** Fill in by hand: the person's own texts written to Jira as the QA hand-over, and the task moved on as their approval would. */
    fun handoverByHand(
        id: UUID,
        request: JiraHandoverByHandRequest,
    ): DeliveryTaskResponse {
        val task = findOrThrow(id)
        val person = SecurityContextHolder.getContext().authentication?.name ?: "unknown"
        AuditNote.set("${task.issueKey}: QA hand-over filled in by hand")
        return jiraHandoverService.writeByHand(id, request.qaNotes, request.migrationConfig, person).toResponse()
    }

    /** What an approval does after its move, outside any transaction; each slow step writes its own changes and none saves [move]'s copy. */
    private fun afterTheMove(
        move: PhaseMove,
        leftReviewByHand: Boolean,
        autoStart: Boolean,
        announceDone: Boolean,
        relayed: RelayedQaApproval? = null,
        approvedBy: String? = null,
    ) {
        val moved = move.task
        val id = moved.id!!
        // Leaving REVIEW by hand moves the Jira issue with the operator's decision, not the approval counts. The PRs stay watched (QaDeployService stops the
        // watch when QA starts, PrReviewMonitorService drops merged or closed targets).
        if (leftReviewByHand) {
            movingJira(moved, "Jira transition on manual review approval") { deliveryLifecycleService.onReviewApprovedByOperator(moved) }
        }
        if (move.to == DeliveryPhase.REVIEW) handOffToReview(moved)
        if (move.to == DeliveryPhase.DONE) needsHumanFlagsService?.clearByCruise(moved, "the task is done")

        notifierService?.notify(
            NotificationEvent(
                EventType.PHASE_APPROVED,
                moved,
                mapOf(
                    "phase" to phaseTitle(move.from),
                    "nextPhase" to phaseTitle(move.to),
                    "approver" to (approvedBy ?: relayed?.credit ?: JiraHandoverService.AUTOPILOT),
                ),
                approver = approvedBy,
                phase = move.from,
            ),
        )
        if (move.to == DeliveryPhase.DONE) {
            if (announceDone) {
                movingJira(moved, "onTaskDone") {
                    if (relayed ==
                        null
                    ) {
                        deliveryLifecycleService.onTaskDone(moved)
                    } else {
                        deliveryLifecycleService.onTaskDone(moved, approvedBy = relayed.credit)
                    }
                }
            } else {
                logger.info { "${moved.issueKey} is DONE because Jira already says so — nothing to move or announce on the issue" }
            }
            // After its last message: a done task's Slack channel is archived.
            taskSlackChannelsService?.archive(moved)
            releaseTaskWorkspaces(moved)
        }

        if (autoStart && move.to != DeliveryPhase.DONE && !move.to.isQaPhase && !move.reviewByAgent) {
            try {
                startPhaseAsMovedTo(id, move.status)
            } catch (e: Exception) {
                logger.warn { "Auto-start for ${moved.issueKey} phase ${move.to} failed: ${e.message}" }
                taskLog.append(id, "\n--- ${move.to} was not started: ${e.message ?: e.javaClass.simpleName} ---\n")
            }
        }
        // QA phases run no agent session, so auto-start asks the QA app to deploy (PREPARATION's business). It records its outcome and never throws; a
        // refusal leaves the task for a human. Only for a task still where the move left it.
        if (autoStart && move.to == DeliveryPhase.PREPARATION) {
            val now = repository.findById(id).orElse(null)
            if (now != null && now.phase == move.to && now.phaseStatus == move.status) {
                qaDeployService.autoDeployForAutopilot(now)
            } else {
                logger.info { "${moved.issueKey}: no QA deploy — the task changed after the approval moved it to ${move.to}" }
            }
        }
        // A person's Approve of a configured phase also approves the PRs on GitHub as them, last so slow GitHub never delays Jira, the hand-off or the QA
        // deploy. The `@Async` call logs its outcome and never throws; it is guarded here too.
        if (approvedBy != null) {
            try {
                gitHubApproveOnApprovalService?.approve(moved, approvedBy, move.from)
            } catch (e: Exception) {
                logger.warn { "GitHub approvals of ${moved.issueKey} by $approvedBy failed: ${e.message}" }
            }
        }
    }

    /** Runs a Jira lifecycle move; its status or refusal reason is written onto the task as it is. Best-effort: [what] only reaches the server log. */
    private fun movingJira(
        task: DeliveryTask,
        what: String,
        move: () -> Unit,
    ) {
        val owned = JIRA_MOVE.capture(task)
        try {
            move()
        } catch (e: Exception) {
            logger.warn { "$what failed for ${task.issueKey}: ${e.message}" }
        }
        if (owned.anyChangeIn(task)) taskWriter.update(task.id!!) { fresh -> owned.applyChanges(task, fresh) }
    }

    /**
     * Asks the reviewers and tells Jira the work is ready, on the way into REVIEW; never fatal, the phase has moved.
     *
     * Called once the move is written, outside any transaction and before the autostart: several network round trips that write what they changed themselves,
     * which would otherwise hold the task's row lock inside [advancePhase].
     *
     * Do not defer it to `afterCommit`: a repository save from a transaction-synchronization callback is silently lost, so
     * [DeliveryRepoTarget.reviewersRequested] never persists and every later pass re-requests review (`ReviewHandoffAfterCommitTest`).
     *
     * Recovery: [DeliveryRepoTarget.reviewersRequested] stays unset and [ReviewHandoffService] is idempotent on it; [PrReviewMonitorService]'s catch-up pass
     * retries for tasks with a live review monitor on a PR.
     */
    private fun handOffToReview(task: DeliveryTask) {
        try {
            reviewHandoffService.onReviewEntered(task)
        } catch (e: Exception) {
            logger.warn { "Review handoff failed for ${task.issueKey}: ${e.message}" }
        }
        // What the pull requests change as Implement is approved is what their growth is measured from.
        runCatching { prGrowthGuard?.takeBaselines(task) }.onFailure { logger.warn { "${task.issueKey}: no pull request baseline: ${it.message}" } }
    }

    fun startPhase(id: UUID): DeliveryTaskResponse {
        noteAction(id, "started")
        return runPhase(id, guidance = null, runPreStartHooks = true, scope = RunScope.Clear)
    }

    /** [startPhase] for Approve & Run Next: only while the task is still in [status]; a Stop pressed after the move stands. */
    private fun startPhaseAsMovedTo(
        id: UUID,
        status: PhaseStatus,
    ): DeliveryTaskResponse {
        noteAction(id, "started")
        return runPhase(id, guidance = null, runPreStartHooks = true, scope = RunScope.Clear, expectedStatus = status)
    }

    /**
     * Starts the current phase with [context], a chat brief (Chat Approve). No WAITING_APPROVAL precondition. A brief is a fresh start, not a rework: it owns
     * every repository and is passed as [PhaseGuidance.Kind.BRIEF], so it is not called a change request.
     */
    fun startPhaseWithContext(
        id: UUID,
        context: String,
    ): DeliveryTaskResponse = runPhase(id, guidance = PhaseGuidance.brief(context), runPreStartHooks = true, scope = RunScope.Clear)

    /**
     * Relaunches the CURRENT phase from PENDING with optional operator guidance (full rework, [FullReworkService]). Pre-start hooks run. The repo scope and
     * the "FULL REWORK from …" marker survive, or a scoped rework would tear down one repository and relaunch all.
     */
    internal fun relaunchAfterFullRework(
        id: UUID,
        feedback: String?,
    ): DeliveryTaskResponse = runPhase(id, guidance = PhaseGuidance.changes(feedback), runPreStartHooks = true, scope = RunScope.Keep)

    /**
     * A person's Retry & continue ([continuePhase]). A RUNNING phase it finds no free session slot for is failed here with the
     * reason ([failRefusedRetry]), or the idle watchdog would restart it twenty minutes later. The watchdog and the startup pass
     * continue a phase through [continuePhase] itself, and fail it on such a refusal with a reason of their own.
     */
    fun retryAndContinue(id: UUID): DeliveryTaskResponse {
        val task = findOrThrow(id)
        return try {
            continuePhase(id)
        } catch (e: NoFreeSessionSlot) {
            if (task.phaseStatus == PhaseStatus.RUNNING) failRefusedRetry(task, e)
            throw e
        }
    }

    /**
     * Re-runs the current phase in "continue" mode for a hung (RUNNING) or FAILED phase: aborts any lingering session, keeps log, repo target and on-disk
     * work, prompts the agent to resume; pre-start hooks are skipped. A FAILED phase whose last start never reached its session re-sends the start it kept
     * ([DeliveryTask.startRequest]). A local session is accepted and prepared afterwards ([acceptLocalStart]); a start already being prepared refuses it.
     * One refused for want of a session slot ([NoFreeSessionSlot]) writes nothing: whoever asked answers it — a person's Retry & continue
     * ([retryAndContinue]), the idle watchdog, the startup pass.
     */
    fun continuePhase(id: UUID): DeliveryTaskResponse {
        val task = findOrThrow(id)
        AuditNote.set("${task.issueKey}: resumed ${task.phase}")
        task.claimFromRequest()
        if (task.phase == DeliveryPhase.DONE) {
            throw IllegalStateException("Task is already done")
        }
        if (task.phase.isQaPhase) {
            throw IllegalStateException("The QA phases are human-driven — nothing to continue")
        }
        if (task.repoTargets.isEmpty()) {
            throw IllegalStateException("Task has no repo targets — cannot run a Claude session")
        }
        val uninitialized = task.repoTargets.filterNot { File("$reposBasePath/${it.repo}/.git").exists() }.map { it.repo }
        if (uninitialized.isNotEmpty()) {
            throw IllegalStateException(
                "Repositor${if (uninitialized.size == 1) "y" else "ies"} not initialized: " +
                    "${uninitialized.joinToString(", ")}. Run 'Initialize repositories' in Settings first.",
            )
        }
        val reviewRounds = task.phase == DeliveryPhase.REVIEW && reviewByAgent(task)
        val continueExecutor = phaseExecutorPolicyService.resolve(task, task.phase)
        if (!reviewRounds && !continueExecutor.external) {
            val neverLaunched =
                StartRequest.decode(task.startRequest)?.takeIf { task.phaseStatus == PhaseStatus.FAILED && it.phase == task.phase }
            val request =
                neverLaunched ?: StartRequest(
                    phase = task.phase,
                    guidance = null,
                    skillsOn = task.runsWithSkills(task.phase),
                    runPreStartHooks = false,
                    continueMode = true,
                    clearsDiscardedAttempts = false,
                )
            // The hung session is killed once the start holds the task's place and a slot, and aborted so none of its own ending runs: a killed session
            // reports FAILED and stops the phase clock whenever its reader wakes, possibly after the new session runs.
            val killHungSession: () -> Unit = { if (agentSessionManager.isSessionActive(id)) agentSessionManager.abortSession(id) }
            return acceptLocalStart(task, request, beforeWrites = killHungSession) { fresh ->
                if (fresh.phase != task.phase) return@acceptLocalStart "${fresh.issueKey} moved on to ${fresh.phase} meanwhile"
                fresh.claimFromRequest()
                leaveTheQueue(fresh)
                val line =
                    if (neverLaunched !=
                        null
                    ) {
                        "RETRY & CONTINUE: the start that never reached its session, sent again"
                    } else {
                        "RETRY & CONTINUE"
                    }
                taskLog.append(fresh, "\n--- $line ---\n")
                null
            }.toResponse()
        }
        // Handing the work outside while a local start of it is being prepared would run it twice.
        if (phaseStarts.isPreparing(id)) throw StartAlreadyBeingPrepared(task.issueKey)
        // Refused before anything is written, as a local start is (acceptLocalStart).
        PrimaryRepo.require(deliverySettingsResolver)
        BaseBranch.require(deliverySettingsResolver)
        // A lingering session of a phase that went outside is killed the same way before the work goes out again.
        if (agentSessionManager.isSessionActive(id)) {
            agentSessionManager.abortSession(id)
        }
        val persisted =
            taskWriter.update(id) { fresh ->
                fresh.claimFromRequest()
                leaveTheQueue(fresh)
                // What a local start kept is not this run's: the work goes outside.
                fresh.startRequest = null
                taskLog.append(fresh, "\n--- RETRY & CONTINUE ---\n")
                fresh
            } ?: throw NotFoundException("Delivery task not found: $id")
        // An agent-run REVIEW has no session to continue: what failed there were rounds of fixes, and those go again.
        if (reviewRounds) {
            val rounds = externalAgentDispatchService.retryFailedRounds(persisted)
            if (rounds.isEmpty()) throw IllegalStateException("Nothing to retry on ${persisted.issueKey}: no review round failed")
            return markRunning(id, "\n--- review rounds sent again: ${rounds.joinToString(", ") { it.repo.orEmpty() }} ---\n").toResponse()
        }
        // An external phase continues as a fresh dispatch of the same work order: the remote machine owns its own session state, so "retry & continue" means
        // abandon what is queued/claimed and queue it anew.
        val primaryRepo = PrimaryRepo.require(deliverySettingsResolver)
        dispatchOrExplain(persisted) { externalAgentDispatchService.retryPhase(persisted, primaryRepo, continueExecutor) }
        return markRunning(id, "\n--- waiting for the external agent ---\n").toResponse()
    }

    /** RUNNING with [line] in the log, on the task as it is now: the handoff (a push of the branches) takes seconds, so the earlier copy is not written. */
    private fun markRunning(
        id: UUID,
        line: String,
    ): DeliveryTask =
        taskWriter.update(id) { fresh ->
            fresh.phaseStatus = PhaseStatus.RUNNING
            taskLog.append(fresh, line)
            fresh
        } ?: throw NotFoundException("Delivery task not found: $id")

    /** A slot-refused Retry & continue on a RUNNING phase: FAILED here with the reason, or the idle watchdog restarts it twenty minutes later. */
    private fun failRefusedRetry(
        task: DeliveryTask,
        refusal: NoFreeSessionSlot,
    ) {
        val id = task.id!!
        val failed =
            taskWriter.update(id) { fresh ->
                val nothingBehind =
                    fresh.phase == task.phase &&
                        fresh.phaseStatus == PhaseStatus.RUNNING &&
                        !agentSessionManager.isSessionActive(id) &&
                        phaseStarts.startOf(id) == null
                if (nothingBehind) fresh.phaseStatus = PhaseStatus.FAILED
                nothingBehind
            } == true
        if (failed) taskLog.append(id, "\n--- Retry & continue was refused: ${refusal.message} ---\n")
    }

    @Transactional
    fun setAutopilot(
        id: UUID,
        enabled: Boolean,
    ): DeliveryTaskResponse {
        val task =
            taskWriter.update(id) { task ->
                AuditNote.set("${task.issueKey}: autopilot ${if (enabled) "on" else "off"}")
                task.autopilot = enabled
                task
            } ?: throw NotFoundException("Delivery task not found: $id")
        logger.info { "Set autopilot=$enabled for ${task.issueKey}" }
        return task.toResponse()
    }

    /**
     * Turns [phase]'s skills of task [id] on or off ([enabled]), and makes the skills of the project's offer it turns off
     * [skipped] — none: the project's choice. Refused, saying why, while the phase cannot change ([TaskSkillChoice.refusal]),
     * and for a skill the project does not offer the phase ([TaskSkillChoice.checked]).
     */
    @Transactional
    fun setPhaseSkills(
        id: UUID,
        phase: DeliveryPhase,
        enabled: Boolean?,
        skipped: List<UUID>?,
    ): DeliveryTaskResponse {
        require(
            enabled != null || skipped != null,
        ) { "Say whether the phase runs with skills (enabled), which skills it turns off (skipped), or both" }
        val task =
            taskWriter.update(id) { task ->
                TaskSkillChoice.refusal(task, phase)?.let { throw IllegalStateException(it) }
                val skips = skipped?.let { TaskSkillChoice.checked(phase, it, mappedSkills?.forPhase(phase).orEmpty()) }
                enabled?.let { task.setPhaseSkills(phase, it) }
                skips?.let { task.skippedSkills = SkippedSkills.with(task.skippedSkills, phase, it) }
                task
            } ?: throw NotFoundException("Delivery task not found: $id")
        logger.info { "Set the skills of ${task.issueKey} phase $phase (now on in: ${task.skillPhases}; turned off: ${task.skippedSkills})" }
        return task.toResponse()
    }

    /** Candidate repositories for the repo picker — the configured target-repos. */
    fun availableRepos(): List<String> = RepoNames.configured(deliverySettingsResolver)

    /**
     * Replaces the task's repo targets (fills an empty list or corrects a wrong one). A repo that drops out is torn down: PR closed, branch deleted,
     * worktrees released. Not allowed while a phase runs or once DONE.
     *
     * Not `@Transactional` on purpose: `reviewMonitorActive = false` must be committed and visible to the review monitor before the teardown closes PRs.
     */
    fun setRepoTargets(
        id: UUID,
        repos: List<String>,
    ): DeliveryTaskResponse {
        val task = findOrThrow(id)
        AuditNote.set("${task.issueKey}: repositories ${repos.joinToString(", ").ifBlank { "(none)" }}")
        if (task.phaseStatus == PhaseStatus.RUNNING) {
            throw IllegalStateException("Cannot change repos while a phase is running")
        }
        if (task.phase == DeliveryPhase.DONE) {
            throw IllegalStateException("Task is already done — its repositories can no longer be changed")
        }
        val wanted = repos.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        require(wanted.isNotEmpty()) { "At least one repository must be selected" }
        val existing = task.repoTargets.map { it.repo }.toSet()
        // Only NEW repos are validated: a task keeps working after its repo leaves delivery.target-repos.
        val unknown = wanted.filterNot { it in existing || it in availableRepos() }
        require(unknown.isEmpty()) {
            "Unknown repositor${if (unknown.size == 1) "y" else "ies"}: ${unknown.joinToString(", ")}"
        }

        val primaryRepo = PrimaryRepo.orderOf(deliverySettingsResolver)
        // The current target is remembered by NAME; a bare index would point at another repo once the list shifts.
        val currentRepo = task.currentTarget(primaryRepo)?.repo
        val removed = task.repoTargets.filter { it.repo !in wanted }
        val warnings = mutableListOf<String>()

        if (removed.isNotEmpty()) {
            // Written BEFORE the teardown so the review monitor can't touch a PR that is being closed under it.
            taskWriter.update(id) { fresh -> fresh.repoTargets.filter { it.repo !in wanted }.forEach { it.reviewMonitorActive = false } }
            taskGitHubIdentityService.onBehalfOfOwner(task) {
                removed.forEach { target ->
                    warnings += repoTargetTeardownService.teardown(target.repo, target.branch, target.prUrl, target.branchCreated)
                }
            }
        }

        val branch = branchName(task.issueKey, task.summary)
        // Onto the task as it is now: the teardown took seconds on GitHub and a copy saved after it would undo concurrent changes.
        val (saved, gone) =
            taskWriter.update(id) { fresh ->
                val present = fresh.repoTargets.map { it.repo }.toSet()
                val leaving = fresh.repoTargets.filter { it.repo !in wanted }
                wanted.filterNot { it in present }.forEach { repo ->
                    fresh.repoTargets.add(DeliveryRepoTarget(taskId = fresh.id!!, repo = repo, branch = branch))
                }
                fresh.repoTargets.removeAll(leaving)
                // A repo that left the task leaves the rework scope too: a stale name would match nothing in scopedTargets and widen the run to every repo.
                // The index is restored against the same (scoped) list currentTarget() read it from.
                fresh.reworkRepos = reposCsvToNames(fresh.reworkRepos)?.filter { it in wanted }?.ifEmpty { null }?.joinToString(",")
                fresh.currentRepoIndex =
                    currentRepo
                        ?.let { name -> fresh.scopedTargets(primaryRepo).indexOfFirst { it.repo == name } }
                        ?.takeIf { it >= 0 } ?: 0
                if (warnings.isNotEmpty()) {
                    taskLog.append(fresh, "\n--- REPOSITORIES CHANGED ---\n${warnings.joinToString("\n")}\n")
                }
                fresh to leaving
            } ?: throw NotFoundException("Delivery task not found: $id")
        // The rows must leave the managed EAGER collection before they are deleted — deleting one that is still referenced throws "No row with the given
        // identifier" on flush.
        if (gone.isNotEmpty()) repoTargetRepository.deleteAll(gone)
        logger.info {
            "Set repo targets for ${task.issueKey} → ${saved.repoTargets.map { it.repo }}" +
                if (gone.isEmpty()) "" else " (removed ${gone.map { it.repo }}, ${warnings.size} warning(s))"
        }
        return saved.toResponse()
    }

    /**
     * Replaces the task's enabled phase set; canonical order is enforced and one phase must remain. Dropping the current unstarted phase moves the task
     * forward; putting an earlier one back before anything has run moves it back. Not allowed while running.
     */
    @Transactional
    fun updatePhases(
        id: UUID,
        phaseNames: List<String>,
    ): DeliveryTaskResponse {
        val task =
            taskWriter.update(id) { task ->
                replacePhases(task, phaseNames)
                task
            } ?: throw NotFoundException("Delivery task not found: $id")
        logger.info { "Updated phases for ${task.issueKey} → ${task.phases} (current ${task.phase})" }
        return task.toResponse()
    }

    /** [updatePhases]'s rules, on [task] as it is now. */
    private fun replacePhases(
        task: DeliveryTask,
        phaseNames: List<String>,
    ) {
        AuditNote.set("${task.issueKey}: phases ${phaseNames.joinToString(", ")}")
        if (task.phaseStatus == PhaseStatus.RUNNING) {
            throw IllegalStateException("Cannot change phases while a phase is running")
        }
        if (task.phase == DeliveryPhase.DONE) {
            throw IllegalStateException("Task is already done")
        }
        val selected =
            phaseNames
                .mapNotNull { runCatching { DeliveryPhase.valueOf(it.trim().uppercase()) }.getOrNull() }
                .filterNot { it == DeliveryPhase.DONE }
                // An organization without QA has no QA phase on any task: one asked for is left out.
                .filterNot { it.isQaPhase && qa?.enabled() == false }
                .toSet()
        val ordered = DeliveryPhase.entries.filter { it != DeliveryPhase.DONE && it in selected }
        require(ordered.isNotEmpty()) { "At least one phase must remain enabled" }

        // Only the future is editable: a phase that has run left documents, commits and a Jira trail, and striking it off would make the phase bar lie.
        // Started is read from the timings (sessions stamp it; QA gets it from Start QA).
        val started =
            task.phaseTimings
                .filter { it.startedAt != null }
                .map { it.phase }
                .toSet()
        val removedStarted = started.filter { it != DeliveryPhase.DONE && it !in ordered }
        if (removedStarted.isNotEmpty()) {
            throw IllegalStateException(
                "Cannot skip ${removedStarted.joinToString(", ") { it.name }} — " +
                    "${if (removedStarted.size == 1) "it has" else "they have"} already run",
            )
        }
        val currentIdx = DeliveryPhase.entries.indexOf(task.phase)
        val enabledBefore = task.phasesList().toSet()
        val addedBehind = ordered.filter { it !in enabledBefore && DeliveryPhase.entries.indexOf(it) < currentIdx }
        // A phase before the current one is still ahead while nothing from it up to the current phase has run (e.g. an issue type that starts a bug at Plan);
        // putting it back moves the task back. Once anything there has run, going back is a Full rework.
        val goBackTo =
            addedBehind.firstOrNull()?.takeIf { earliest ->
                val from = DeliveryPhase.entries.indexOf(earliest)
                task.phaseStatus == PhaseStatus.PENDING && started.none { DeliveryPhase.entries.indexOf(it) in from..currentIdx }
            }
        if (addedBehind.isNotEmpty() && goBackTo == null) {
            throw IllegalStateException(
                "Cannot enable ${addedBehind.joinToString(", ") { it.name }} — the task is already past " +
                    "${if (addedBehind.size == 1) "it" else "them"} and would never run ${if (addedBehind.size == 1) "it" else "them"}",
            )
        }

        // Removing the phase the task sits on is allowed only while unstarted, and moves the task FORWARD to the next enabled phase; jumping to
        // `ordered.first()` would send a task in Review back to Research with its log wiped.
        val nextAfterRemoval =
            if (goBackTo != null || task.phase in ordered) {
                null
            } else {
                ordered.firstOrNull { DeliveryPhase.entries.indexOf(it) > currentIdx }
                    ?: throw IllegalStateException(
                        "Skipping ${task.phase} would leave nothing for this task to run — approve it instead",
                    )
            }

        task.phases = ordered.joinToString(",") { it.name }
        val newCurrent = goBackTo ?: nextAfterRemoval
        if (newCurrent != null) {
            val left = task.phase
            task.phase = newCurrent
            task.phaseStatus = PhaseStatus.PENDING
            task.currentRepoIndex = 0
            taskLog.replace(task, null, LogArchiveReason.PHASES_CHANGED, phase = left)
        }
    }

    /** Lifecycle hooks a phase start runs for the external path (the local path runs them in [startSessionForCurrentTarget]). Best-effort. */
    private fun runPhaseStartHooks(
        task: DeliveryTask,
        primaryRepo: String,
    ) {
        val target = task.scopedTargets(primaryRepo).firstOrNull() ?: return
        runStartHooks(task, target)
    }

    /**
     * Hands the phase to an external agent and makes a failure visible on the card: an IMPLEMENT handoff is a git push, and a failed push queues nothing,
     * which a queue, autopilot or watchdog start would otherwise leave silent. An analysis handoff pushes nothing.
     */
    private fun dispatchOrExplain(
        task: DeliveryTask,
        dispatch: () -> PhaseExecution,
    ) {
        try {
            // Two families, one seam: an analysis phase hands over a document to write (no branch yet at RESEARCH); IMPLEMENT hands over branches.
            dispatch()
        } catch (e: Exception) {
            taskWriter.update(task.id!!) { fresh ->
                taskLog.append(
                    fresh,
                    "\n--- HANDOFF TO THE EXTERNAL AGENT FAILED ---\n" +
                        "Nothing was queued, so no agent will pick this up.\n" +
                        "${e.message}\n---\n",
                )
                fresh.phaseStatus = PhaseStatus.FAILED
            }
            throw e
        }
    }

    /**
     * Assigns who runs which phase: `{"IMPLEMENT": "external"}` for any registered agent, `"external:name"` for one, `"local"` to keep it here whatever the
     * global setting says; an omitted phase follows the setting. The call of its owner, a manager, the project's Project Manager
     * or its Lead ([TaskOwnership.requireMayChooseExecutors]).
     *
     * Refused while the phase runs, since the executor is chosen at start. The policy validates the rest (unknown, disabled or not-enabled agent, a phase
     * that cannot go external).
     */
    @Transactional
    fun updatePhaseExecutors(
        id: UUID,
        executors: Map<String, String>,
    ): DeliveryTaskResponse {
        val task =
            taskWriter.update(id) { task ->
                assignExecutors(task, executors)
                task
            } ?: throw NotFoundException("Delivery task not found: $id")
        logger.info { "Phase executors for ${task.issueKey} → ${task.phaseExecutors ?: "the global settings"}" }
        return task.toResponse()
    }

    /** [updatePhaseExecutors]'s rules, on [task] as it is now. */
    private fun assignExecutors(
        task: DeliveryTask,
        executors: Map<String, String>,
    ) {
        TaskOwnership.requireMayChooseExecutors(task)
        val parsed =
            executors.entries
                .mapNotNull { (phaseName, value) ->
                    val phase = runCatching { DeliveryPhase.valueOf(phaseName.trim().uppercase()) }.getOrNull()
                    if (phase == null || value.isBlank()) null else phase to value
                }.toMap()
        if (task.phaseStatus == PhaseStatus.RUNNING && task.phase in parsed.keys + task.phaseExecutorsMap().keys) {
            throw IllegalStateException("Cannot change the executor of ${task.phase} while it is running")
        }
        AuditNote.set(
            "${task.issueKey}: executors ${parsed.entries.joinToString(", ") { "${it.key}=${it.value}" }.ifEmpty { "all by the global settings" }}",
        )
        task.phaseExecutors = phaseExecutorPolicyService.validate(parsed)
    }

    /**
     * Re-runs the current phase with feedback appended to the base prompt, without pre-start hooks. Valid once Claude has stopped: WAITING_APPROVAL or FAILED
     * (a full rework throws away branch and PR). [repos] narrows the run; null/empty or the complete set means all.
     */
    fun requestChanges(
        id: UUID,
        feedback: String,
        repos: List<String>? = null,
    ): DeliveryTaskResponse {
        require(feedback.isNotBlank()) { "Feedback cannot be empty" }
        val task = findOrThrow(id)
        if (task.phaseStatus !in REWORKABLE_STATUSES) {
            throw IllegalStateException(
                "Can only request changes once Claude has stopped working (current status: ${task.phaseStatus})",
            )
        }
        // WAITING_APPROVAL is briefly true mid-chain on a multi-repo task (onTargetSessionFinished runs its wrap-up before forcing RUNNING for the next
        // target); a rework accepted then would rewrite scope and index under the walking callback. No session is alive then, since the ended one keeps the
        // slot, so the slot is what is asked ([AgentSessionManager.isBusy]). A live session in FAILED belongs to a run that already failed: Retry & continue
        // aborts it, and refusing would leave only a full rework. Aborted, not just killed, or its ending would report FAILED over the run started below.
        if (agentSessionManager.isBusy(id)) {
            if (task.phaseStatus != PhaseStatus.FAILED) refuseWhileBusy(task)
            agentSessionManager.abortSession(id)
        }
        val scope = resolveReworkScope(task, repos, PrimaryRepo.orderOf(deliverySettingsResolver))
        AuditNote.set(reworkAuditSummary("request changes", task, scope))
        // A person asking for changes has decided how the task goes on: whatever stopped it for them is settled.
        needsHumanFlagsService?.clearByCruise(findOrThrow(id), "a person asked for changes")
        return runPhase(id, guidance = PhaseGuidance(feedback, PhaseGuidance.Kind.CHANGES), runPreStartHooks = false, scope = RunScope.Set(scope))
    }

    /** Refuses Request Changes while something holds the session slot, and says what it is: a live session, a wrap-up, or a start being prepared. */
    private fun refuseWhileBusy(task: DeliveryTask): Nothing {
        val id = task.id!!
        val start = phaseStarts.startOf(id)
        when {
            agentSessionManager.isSessionActive(id) ->
                throw IllegalStateException("A session is still running for this task — wait for it to finish, or stop it first")
            start != null && start.cancellation != null -> throw CancelledStartWindingDown(task.issueKey)
            start != null -> throw StartAlreadyBeingPrepared(task.issueKey)
            else -> throw IllegalStateException("${task.phase} of ${task.issueKey} is finishing its session; try again in a few seconds.")
        }
    }

    /** A phase that starts leaves the auto-start queue however it was started, or the queue job would later start a PENDING phase nobody queued. */
    private fun leaveTheQueue(task: DeliveryTask) {
        task.queued = false
        task.queuedAt = null
    }

    /** What a run does to the repo scope; a parameter, not inferred from guidance, because startPhaseWithContext carries a brief yet is a fresh start. */
    private sealed interface RunScope {
        /** A fresh phase start owns the whole task again: the scope and the log both reset. */
        data object Clear : RunScope

        /** A full-rework relaunch keeps what the teardown just wrote — the scope and its log marker alike. */
        data object Keep : RunScope

        /** Request Changes: the operator's resolved choice, [csv] null meaning every repository. */
        data class Set(
            val csv: String?,
        ) : RunScope
    }

    private fun runPhase(
        id: UUID,
        guidance: PhaseGuidance?,
        runPreStartHooks: Boolean,
        scope: RunScope,
        expectedStatus: PhaseStatus? = null,
    ): DeliveryTaskResponse {
        val task = findOrThrow(id)
        // A start that is only wanted from one status — Approve & Run Next — is refused from any other, before anything.
        val notAsExpected: (DeliveryTask) -> String? = { t ->
            expectedStatus?.takeIf { t.phaseStatus != it }?.let { "${t.issueKey} is ${t.phaseStatus} now, not $it" }
        }
        notAsExpected(task)?.let { throw IllegalStateException(it) }
        task.claimFromRequest()

        if (task.phaseStatus == PhaseStatus.RUNNING) {
            throw IllegalStateException("Phase is already running")
        }
        if (task.phase == DeliveryPhase.DONE) {
            throw IllegalStateException("Task is already done")
        }
        if (task.phase.isQaPhase) {
            throw IllegalStateException(
                "The QA phases are human-driven — approve to move on when this step is complete",
            )
        }
        if (task.repoTargets.isEmpty()) {
            throw IllegalStateException("Task has no repo targets — cannot run a Claude session")
        }
        // Refused before anything is written: a Start here would otherwise have wiped the log on its way to refusing.
        if (task.phase == DeliveryPhase.REVIEW && guidance == null && reviewByAgent(task)) {
            throw IllegalStateException(
                "REVIEW of ${task.issueKey} is run by the external agent that implemented it — review comments reach it " +
                    "on their own; use Request Changes to send it a request of your own",
            )
        }
        // A target repo that isn't cloned would make the session run in an empty dir (no git) → no branch, no push, no PR. Fail fast with a clear message
        // instead.
        val uninitialized = task.repoTargets.filterNot { File("$reposBasePath/${it.repo}/.git").exists() }.map { it.repo }
        if (uninitialized.isNotEmpty()) {
            throw IllegalStateException(
                "Repositor${if (uninitialized.size == 1) "y" else "ies"} not initialized: " +
                    "${uninitialized.joinToString(", ")}. Run 'Initialize repositories' in Settings first.",
            )
        }

        val skillsOn = task.runsWithSkills(task.phase)
        // Read here, on the request: the worker that prepares a local start has no security context.
        val author = SecurityContextHolder.getContext().authentication?.name

        val reviewRounds = task.phase == DeliveryPhase.REVIEW && guidance != null && reviewByAgent(task)
        val executor = phaseExecutorPolicyService.resolve(task, task.phase)
        if (!reviewRounds && !executor.external) {
            val request =
                StartRequest(
                    phase = task.phase,
                    guidance = guidance,
                    skillsOn = skillsOn,
                    runPreStartHooks = runPreStartHooks,
                    continueMode = false,
                    clearsDiscardedAttempts = task.phase == DeliveryPhase.IMPLEMENT,
                )
            return acceptLocalStart(task, request) { fresh ->
                // The guards above ran on the copy this request loaded; this is the task as it is now.
                if (fresh.phase != task.phase) return@acceptLocalStart "${fresh.issueKey} moved on to ${fresh.phase} meanwhile"
                if (fresh.phaseStatus == PhaseStatus.RUNNING) return@acceptLocalStart "Phase is already running"
                notAsExpected(fresh)?.let { return@acceptLocalStart it }
                fresh.claimFromRequest()
                openRun(fresh, guidance, scope, logSkills = false, author)
                null
            }.toResponse()
        }

        // Refused before anything is written, as a local start is (acceptLocalStart).
        PrimaryRepo.require(deliverySettingsResolver)
        BaseBranch.require(deliverySettingsResolver)
        // The guards above ran on the copy this request loaded; the run opens on the task as it is now.
        val persisted =
            taskWriter.update(id) { fresh ->
                if (fresh.phase != task.phase) throw IllegalStateException("${fresh.issueKey} moved on to ${fresh.phase} meanwhile")
                if (fresh.phaseStatus == PhaseStatus.RUNNING) throw IllegalStateException("Phase is already running")
                notAsExpected(fresh)?.let { throw IllegalStateException(it) }
                fresh.claimFromRequest()
                openRun(fresh, guidance, scope, logSkills = skillsOn, author)
                fresh
            } ?: throw NotFoundException("Delivery task not found: $id")

        if (reviewRounds) return queueReviewRequest(persisted, guidance!!, author)

        // External IMPLEMENT: no local session; push the prep branches and queue an execution the agent machine claims. Rework attempts follow the same
        // setting, hence the shared path.
        val primaryRepo = PrimaryRepo.require(deliverySettingsResolver)
        // The phase's start hooks belong to the phase, not to running it here: the first phase moves the Jira issue to In Progress and labels it, and must
        // run when RESEARCH goes outside.
        if (runPreStartHooks) runPhaseStartHooks(persisted, primaryRepo)
        dispatchOrExplain(persisted) {
            externalAgentDispatchService.requeuePhase(
                persisted,
                primaryRepo,
                ExternalAgentDispatchService.PhaseRequest(guidance, author, fullReworkRelaunch = scope == RunScope.Keep, assignment = executor),
            )
        }
        return markRunning(id, "\n--- waiting for the external agent ---\n").toResponse()
    }

    /**
     * What every run of a phase writes onto [task] before it starts, wherever it runs. Repositories and log are decided here, after the caller's guards, so a
     * rejected run leaves no scope behind: a fresh start owns the whole task, a rework relaunch keeps what its caller wrote, Request Changes writes the
     * operator's choice (null means every repository).
     *
     * The task's first start takes its settings snapshot here: asked in the accepting write and written after it commits in its own transaction, so a
     * rollback takes none and a failing snapshot never fails the start.
     */
    private fun openRun(
        task: DeliveryTask,
        guidance: PhaseGuidance?,
        scope: RunScope,
        // Whether the log says here what skills the phase runs with: an external run's does; a local session's says it as the
        // session starts, from the reading its prompt was written with (launchSession).
        logSkills: Boolean,
        author: String?,
    ) {
        taskSettingsSnapshotsService?.ensureAfterCommit(task, author)
        // Last run's credential problem is not this run's; it may be what the operator just fixed, and a stale token banner is worse than none.
        taskGitHubTroubleService.clear(task)
        task.currentRepoIndex = 0
        leaveTheQueue(task)
        // A start kept from an earlier run is not this one's; a local start keeps its own once accepted (markPreparing).
        task.startRequest = null
        when (scope) {
            RunScope.Clear -> {
                task.reworkRepos = null
                taskLog.replace(task, null, LogArchiveReason.PHASE_STARTED)
            }
            RunScope.Keep -> Unit
            is RunScope.Set -> task.reworkRepos = scope.csv
        }
        if (guidance == null) {
            if (logSkills) taskLog.append(task, "--- Skills on for ${task.phase}: ${skillsOf(task)} ---\n")
            return
        }
        val byAuthor = author?.let { " by $it" }.orEmpty()
        when (guidance.kind) {
            PhaseGuidance.Kind.CHANGES -> {
                val scopeNames = task.reworkReposList()
                // A person stepped in: a build still red after their changes gets its CI-fix sessions again.
                task.scopedTargets(PrimaryRepo.orderOf(deliverySettingsResolver)).forEach { it.ciFixAttempts = 0 }
                val marker =
                    scopeNames
                        ?.let { "REQUEST CHANGES (${it.joinToString(", ")})$byAuthor" }
                        ?: "REQUEST CHANGES"
                taskLog.append(task, "\n--- $marker ---\n${guidance.text}\n---\n")
                task.feedbackHistory.add(
                    DeliveryFeedback(
                        taskId = task.id!!,
                        phase = task.phase,
                        author = author,
                        comment = guidance.text,
                        repos = scopeNames?.joinToString(","),
                    ),
                )
            }
            // A brief belongs in the log (the run reads start to finish) but not in the feedback history, which records changes people asked for after seeing
            // output. The brief stays in the chat the task links to.
            PhaseGuidance.Kind.BRIEF ->
                taskLog.append(task, "\n--- CHAT BRIEF$byAuthor ---\n${guidance.text}\n---\n")
        }
    }

    /** How [acceptLocalStart]'s write went: the task as written, or why it could no longer be started. */
    private sealed interface Acceptance {
        data class Accepted(
            val task: DeliveryTask,
        ) : Acceptance

        data class Refused(
            val reason: String,
        ) : Acceptance
    }

    /**
     * Accepts a local start on the caller's thread and answers at once; the slow part runs on a [PhaseStartPool] thread ([prepareAndLaunch]). First the
     * task's place and a session slot ([PhaseStarts.begin]); a start already being prepared, or no free slot, is a 409 before anything is written.
     *
     * Then [beforeWrites], [writes] and [markPreparing] in one [DeliveryTaskWriter.update] under the start's lock ([writes] may answer why the task can no
     * longer start; a start cancelled meanwhile is a 409), then the hand-over, at once or after the caller's transaction commits. A failure before it gives
     * the place and slot back.
     */
    private fun acceptLocalStart(
        task: DeliveryTask,
        request: StartRequest,
        beforeWrites: () -> Unit = {},
        writes: (DeliveryTask) -> String?,
    ): DeliveryTask {
        val id = task.id!!
        try {
            localSessions?.checkAgent(claude = runsOnClaude(id, request.phase))
        } catch (refused: LocalSessionRefused) {
            // The engine the task keeps may be why: the refusal says which it keeps, and where to switch.
            throw agentSessionManager.keptEngineNote(id, request.phase.name)?.let { LocalSessionRefused("${refused.message} $it") } ?: refused
        }
        // Codex or Gemini by a subscription the organization may not use: refused as the gate refuses.
        if (localSessions != null) agentSessionManager.engineRefusal(id, request.phase.name)?.let { throw LocalSessionRefused(it) }
        // A phase runs its repositories in the primary one's order and keeps its documents there: no guess at it.
        PrimaryRepo.require(deliverySettingsResolver)
        // Nor at the branch its task branches start from and its pull requests go to.
        BaseBranch.require(deliverySettingsResolver)
        val start = phaseStarts.begin(id, task.issueKey)
        val acceptance =
            try {
                beforeWrites()
                // Under the start's lock, which every cancel takes: a Stop after the place was taken either finds this start cancelled and nothing is
                // written, or waits and then stops what it wrote.
                start.underLock {
                    start.cancellation?.let { reason ->
                        return@underLock Acceptance.Refused("The start of ${task.issueKey} was cancelled before it was accepted: $reason.")
                    }
                    taskWriter.update(id) { fresh ->
                        writes(fresh)?.let { reason -> return@update Acceptance.Refused(reason) }
                        markPreparing(fresh, start, request)
                        Acceptance.Accepted(fresh)
                    }
                }
            } catch (e: Exception) {
                phaseStarts.abandon(start)
                throw e
            }
        if (acceptance !is Acceptance.Accepted) {
            phaseStarts.abandon(start)
            if (acceptance is Acceptance.Refused) throw IllegalStateException(acceptance.reason)
            throw NotFoundException("Delivery task not found: $id")
        }
        phaseStarts.handOff(start, onRefused = { e -> failStart(start, request, notHandedToAWorker(e)) }) { prepareAndLaunch(start, request) }
        logger.info { "${task.issueKey}: ${request.phase} start accepted — preparing it" }
        return acceptance.task
    }

    /**
     * An accepted start, written: RUNNING, with [DeliveryTask.startRequestedAt] marking that the session is not there yet, [request] kept for Retry &
     * continue, the activity clock started, and a line naming the repositories being prepared.
     */
    private fun markPreparing(
        task: DeliveryTask,
        start: PhaseStart,
        request: StartRequest,
    ) {
        task.phaseStatus = PhaseStatus.RUNNING
        task.startRequestedAt = start.acceptedAt
        task.startRequest = request.encode()
        taskLog.touch(task, start.acceptedAt)
        val primaryRepo = PrimaryRepo.orderOf(deliverySettingsResolver)
        taskLog.append(task, "\n--- preparing: ${task.targetsSorted(primaryRepo).joinToString(", ") { it.repo }} ---\n")
    }

    /**
     * Why the queue may not start [task] now: the local-session gate or its engine's method refuses it, or the primary repository or base branch is not set.
     * Asked before the queue takes the task so the refusal never counts as a failed start; null when it may start.
     */
    fun localStartRefusal(task: DeliveryTask): String? {
        val policy = localSessions
        if (policy != null && runsHere(task)) {
            policy.agentRefusal(claude = runsOnClaude(task.id!!, task.phase))?.let { refusal ->
                return agentSessionManager.keptEngineNote(task.id!!, task.phase.name)?.let { "$refusal $it" } ?: refusal
            }
            agentSessionManager.engineRefusal(task.id!!, task.phase.name)?.let { return it }
        }
        // No phase starts without the primary repository or the base branch, wherever it would run: the queue holds the task and says so.
        return PrimaryRepo.NOT_SET.takeIf { PrimaryRepo.of(deliverySettingsResolver) == null }
            ?: BaseBranch.NOT_SET.takeIf { BaseBranch.of(deliverySettingsResolver) == null }
    }

    /**
     * Why a person may not queue [task]: a refusal waiting does not end (sessions do not run here, project archived, organization inactive). A missing or
     * paused Claude subscription, or an engine the organization may not use, is waited for and no refusal. Null for an external agent.
     */
    fun enqueueRefusal(task: DeliveryTask): String? {
        val policy = localSessions ?: return null
        if (!runsHere(task)) return null
        return policy.refusal(claude = false)
    }

    /** Whether the phase runs a session on this server ([PhaseExecutorPolicyService.resolve]) rather than going to an external agent, which takes no slot. */
    fun runsHere(task: DeliveryTask): Boolean = !phaseExecutorPolicyService.resolve(task, task.phase).external

    /**
     * What [task]'s phase runs with, its skills on, as its log says it: the skills its prompt lists ([ProjectMappedSkills.summaryFor]) — from
     * [skills], the reading the prompt was written with, when there is one — or why there are none: the phase's engine is not Claude's, which alone
     * takes skills.
     */
    private fun skillsOf(
        task: DeliveryTask,
        skills: RunSkills? = null,
    ): String {
        val engineId = task.id?.let { agentSessionManager.engineIdFor(it, task.phase.name) } ?: agentSessionManager.liveEngineIdFor(task.phase.name)
        if (engineId != ClaudeEngine.ID) return "its engine, $engineId, takes no skills"
        return mappedSkills?.summaryFor(task.phase, SkippedSkills.inPhase(task.skippedSkills, task.phase), skills) ?: ProjectMappedSkills.NONE_GIVEN
    }

    /** Whether a local session of task [taskId]'s [phase] runs the Claude CLI, per `delivery.models-by-phase` and the task's kept engine. */
    private fun runsOnClaude(
        taskId: UUID,
        phase: DeliveryPhase,
    ): Boolean = agentSessionManager.engineIdFor(taskId, phase.name) == ClaudeEngine.ID

    /** REVIEW here is the external agent's ([PhaseExecutorPolicyService.reviewReworkExecutor]): nothing runs locally and requests become rounds of fixes. */
    private fun reviewByAgent(task: DeliveryTask): Boolean =
        phaseExecutorPolicyService.reviewReworkExecutor(task, externalAgentDispatchService.lastExternalImplementer(task.id!!)).external

    /** Request Changes on an agent-run REVIEW: a round of fixes on each PR in scope, for the agent that owns it; no PR free to rework is an error. */
    private fun queueReviewRequest(
        task: DeliveryTask,
        guidance: PhaseGuidance,
        author: String?,
    ): DeliveryTaskResponse {
        val primaryRepo = PrimaryRepo.require(deliverySettingsResolver)
        val agent = phaseExecutorPolicyService.reviewReworkExecutor(task, externalAgentDispatchService.lastExternalImplementer(task.id!!)).agentName
        val rounds = externalAgentDispatchService.queueOperatorRounds(task, primaryRepo, guidance, author, agent)
        if (rounds.isEmpty()) {
            throw IllegalStateException("None of the repositories in scope has a pull request free to rework — nothing was sent")
        }
        return markRunning(task.id!!, "\n--- sent to the external agent as review rounds: ${rounds.joinToString(", ") { it.repo.orEmpty() }} ---\n")
            .toResponse()
    }

    /**
     * The slow part of a local start, on a [PhaseStartPool] thread after [acceptLocalStart] answered: the task loaded afresh, a discarded external attempt
     * removed from GitHub, the session prepared ([prepareSession]) and launched under the start's lock ([launchIfStillWanted]).
     *
     * Cancelled, or no longer RUNNING in its phase: nothing launches and the log says why. A failure leaves the phase FAILED and keeps the start's request
     * for Retry & continue. The marker goes only from a task still carrying it, so a late worker never overwrites a later start or the watchdog's verdict. At
     * shutdown it writes nothing; the startup reconciler reports the restart.
     */
    private fun prepareAndLaunch(
        start: PhaseStart,
        request: StartRequest,
    ) {
        try {
            // Deleted since it was accepted: there is nothing to launch into, and nothing to write on.
            val task = repository.findById(start.taskId).orElse(null) ?: return
            start.ensureWanted()
            if (request.clearsDiscardedAttempts) tearDownDiscardedAttempts(task)
            val session = prepareSession(task, request, start::ensureWanted)
            launchIfStillWanted(start, request, session)
        } catch (e: StartCancelled) {
            giveUpStart(start, request, e.reason)
        } catch (e: Exception) {
            if (interrupted(e) && phaseStarts.shuttingDown) {
                logger.warn { "${start.issueKey}: the start was interrupted by the shutdown — left for the startup reconciler" }
                return
            }
            failStart(start, request, e)
        }
    }

    /** Whether [e] is, or comes from, this thread being interrupted. */
    private fun interrupted(e: Exception): Boolean =
        Thread.currentThread().isInterrupted ||
            generateSequence<Throwable>(e) { it.cause }.take(MAX_CAUSES).any {
                it is InterruptedException || it is ClosedByInterruptException
            }

    /** Why a start the pool refused never reached a worker, for its task's log. */
    private fun notHandedToAWorker(e: Exception): IllegalStateException {
        val why = if (e is RejectedExecutionException) "the portal is shutting down" else e.message ?: e.javaClass.simpleName
        return IllegalStateException("the start could not be handed to a worker: $why", e)
    }

    /** What a check before the launch decides: go, or stop for a reason the log will give. */
    private sealed interface LaunchCheck {
        data object Go : LaunchCheck

        data class Stop(
            val reason: String,
        ) : LaunchCheck
    }

    /**
     * The launch, under the start's lock, which [PhaseStarts.cancel] also takes: a Stop lands before this check or after the session it then aborts exists.
     * The task must still be in the phase, RUNNING, with this start's marker; anything else is a decision or a later start and stands. The same check clears
     * the marker and forgets the kept request, so Retry & continue continues the session.
     */
    private fun launchIfStillWanted(
        start: PhaseStart,
        request: StartRequest,
        session: PreparedSession,
    ) = start.underLock {
        start.ensureWanted()
        val check =
            taskWriter.update(start.taskId) { fresh ->
                when {
                    fresh.phase != request.phase -> LaunchCheck.Stop("the task moved on to ${fresh.phase}")
                    fresh.phaseStatus != PhaseStatus.RUNNING -> LaunchCheck.Stop("the task is ${fresh.phaseStatus} now")
                    fresh.startRequestedAt != start.acceptedAt -> LaunchCheck.Stop("the task is no longer waiting for this start")
                    else ->
                        LaunchCheck.Go.also {
                            fresh.startRequestedAt = null
                            fresh.startRequest = null
                        }
                }
            } ?: return@underLock
        if (check is LaunchCheck.Stop) throw StartCancelled(check.reason)
        try {
            launchSession(session, request.guidance)
        } catch (e: Exception) {
            // The check above cleared this start's own marker, under the lock every cancel waits for: the task is still the start's, marker or not.
            failStart(start, request, e, clearedItsMarker = true)
            return@underLock
        }
        start.markLaunched()
    }

    /**
     * Whose [fresh] is, as far as the worker of [start] can tell: its own while it carries the start's marker, still the start's to report on (log only) once
     * a Stop or full rework cleared it, somebody else's once a later start or the idle watchdog took over. A late worker writes nothing onto a task that is
     * not its own.
     */
    private fun ownership(
        start: PhaseStart,
        fresh: DeliveryTask,
    ): StartOwnership =
        when {
            fresh.startRequestedAt == start.acceptedAt -> StartOwnership.OWN
            fresh.startRequestedAt == null && phaseStarts.holdsPlace(start) -> StartOwnership.DECIDED
            else -> StartOwnership.ELSEWHERE
        }

    private enum class StartOwnership { OWN, DECIDED, ELSEWHERE }

    /**
     * A start that will not launch (cancelled, or its task moved on): its marker goes and the log says why, if the task is still the start's ([ownership]). A
     * task still RUNNING in the start's phase with nothing on it has nobody else to end it (whoever cancelled backed out without writing), so the phase is
     * FAILED here; otherwise the idle watchdog restarts it twenty minutes later.
     */
    private fun giveUpStart(
        start: PhaseStart,
        request: StartRequest,
        reason: String,
    ) {
        val whose =
            taskWriter.update(start.taskId) { fresh ->
                val ofFresh = ownership(start, fresh)
                if (ofFresh == StartOwnership.OWN) {
                    fresh.startRequestedAt = null
                    val leftRunning = fresh.phase == request.phase && fresh.phaseStatus == PhaseStatus.RUNNING
                    if (leftRunning && !agentSessionManager.isSessionActive(start.taskId)) fresh.phaseStatus = PhaseStatus.FAILED
                }
                ofFresh
            } ?: return
        if (whose == StartOwnership.ELSEWHERE) {
            logger.info { "${start.issueKey}: a start given up on wound down — $reason; the task has moved on without it" }
            return
        }
        taskLog.append(start.taskId, "\n--- start abandoned: $reason ---\n")
        logger.info { "${start.issueKey}: start abandoned — $reason" }
    }

    /**
     * A start whose preparation or launch failed: the phase is FAILED unless somebody moved, stopped or restarted the task or a session runs after all; the
     * marker goes and the log says why, only on a task still the start's ([ownership]). The precedent for "RUNNING first, put back on failure" is
     * [MergeConflictService].
     */
    private fun failStart(
        start: PhaseStart,
        request: StartRequest,
        e: Exception,
        clearedItsMarker: Boolean = false,
    ) {
        val reason = e.message ?: e.javaClass.simpleName
        logger.warn(e) { "${start.issueKey}: the ${request.phase} start failed — $reason" }
        val whose =
            taskWriter.update(start.taskId) { fresh ->
                val ofFresh = if (clearedItsMarker && fresh.startRequestedAt == null) StartOwnership.OWN else ownership(start, fresh)
                if (ofFresh == StartOwnership.OWN) {
                    fresh.startRequestedAt = null
                    // The launch check forgot what the start carried, expecting its session to run; it does not.
                    if (clearedItsMarker) fresh.startRequest = request.encode()
                    val stillThisStart = fresh.phase == request.phase && fresh.phaseStatus == PhaseStatus.RUNNING
                    if (stillThisStart && !agentSessionManager.isSessionActive(start.taskId)) fresh.phaseStatus = PhaseStatus.FAILED
                }
                ofFresh
            } ?: return
        if (whose == StartOwnership.ELSEWHERE) return
        // What the start carried stays on the task (DeliveryTask.startRequest): Retry & continue sends it again.
        taskLog.append(start.taskId, "\n--- start failed: $reason; Retry & continue sends it again ---\n")
    }

    /**
     * A local IMPLEMENT after a start-over meant for an external agent: the discarded attempt's branch and PR are still on GitHub and a local session must
     * not build on them, so they are removed remotely right before the session (the fresh local branch stays).
     */
    private fun tearDownDiscardedAttempts(task: DeliveryTask) {
        val primaryRepo = PrimaryRepo.orderOf(deliverySettingsResolver)
        val discarded = task.scopedTargets(primaryRepo).filter { it.attemptDiscarded }
        if (discarded.isEmpty()) return
        val warnings = mutableListOf<String>()
        taskGitHubIdentityService.onBehalfOfOwner(task) {
            discarded.forEach { target -> warnings += repoTargetTeardownService.teardownRemote(target.repo, target.branch, target.prUrl) }
        }
        val repos = discarded.map { it.repo }.toSet()
        discarded.forEach(::forgetDiscardedAttempt)
        taskWriter.update(task.id!!) { fresh -> fresh.repoTargets.filter { it.repo in repos }.forEach(::forgetDiscardedAttempt) }
        taskLog.append(
            task,
            "\n--- the discarded external attempt was removed from GitHub (${discarded.joinToString(", ") { it.repo }}) ---\n" +
                warnings.joinToString("") { "$it\n" },
        )
    }

    private fun forgetDiscardedAttempt(target: DeliveryRepoTarget) {
        target.prUrl = null
        target.branchCreated = false
        target.attemptDiscarded = false
        target.forgetPrStatus()
    }

    /** A session ready to start: the task copy, repository, prompt, working directory and the two notes its log boundary carries. */
    private class PreparedSession(
        val task: DeliveryTask,
        val target: DeliveryRepoTarget,
        val prompt: String,
        val workingDir: String,
        val identityNote: String,
        val jiraNote: String,
        /** The snapshot of the task's sources the session reads, when it reads one. */
        val readDirs: List<String> = emptyList(),
        /** Which templates the prompt was rendered with, kept with the run. */
        val templates: Map<String, TemplateUse> = emptyMap(),
        /** The project's mapping as read for the session: its prompt's, its skill links' and its sandbox's. */
        val skills: RunSkills? = null,
        /** What the log says the phase runs with as the session starts, its skills on; empty when they are off. */
        val skillsNote: String = "",
    )

    /**
     * Everything a session on [task]'s current repository needs before it starts: Jira context, start hooks, prompt, worktrees, earlier phases' documents.
     * [checkpoint] runs between steps so a cancelled start stops there, never mid-git-command.
     */
    private fun prepareSession(
        task: DeliveryTask,
        request: StartRequest,
        checkpoint: () -> Unit,
    ): PreparedSession {
        val primaryRepo = PrimaryRepo.require(deliverySettingsResolver)
        val target =
            task.scopedTargets(primaryRepo).getOrNull(task.currentRepoIndex)
                ?: throw IllegalStateException(
                    "No target at index ${task.currentRepoIndex} for ${task.issueKey} (scope: ${task.reworkRepos ?: "all"})",
                )

        // The snapshot of the task's sources, when its phases read it (waited for if not yet there), and always the ticket body, mock-ups and a plain account
        // of what could not be read: the excerpt is read live at every start, so a later Jira reply is never missed.
        val sources = snapshotReadingService?.forPhase(task, checkpoint)
        val snapshot = sources?.snapshot
        val jiraContext = jiraPhaseContextReader.read(task)
        checkpoint()
        if (request.runPreStartHooks) runStartHooks(task, target)

        // The session boundary in the log states which GitHub identity the session got: its PRs and pushes carry it, and a fallback to the shared token is
        // otherwise invisible until a PR shows under an account nobody chose.
        val identity = taskGitHubIdentityService.identityNote(task)
        if (identity.fallbackToBot) logger.warn { "${task.issueKey}: ${identity.text}" }
        // What the phase got out of Jira is logged too, stated by the backend: the one account of it the agent cannot garble.
        val jiraNote =
            (sources?.let { "Sources — ${it.note}\n" } ?: "") +
                (
                    jiraContext
                        ?.sourceNotes
                        ?.takeIf { it.isNotEmpty() }
                        ?.joinToString("\n") { "Jira — $it" }
                        ?.plus("\n") ?: ""
                )

        // Read once: the prompt tells the agent whether to commit its document and the exclusion below decides whether git lets it; two reads straddling a
        // Settings change would contradict.
        val commitDocuments = storageTargets.git()
        val templates = templatesOf(task)
        // Read once: the prompt, the log line, the session's skill links and its sandbox are made from this one reading.
        val skills = mappedSkills?.forRun()
        val prompt =
            phasePrompt(
                task,
                target,
                jiraContext,
                snapshot,
                request.guidance,
                request.skillsOn,
                request.continueMode,
                commitDocuments,
                templates,
                skills,
            )
        val baseBranch = BaseBranch.require(deliverySettingsResolver)
        task.targetsSorted(primaryRepo).filter { it.repo != target.repo }.forEach { sibling ->
            checkpoint()
            try {
                workspaceManager.prepare(sibling.repo, sibling.branch, WorkspaceSpec.Branch(sibling.branch, baseBranch))
            } catch (e: Exception) {
                // Best-effort is for the sibling's own trouble; an interrupt is the worker's, and must reach it.
                if (interrupted(e)) {
                    Thread.currentThread().interrupt()
                    throw e
                }
                logger.warn { "workspace: sibling prepare failed for ${sibling.repo}: ${e.message}" }
            }
        }
        checkpoint()
        val sessionWorkingDir = workspaceManager.prepare(target.repo, target.branch, WorkspaceSpec.Branch(target.branch, baseBranch))

        // Documents of earlier phases do not arrive with the branch, yet prompts say "read docs/{key}/plan.md", so they are staged there; a staging failure
        // stops the phase, since an agent without its plan quietly does the wrong work. If the branch keeps no copy the directory is excluded FIRST, before
        // staging, or the agent's `git add -A` could sweep a staged document onto the branch; if it keeps one, an earlier exclusion is lifted, since git
        // would refuse every add of the phase's document.
        workspaceManager.excludeDocuments(target.repo, task.issueKey, excluded = !commitDocuments)
        // Not gated on a selected store: the portal's own copy holds what an external phase wrote before this one.
        phaseDocuments.stage(
            task.issueKey,
            target.repo,
            File(File(reposBasePath, sessionWorkingDir), "docs/${task.issueKey}"),
        )
        return PreparedSession(
            task,
            target,
            prompt,
            sessionWorkingDir,
            identity.text,
            jiraNote,
            listOfNotNull(snapshot?.dir?.toString()),
            templates.uses(PhasePromptBuilder.templateKeysOf(task.phase)),
            skills,
            if (request.skillsOn) "--- Skills on for ${task.phase}: ${skillsOf(task, skills)} ---\n" else "",
        )
    }

    /**
     * [task]'s phase prompt for [target] with every setting the phase reads: one place for a start and the Prompts page's preview ([previewPhasePrompt]).
     * Its skills, when on, are [skills]' — the project's mapping as read for the start.
     */
    private fun phasePrompt(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        jiraContext: JiraContext?,
        snapshot: PhaseSnapshot?,
        guidance: PhaseGuidance?,
        skillsOn: Boolean,
        continueMode: Boolean,
        commitDocuments: Boolean,
        templates: PromptTemplates,
        skills: RunSkills? = null,
    ): String {
        // A start has required it already (acceptLocalStart, prepareSession); a preview renders before it is set.
        val primaryRepo = PrimaryRepo.orderOf(deliverySettingsResolver)
        return PhasePromptBuilder
            .buildPrompt(
                task = task,
                target = target,
                jiraContext = jiraContext,
                guidance = guidance,
                skillsOn = skillsOn,
                phaseSkills =
                    if (skillsOn) {
                        TaskSkillChoice.kept(skills?.forPhase(task.phase).orEmpty(), SkippedSkills.inPhase(task.skippedSkills, task.phase))
                    } else {
                        emptyList()
                    },
                priorTargetWork = priorTargetsHandoff(task, target),
                approvalThreshold = deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2),
                primaryRepo = primaryRepo,
                prMaxFilesBackend = deliverySettingsResolver.getInt(DeliverySettingKeys.PR_MAX_FILES_BACKEND, 20),
                prMaxLinesBackend = deliverySettingsResolver.getInt(DeliverySettingKeys.PR_MAX_LINES_BACKEND, 1000),
                prMaxFilesFrontend = deliverySettingsResolver.getInt(DeliverySettingKeys.PR_MAX_FILES_FRONTEND, 50),
                tddRequired = deliverySettingsResolver.getBoolean(DeliverySettingKeys.TDD_REQUIRED, true),
                prTitleFormat =
                    deliverySettingsResolver.getString(
                        DeliverySettingKeys.PR_TITLE_FORMAT,
                        "{issueKey} [AI]: {description}",
                    ),
                // The engine the task keeps; a preview renders on a copy, no task of its own — the project's now, as for a task starting now.
                engineId =
                    EngineId.of(
                        task.id?.let { agentSessionManager.engineIdFor(it, task.phase.name) }
                            ?: agentSessionManager.liveEngineIdFor(task.phase.name),
                    ),
                continueMode = continueMode,
                commitDocuments = commitDocuments,
                runTests = deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true),
                snapshot = snapshot,
                templates = templates,
                closesIssues = gitHubIssuesOf(task),
            ).let { prompt ->
                when {
                    task.inJira -> prompt
                    task.inGitHub -> PhasePromptBuilder.forGitHubTask(prompt, gitHubRefOf(task) ?: "(unknown)")
                    else -> PhasePromptBuilder.forCruiseTask(prompt)
                }
            }
    }

    /**
     * The prompt [phase] of task [taskId] would start with now, rendered with [templates] (the Prompts page's preview). No [phase]: the phase that reads the
     * project's rules next ([codePhaseOf]). No hooks, worktree, snapshot wait or attachment download (the newest finished snapshot is read); a plain start,
     * on a copy that is never changed.
     */
    fun previewPhasePrompt(
        taskId: UUID,
        phase: DeliveryPhase?,
        templates: PromptTemplates,
    ): String {
        val stored = findOrThrow(taskId)
        return previewPhasePrompt(stored, phase ?: codePhaseOf(stored), templates)
    }

    private fun previewPhasePrompt(
        stored: DeliveryTask,
        phase: DeliveryPhase,
        templates: PromptTemplates,
    ): String {
        val primaryRepo = PrimaryRepo.orderOf(deliverySettingsResolver)
        val task =
            DeliveryTask(
                issueKey = stored.issueKey,
                summary = stored.summary,
                issueType = stored.issueType,
                phases = stored.phases,
                phase = phase,
                tracker = stored.tracker,
                description = stored.description,
            ).also { copy ->
                copy.reworkRepos = stored.reworkRepos
                copy.repoTargets =
                    stored.repoTargets
                        .map { t -> DeliveryRepoTarget(taskId = t.taskId, repo = t.repo, branch = t.branch).apply { prUrl = t.prUrl } }
                        .toMutableList()
            }
        val targets = task.scopedTargets(primaryRepo)
        val target =
            (if (phase == stored.phase) targets.getOrNull(stored.currentRepoIndex) else null)
                ?: targets.firstOrNull()
                ?: throw IllegalStateException("${stored.issueKey} has no repository to preview a prompt for")
        val jiraContext = if (PhasePromptBuilder.usesJiraContext(phase)) jiraPhaseContextReader.readForPreview(task) else null
        return phasePrompt(
            task,
            target,
            jiraContext,
            snapshotReadingService?.toRead(stored),
            guidance = null,
            skillsOn = false,
            continueMode = false,
            commitDocuments = storageTargets.git(),
            templates = templates,
        )
    }

    /** The phase of [task] that runs a code session now or next: its own, else the first such phase after it, else (QA or DONE) the last it had. */
    private fun codePhaseOf(task: DeliveryTask): DeliveryPhase {
        val coded = { phase: DeliveryPhase -> PhasePromptBuilder.templateKeysOf(phase).isNotEmpty() }
        if (coded(task.phase)) return task.phase
        val phases = task.phasesList()
        return phases.dropWhile { it != task.phase }.firstOrNull(coded) ?: phases.lastOrNull(coded) ?: DeliveryPhase.IMPLEMENT
    }

    /** The prompt templates [task] keeps ([PromptTemplateSource.forTask]) — the code's own in a test that gives none. */
    private fun templatesOf(task: DeliveryTask): PromptTemplates = promptTemplates?.forTask(task) ?: PromptTemplates.BUILT_IN

    /** The phase's start hooks on the prepared copy; what they changed ([PHASE_START_HOOKS]) is written onto the task as it is. Best-effort. */
    private fun runStartHooks(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
    ) {
        val owned = PHASE_START_HOOKS.capture(task)
        try {
            deliveryLifecycleService.onPhaseStart(task, target)
        } catch (e: Exception) {
            logger.warn { "Lifecycle onPhaseStart failed for ${task.issueKey} (${target.repo}): ${e.message}" }
        }
        if (owned.anyChangeIn(task)) taskWriter.update(task.id!!) { fresh -> owned.applyChanges(task, fresh) }
    }

    /** Writes the session boundary into the log (insight extraction slices from it), then starts the session in its reserved slot; throws if refused. */
    private fun launchSession(
        session: PreparedSession,
        guidance: PhaseGuidance?,
    ) {
        val task = session.task
        val target = session.target
        taskLog.append(
            task,
            "\n${sessionStartLine(target.repo, task.phase, Instant.now())}\n${session.identityNote}\n${session.jiraNote}${session.skillsNote}",
        )
        // The agent opens the PR itself (`gh pr create`) and pushes its own commits, so the token in its environment decides attribution. AgentSessionManager
        // reads it while starting the process on this thread, which is why the thread-local override reaches it.
        val started =
            taskGitHubIdentityService.onBehalfOfOwner(task) {
                phaseExecutor.startForTask(
                    ExecutionSpec(
                        kind = ExecutionKind.PHASE,
                        taskId = task.id!!,
                        issueKey = task.issueKey,
                        phaseKey = task.phase.name,
                        prompt = session.prompt,
                        workingDir = session.workingDir,
                        repo = target.repo,
                        branch = target.branch,
                        reserved = true,
                        readDirs = session.readDirs,
                        promptTemplates = session.templates,
                        skills = session.skills,
                    ),
                ) { taskId, _ ->
                    try {
                        onTargetSessionFinished(taskId, guidance)
                    } catch (e: Exception) {
                        logger.warn { "Lifecycle onTargetSessionFinished failed for $taskId: ${e.message}" }
                    }
                }
            }
        if (!started) {
            throw IllegalStateException(
                "Could not start Claude session — see the task log for the exact reason " +
                    "(Claude CLI missing, max concurrent sessions reached, or session already running)",
            )
        }
    }

    private fun onTargetSessionFinished(
        taskId: UUID,
        guidance: PhaseGuidance?,
    ) {
        val task = repository.findById(taskId).orElse(null) ?: return
        // A session callback runs on its own thread with no security context — the task's recorded operator is the only thing left to identify who this work
        // belongs to.
        taskGitHubIdentityService.onBehalfOfOwner(task) { onTargetSessionFinished(task, guidance) }
    }

    /**
     * The end of one repository's session: its wrap-up, then the next repository's session, a stop on a token problem, or the end of the phase.
     *
     * The wrap-up (docs push, PR, Jira comment and move) takes seconds and runs on [worked], the copy loaded when the session ended. What it decided is
     * applied to the task as it is in one [DeliveryTaskWriter.update]; [worked] is never saved, since that wrote every held field over concurrent changes and
     * inserted new insights once per save. The phase moves on only from where the session's end left it; anything else is a decision somebody took meanwhile
     * and stands.
     */
    private fun onTargetSessionFinished(
        worked: DeliveryTask,
        guidance: PhaseGuidance?,
    ) {
        val taskId = worked.id!!
        val primaryRepo = PrimaryRepo.orderOf(deliverySettingsResolver)
        val scope = worked.scopedTargets(primaryRepo)
        val target = scope.getOrNull(worked.currentRepoIndex) ?: return
        val sessionEnd = SessionEnd(worked.phase, worked.currentRepoIndex)
        val owned = SESSION_WRAP_UP.capture(worked)
        val troubleBefore = worked.githubTokenError
        val troubleAtBefore = worked.githubTokenErrorAt

        // Per-target post-completion (docs commit, PR detection, insights for this repo).
        try {
            deliveryLifecycleService.onTargetComplete(worked, target)
        } catch (e: Exception) {
            logger.warn { "onTargetComplete failed for ${worked.issueKey} (${target.repo}): ${e.message}" }
        }

        // A phase whose GitHub work the token refused stops here: the next repository would repeat the refusal and the autopilot would carry a task with no
        // PR into REVIEW. Only a refusal THIS session hit counts; recording one stamps its time, so the same words recorded again count too.
        val tokenProblem =
            worked.githubTokenError != null &&
                (worked.githubTokenError != troubleBefore || worked.githubTokenErrorAt != troubleAtBefore)
        val next = scope.getOrNull(worked.currentRepoIndex + 1)

        val outcome =
            taskWriter.update(taskId) { fresh ->
                owned.applyChanges(worked, fresh)
                addNewInsights(worked, fresh)
                val inPlace = sessionEnd.isWhere(fresh)
                when {
                    tokenProblem -> {
                        if (inPlace) fresh.phaseStatus = PhaseStatus.FAILED
                        AfterSession.StoppedOnToken
                    }
                    next == null -> AfterSession.PhaseDone(fresh, inPlace)
                    !inPlace -> AfterSession.NotHandedOver(fresh, next.repo)
                    else -> {
                        fresh.currentRepoIndex++
                        fresh.phaseStatus = PhaseStatus.RUNNING
                        AfterSession.NextRepository(fresh, next.repo)
                    }
                }
            } ?: return
        when (outcome) {
            AfterSession.StoppedOnToken ->
                logger.warn { "${worked.issueKey}: phase ${worked.phase} stopped on a GitHub token problem — not advancing" }
            is AfterSession.NotHandedOver -> {
                val now = outcome.task
                val why =
                    "the task changed while ${target.repo}'s session was being wrapped up " +
                        "(now ${now.phase}, ${now.phaseStatus}, repository ${now.currentRepoIndex + 1})"
                taskLog.append(taskId, "\n--- ${outcome.repo} was not started: $why ---\n")
                logger.info { "${worked.issueKey}: ${outcome.repo} not started — $why" }
            }
            is AfterSession.NextRepository -> startNextRepository(outcome.task, outcome.repo, guidance)
            is AfterSession.PhaseDone ->
                if (outcome.inPlace) {
                    // Research that named conflicts between the sources waits for a person: they are on the Jira issue.
                    val held =
                        outcome.task.phase == DeliveryPhase.RESEARCH && researchConflicts?.afterLocalResearch(outcome.task) == true
                    // An agent that wrote it cannot go on without a person stops the task: the autopilot then waits.
                    phaseStopLines?.afterLocalPhase(outcome.task)
                    if (!held) autopilotAfterLastSession(outcome.task)
                    phaseWaitingNotice?.announce(taskId, outcome.task.phase)
                } else if (outcome.task.autopilot) {
                    // An autopilot that silently does not advance looks like one that is broken.
                    val now = outcome.task
                    val why = "the task changed while ${target.repo}'s session was being wrapped up (now ${now.phase}, ${now.phaseStatus})"
                    taskLog.append(taskId, "\n--- the autopilot did not advance: $why ---\n")
                    logger.info { "${worked.issueKey}: autopilot did not advance — $why" }
                }
        }
    }

    /** Where the end of a repository's session left the task. */
    private data class SessionEnd(
        val phase: DeliveryPhase,
        val repoIndex: Int,
    ) {
        /** [task] is still there, waiting for approval as the session's end left it: nobody has moved, stopped or restarted it. */
        fun isWhere(task: DeliveryTask): Boolean =
            task.phase == phase && task.currentRepoIndex == repoIndex && task.phaseStatus == PhaseStatus.WAITING_APPROVAL
    }

    /** What the end of a repository's session leads to, decided on the task as it is once the wrap-up is written. */
    private sealed interface AfterSession {
        /** The token refused this session's work: no next repository, no autopilot. */
        data object StoppedOnToken : AfterSession

        /** [task] was moved to [repo], the next repository, and set RUNNING. */
        data class NextRepository(
            val task: DeliveryTask,
            val repo: String,
        ) : AfterSession

        /** [task] is no longer where the session left it, so [repo] is not started. */
        data class NotHandedOver(
            val task: DeliveryTask,
            val repo: String,
        ) : AfterSession

        /** The phase's last repository is done; [inPlace] when nobody has moved the task since. */
        data class PhaseDone(
            val task: DeliveryTask,
            val inPlace: Boolean,
        ) : AfterSession
    }

    /** The insights [DeliveryLifecycleService.onTargetComplete] found in the log, added to [fresh] (the copy that is written); new ones have no id. */
    private fun addNewInsights(
        worked: DeliveryTask,
        fresh: DeliveryTask,
    ) {
        worked.insights
            .filter { it.id == null }
            .filter { new -> fresh.insights.none { it.phase == new.phase && it.source == new.source && it.summary == new.summary } }
            .forEach { fresh.insights.add(it) }
    }

    /**
     * Starts [repo]'s session on [task] through the same accept as any local start ([acceptLocalStart]): the task's place, the slot the finished session kept
     * over its wrap-up, and the start marker; a worker prepares and launches. A start that cannot be accepted leaves the phase FAILED with the reason in the
     * log; one refused because a start is already being prepared is left to that start.
     */
    private fun startNextRepository(
        task: DeliveryTask,
        repo: String,
        guidance: PhaseGuidance?,
    ) {
        val taskId = task.id!!
        val request =
            StartRequest(
                phase = task.phase,
                guidance = guidance,
                skillsOn = task.runsWithSkills(task.phase),
                runPreStartHooks = true,
                continueMode = false,
                clearsDiscardedAttempts = false,
            )
        try {
            acceptLocalStart(task, request) { fresh ->
                val stillThisRun =
                    fresh.phase == task.phase && fresh.currentRepoIndex == task.currentRepoIndex && fresh.phaseStatus == PhaseStatus.RUNNING
                if (stillThisRun) null else "the task changed meanwhile (now ${fresh.phase}, ${fresh.phaseStatus})"
            }
        } catch (e: StartRefusedForNow) {
            taskLog.append(taskId, "\n--- $repo was not started: ${e.message} ---\n")
            logger.info { "${task.issueKey}: $repo not started — ${e.message}" }
        } catch (e: Exception) {
            val reason = e.message ?: e.javaClass.simpleName
            logger.warn { "Failed to start next target session for ${task.issueKey}: $reason" }
            taskLog.append(taskId, "\n--- $repo could not be started: $reason ---\n")
            // Only the run this hand-over started fails: not a task somebody has moved since, nor one a session is running for after all.
            taskWriter.update(taskId) { fresh ->
                val stillThisRun =
                    fresh.phase == task.phase &&
                        fresh.currentRepoIndex == task.currentRepoIndex &&
                        fresh.phaseStatus == PhaseStatus.RUNNING
                if (stillThisRun && !agentSessionManager.isSessionActive(taskId)) fresh.phaseStatus = PhaseStatus.FAILED
            }
        }
    }

    /**
     * Autopilot: advance and auto-start the next phase once the phase's last session is done. Never past the task's last phase: it hands a task onward, never
     * closes one.
     *
     * Only from where the session left the task (WAITING_APPROVAL): a FAILED task here is a Stop pressed meanwhile, which advancing would walk over.
     */
    private fun autopilotAfterLastSession(task: DeliveryTask) {
        if (!task.autopilot) return
        if (needsHumanFlagsService?.isHeld(task.id!!) == true) {
            taskLog.append(task, "\n--- ${NeedsHumanFlagsService.AUTOPILOT_WAITS} ---\n")
            return
        }
        // Leaving the task's last phase closes it and tells Jira to merge to prod, a person's call however the phase ended. That is REVIEW for a dev-tested
        // issue, but an issue type ending at RESEARCH or IMPLEMENT has its last phase there.
        if (task.phaseAfter() == DeliveryPhase.DONE) {
            // Said in the log: an autopilot that silently does not advance looks like one that is broken.
            taskLog.append(task, "\n--- ${autopilotStopsAtLastPhase(task.phase)} ---\n")
            logger.info { "${task.issueKey}: ${autopilotStopsAtLastPhase(task.phase)}" }
            return
        }
        // Where QA follows REVIEW, the end of the review sessions says nothing about PR approval: the monitor refreshes the counts on its schedule and moves
        // once every PR clears the bar (PrReviewMonitorService.checkTaskReview, same two rules).
        val reviewNotApproved =
            task.phase == DeliveryPhase.REVIEW &&
                !task.allPrTargetsApproved(
                    deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2),
                    deliverySettingsResolver.botLogins(),
                )
        if (reviewNotApproved) return
        try {
            advancePhase(task.id!!, autoStart = true)
        } catch (e: Exception) {
            logger.warn { "Autopilot advance failed for ${task.issueKey}: ${e.message}" }
        }
    }

    /**
     * The card's Stop. The session is aborted (killed with none of its own ending) and the stop recorded here: FAILED, a log line naming who stopped it, and
     * the phase's finish on its clock; a killed session left to end itself would stop the clock whenever its reader woke, possibly after the next run began.
     * A start still being prepared is cancelled first under its lock ([PhaseStarts.cancel]), so its worker has not launched and will not, or has and the
     * abort finds the session.
     */
    fun stopPhase(id: UUID): DeliveryTaskResponse {
        val task = findOrThrow(id)
        AuditNote.set("${task.issueKey}: stopped ${task.phase}")
        val byAuthor =
            SecurityContextHolder
                .getContext()
                .authentication
                ?.name
                ?.let { " by $it" }
                .orEmpty()
        phaseStarts.cancel(id, "stopped$byAuthor")
        // A queued/claimed external execution must not land its result after the operator said stop.
        externalAgentDispatchService.abandonActive(id, "stopped by the operator")
        agentSessionManager.abortSession(id)
        val stopped =
            taskWriter.update(id) { fresh ->
                // A QA hand-over stopped leaves the review approved and waiting: the review itself is done, and FAILED would offer Retry & continue, which
                // runs the phase's own session again.
                if (jiraHandoverService.endOnStop(fresh, "stopped$byAuthor")) {
                    fresh.phaseStatus = PhaseStatus.WAITING_APPROVAL
                    taskLog.append(fresh, "\n--- QA HAND-OVER STOPPED$byAuthor — nothing was written to Jira; approve again to hand it over ---\n")
                } else {
                    fresh.phaseStatus = PhaseStatus.FAILED
                    taskLog.append(fresh, "\n--- STOPPED$byAuthor ---\n")
                }
                fresh.startRequestedAt = null
                phaseTimeline.stampCompleted(fresh)
                fresh
            } ?: throw NotFoundException("Delivery task not found: $id")
        logger.info { "Stopped phase ${stopped.phase} for ${stopped.issueKey}" }
        return stopped.toResponse()
    }

    /**
     * Close as done ([TaskCloseService]): whatever runs on the task is stopped as [stopPhase] stops it — a start being prepared,
     * an external agent's run, the session, a QA hand-over — and the task moves to DONE from its phase as the approval of its
     * last phase moves it: its phases and their clocks kept, the review watch over, its workspaces released. [line] opens the
     * Done log; [why] is what the stopped work is told. Jira, the pull requests and the people told are the caller's.
     */
    internal fun closeAsDone(
        id: UUID,
        line: String,
        why: String,
        // A task taken over settles its stops as taken over itself (NeedsHumanDecisionsService); any other close clears them here.
        clearStops: Boolean = true,
    ): ClosedAsDone {
        val task = findOrThrow(id)
        check(task.phase != DeliveryPhase.DONE) { "${task.issueKey} is done already" }
        val stopped = mutableListOf<String>()
        if (phaseStarts.cancel(id, why)) stopped += "the start being prepared"
        if (externalAgentDispatchService.hasActiveExternal(id)) stopped += "the external agent's run"
        externalAgentDispatchService.abandonActive(id, why)
        if (agentSessionManager.abortSession(id)) stopped += "the running session"
        val move =
            taskWriter.update(id) { fresh ->
                check(fresh.phase != DeliveryPhase.DONE) { "${fresh.issueKey} is done already" }
                if (jiraHandoverService.endOnStop(fresh, why)) stopped += "the QA hand-over"
                fresh.startRequestedAt = null
                leaveTheQueue(fresh)
                movePhase(fresh, id, to = DeliveryPhase.DONE)
            } ?: throw NotFoundException("Delivery task not found: $id")
        // The move replaced the log: the Done log opens with who closed the task and why.
        taskLog.append(id, line)
        if (clearStops) needsHumanFlagsService?.clearByCruise(move.task, "the task is done")
        releaseTaskWorkspaces(move.task)
        logger.info { "${move.task.issueKey} closed as done at ${move.from}" }
        return ClosedAsDone(move.task, move.from, stopped)
    }

    fun isSessionActive(id: UUID): Boolean = agentSessionManager.isSessionActive(id)

    @Transactional
    fun delete(
        id: UUID,
        cascade: Boolean = false,
    ): DeleteDeliveryTaskResult {
        val task = findOrThrow(id)
        // No start may begin while the task is torn down (it would prepare the worktrees removed below); the mark lasts until this transaction completes.
        return phaseStarts.closing(id) { tearDownAndDelete(task, cascade) }
    }

    private fun tearDownAndDelete(
        task: DeliveryTask,
        cascade: Boolean,
    ): DeleteDeliveryTaskResult {
        val id = task.id!!
        val issueKey = task.issueKey
        // A start being prepared, or one cancelled earlier and still winding down, works in the worktrees torn down below: it is cancelled and each such
        // worker gets up to 30 s to leave its git work. One still there refuses the delete before anything is touched.
        phaseStarts.cancelAndWait(id, "the task is being deleted")

        val actions = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        // Nothing external may report into a task that no longer exists.
        externalAgentDispatchService.abandonActive(id, "task deleted")
        // Its Slack channel goes with it, archived (the row goes with the task).
        taskSlackChannelsService?.archive(task)

        // Aborted: a killed session's own ending would write its status, log and clock into a task that is being deleted.
        if (agentSessionManager.isSessionActive(id)) {
            try {
                agentSessionManager.abortSession(id)
                actions.add("Stopped active Claude session")
            } catch (e: Exception) {
                warnings.add("Failed to stop Claude session: ${e.message}")
            }
        }

        releaseTaskWorkspaces(task)

        if (cascade) {
            // Closed by the person whose PRs they are, not whoever pressed Delete. The teardown also drops the remote-tracking ref, which outlives `branch
            // -D`: a re-created task would cut its "fresh" branch from origin/{branch} and resurrect the deleted attempt.
            taskGitHubIdentityService.onBehalfOfOwner(task) {
                for (target in task.repoTargets) {
                    // never pushed = nothing on GitHub; skip the pointless 422
                    val tearWarnings =
                        repoTargetTeardownService.teardown(target.repo, target.branch, target.prUrl, deleteRemoteBranch = target.branchCreated)
                    warnings.addAll(tearWarnings)
                    if (tearWarnings.isEmpty()) actions.add("Removed PR, branches and worktree of ${target.repo}")
                    val clone = File("$reposBasePath/${target.repo}")
                    val docsDir = File(clone, "docs/$issueKey")
                    if (docsDir.exists()) {
                        try {
                            check(AgentFiles.deleteTree(docsDir, clone)) { "refused or incomplete — see the server log" }
                            actions.add("Deleted local docs directory in ${target.repo}")
                        } catch (e: Exception) {
                            warnings.add("Failed to delete local docs in ${target.repo}: ${e.message}")
                        }
                    }
                }
                // Whatever the settings say: the portal's own copy of an external phase's documents goes with the task.
                try {
                    documentStore.deleteAll(issueKey)
                    actions.add("Deleted stored phase documents")
                } catch (e: Exception) {
                    warnings.add("Failed to delete stored phase documents: ${e.message}")
                }
                // The QA bug fixes' DB rows die with the task (FK cascade) — but their PRs, fix branches and worktrees would not, and nothing else ever
                // cleans them up.
                for (bugFix in bugFixRepository.findByTaskId(id)) {
                    for (pr in bugFixPrRepository.findByBugFixId(bugFix.id!!)) {
                        val prUrl = pr.prUrl.takeIf { !pr.merged } // a merged PR cannot be closed, only its branch cleaned
                        val fixWarnings = repoTargetTeardownService.teardown(pr.repo, pr.fixBranch, prUrl, deleteRemoteBranch = true)
                        warnings.addAll(fixWarnings)
                        if (fixWarnings.isEmpty()) actions.add("Removed bug-fix PR/branch ${pr.fixBranch} in ${pr.repo}")
                    }
                }
            }
        }

        repository.delete(task)
        actions.add("Deleted task from database")

        logger.info { "Deleted delivery task $issueKey (cascade=$cascade) — actions: $actions, warnings: $warnings" }
        return DeleteDeliveryTaskResult(
            issueKey = issueKey,
            cascade = cascade,
            actions = actions,
            warnings = warnings,
        )
    }

    /** Frees the task's per-branch worktree groups (DONE / delete); errors only warn. */
    private fun releaseTaskWorkspaces(task: DeliveryTask) {
        task.repoTargets.map { it.branch }.distinct().forEach { br ->
            try {
                workspaceManager.releaseGroup(br)
            } catch (e: Exception) {
                logger.warn { "workspace: release failed for $br: ${e.message}" }
            }
        }
    }

    /** "ACME-758: started IMPLEMENT" — what the audit row for a phase action should read as. */
    private fun noteAction(
        id: UUID,
        verb: String,
    ) {
        val task = repository.findById(id).orElse(null) ?: return
        AuditNote.set("${task.issueKey}: $verb ${task.phase}")
    }

    private fun findOrThrow(id: UUID): DeliveryTask = repository.findById(id).orElseThrow { NotFoundException("Delivery task not found: $id") }

    /** Claims the task for the requesting user: its owner (whose GitHub token the work runs under) and, if unrecorded, its starter. Both sticky. */
    private fun DeliveryTask.claimFromRequest() {
        val actor = SecurityContextHolder.getContext().authentication?.name
        // A task nobody owns becomes the starter's. One owned already (creator or Jira assignee) stays pinned to its owner: starting somebody's task never
        // moves its work under the starter's account.
        val owner = taskGitHubIdentityService.ownerOf(this)
        if (claimOperator(owner ?: actor)) logger.info { "$issueKey: GitHub work now runs as $operatorEmail" }
        // Claims happen here, on paths that LAUNCH a phase, never on approve: reviewing someone's work must not put your name on it.
        if (claimStarter(actor)) logger.info { "$issueKey: started by $startedBy" }
    }

    /**
     * Hands the task's GitHub identity to [email], or clears it (null) so Jira's assignee applies again. Only a portal user can own a task: an address nobody
     * can look up has no token, so it would mean the shared bot token under a name on the card. The new owner's token is checked against the task's
     * repositories right here, the one moment somebody is watching; otherwise the answer arrives hours later as a 404 that looks like a missing PR.
     *
     * Who may hand over is [requireMayHandOver]; the new owner must work in the task's project, with one answer for no account and outside the project so the
     * endpoint does not reveal who uses the portal.
     */
    fun setOwner(
        id: UUID,
        email: String?,
    ): DeliveryTaskResponse {
        val wanted = email?.trim()?.takeIf { it.isNotEmpty() }
        requireMayHandOver(findOrThrow(id), wanted)
        if (wanted != null) {
            require(wanted.contains('@')) { "Not an email address: $wanted" }
            require(taskGitHubIdentityService.worksIn(wanted, findOrThrow(id))) { "Nobody with the email $wanted works in this project" }
        }
        val actor = SecurityContextHolder.getContext().authentication?.name ?: "system"
        val task =
            taskWriter.update(id) { task ->
                // Asked again over the task as written: two people taking a task nobody owned at the same moment leave it the first one's.
                requireMayHandOver(task, wanted)
                AuditNote.set("${task.issueKey}: owner ${task.operatorEmail ?: "(none)"} → ${wanted ?: "(cleared)"}")
                val previous = task.operatorEmail ?: "nobody"
                task.operatorEmail = wanted
                taskLog.append(task, "\n--- OWNER: ${wanted ?: "cleared — Jira's assignee applies"} (was $previous), set by $actor ---\n")
                logger.info { "${task.issueKey}: owner set to ${wanted ?: "none"} by $actor (was $previous)" }
                // Whatever was wrong belonged to the previous owner's token; the new one gets asked for itself.
                taskGitHubTroubleService.clear(task)
                task
            } ?: throw NotFoundException("Delivery task not found: $id")
        // Asked once the new owner is written, outside its transaction: a GitHub round trip must not hold the task's row.
        val problem = taskGitHubIdentityService.accessProblemOf(task) ?: return task.toResponse()
        taskGitHubTroubleService.recordOn(id, problem, failPhase = false)
        return findOrThrow(id).toResponse()
    }

    /**
     * Who may give [task] to [wanted] (null: clear it): its owner, a manager and the project's manager may hand it to anybody in the project. Anybody else
     * may only take an ownerless task for themselves ("Run as me"): taking or handing over somebody's task would run work and a shell-holding agent under
     * another account's token.
     */
    private fun requireMayHandOver(
        task: DeliveryTask,
        wanted: String?,
    ) {
        val owner = taskGitHubIdentityService.ownerOf(task)
        if (mayHandOver(task, owner)) return
        val me = Caller.email()?.trim() ?: throw AccessDeniedException("Only a signed-in user can take a task over")
        if (owner == null && wanted != null && wanted.equals(me, ignoreCase = true)) return
        throw AccessDeniedException(
            if (owner == null) {
                "${task.issueKey} has no owner: you can run it as yourself — handing it to somebody else is for a manager or the project's Project Manager"
            } else {
                "${task.issueKey} belongs to $owner — only they, a manager or the project's Project Manager can hand it over"
            },
        )
    }

    /** Whether the caller may hand [task] to anybody, or clear its owner ([requireMayHandOver]); [owner] is its owner now. */
    private fun mayHandOver(
        task: DeliveryTask,
        owner: String?,
    ): Boolean = TaskOwnership.mayDecide(task, owner)

    /** True when a FAILED IMPLEMENT is effectively complete: every repository opened a pull request or explained in implement.md why it needed none. */
    private fun isImplementEffectivelyComplete(task: DeliveryTask): Boolean =
        task.phase == DeliveryPhase.IMPLEMENT && deliveryLifecycleService.implementWorkComplete(task)

    /**
     * Every phase document of a task, per repo, disk first and the branch second. The Documents tab waits for this, so it is kept cheap: one directory
     * listing plus a read per existing document per repo, repos in parallel, and the branch is read only for what the disk lacks.
     */
    fun getPhaseDocuments(id: UUID): List<PhaseDocumentResponse> {
        val task = findOrThrow(id)
        if (task.repoTargets.isEmpty()) return emptyList()
        val issueKey = task.issueKey
        // Null while the GitHub organization is not set: the store and the disk are still read, and no branch is.
        val org = GitHubOrgName.of(deliverySettingsResolver)
        val primaryRepo = PrimaryRepo.orderOf(deliverySettingsResolver)

        val tenant = TenantContext.snapshot()
        return task
            .targetsSorted(primaryRepo)
            .map { it.repo to it.branch }
            .parallelStream()
            .map { (repo, branch) -> TenantContext.runAs(tenant) { documentsFor(issueKey, org, repo, branch) } }
            .collect(Collectors.toList())
            .flatten()
    }

    private fun documentsFor(
        issueKey: String,
        org: String?,
        repo: String,
        branch: String,
    ): List<PhaseDocumentResponse> {
        val workingCopy = workspaceManager.sessionDir(repo, branch)
        val docsDir = File(workingCopy, "docs/$issueKey")
        // Asked whatever the settings say: the portal's own copy is where an external analyst's document waits for a branch.
        val stored = documentStore.list(issueKey, repo).toSet()
        val found =
            PHASE_DOC_NAMES.mapNotNull { (phase, fileName) ->
                val fromStore = if (fileName in stored) documentStore.readWithSource(issueKey, repo, fileName) else null
                // A file of the working copy's, never a link out of it (AgentFiles): a session writes there.
                val fromDisk = AgentFiles.readText(File(docsDir, fileName), workingCopy)
                PhaseDocumentSources
                    .resolve(fromStore, fromDisk, null)
                    ?.let { phaseDocument(phase, fileName, it.content, it.source, repo) }
            }
        val missing = PHASE_DOC_NAMES.filterKeys { phase -> found.none { it.phase == phase } }
        // With no GitHub organization set there is no branch to read: the tab shows what the store and the disk have.
        if (missing.isEmpty() || org == null) return found

        val onBranch =
            try {
                gitHubClient.listDirectoryFileNames(org, repo, "docs/$issueKey", branch).toSet()
            } catch (e: Exception) {
                // A GitHub hiccup must not empty the tab — whatever the store and the disk have is still worth showing.
                logger.warn { "Could not list docs/$issueKey in $repo@$branch: ${e.message}" }
                emptySet()
            }
        val fromBranch =
            missing
                .filterValues { it in onBranch }
                .mapNotNull { (phase, fileName) ->
                    try {
                        val content = gitHubClient.getFileContent(org, repo, "docs/$issueKey/$fileName", branch)
                        phaseDocument(phase, fileName, content, "github", repo)
                    } catch (e: Exception) {
                        logger.warn { "Could not read docs/$issueKey/$fileName from $repo@$branch: ${e.message}" }
                        null
                    }
                }
        val fromRetired = retiredDocuments(issueKey, repo, missing.filterKeys { phase -> fromBranch.none { it.phase == phase } })
        // Phase order, whichever side each document came from — the tab lists them as the pipeline runs.
        return (found + fromBranch + fromRetired).sortedBy { PHASE_DOC_NAMES.keys.indexOf(it.phase) }
    }

    /** What only a store Settings no longer selects holds of [wanted], asked after the branch, so removing S3 does not drop its documents from the tab. */
    private fun retiredDocuments(
        issueKey: String,
        repo: String,
        wanted: Map<String, String>,
    ): List<PhaseDocumentResponse> {
        val retired = documentStore.retired() ?: return emptyList()
        return wanted.mapNotNull { (phase, fileName) ->
            try {
                retired.read(issueKey, repo, fileName)?.let { phaseDocument(phase, fileName, it, retired.sourceName(), repo) }
            } catch (e: Exception) {
                logger.warn { "Could not read $issueKey/$repo/$fileName from the store no longer selected: ${e.message}" }
                null
            }
        }
    }

    private fun phaseDocument(
        phase: String,
        fileName: String,
        content: String,
        source: String,
        repo: String,
    ) = PhaseDocumentResponse(
        phase = phase,
        fileName = fileName,
        content = content,
        source = source,
        repo = repo,
        decompositionFlagged = isDecompositionFlagged(phase, content),
    )

    /** Only a PLAN doc can flag the PR-size guardrail — see [PlanDocAnalyzer]. */
    private fun isDecompositionFlagged(
        phase: String,
        content: String,
    ): Boolean = phase == DeliveryPhase.PLAN.name && PlanDocAnalyzer.hasDecompositionSection(content)

    fun sendDocToJira(
        id: UUID,
        phase: String,
        repo: String? = null,
    ) {
        val task = findOrThrow(id)
        require(task.inJira) { "${task.issueKey} has no Jira issue to attach a document to" }
        val docs = getPhaseDocuments(id).filter { it.phase.equals(phase, ignoreCase = true) }
        val doc =
            (if (repo != null) docs.find { it.repo == repo } else docs.firstOrNull())
                ?: throw NotFoundException("Document not found for phase $phase${if (repo != null) " in repo $repo" else ""}")
        // Prefix the filename with the repo so attaching docs from multiple repos to the same Jira issue doesn't clash.
        val attachName = "${doc.repo}-${doc.fileName}"
        jiraClient.addAttachment(task.issueKey, attachName, doc.content.toByteArray())
        logger.info { "Sent $attachName to Jira ${task.issueKey}" }
    }

    private fun extractRepos(issue: JiraIssue): List<String> {
        // 1. Use ALL Jira "Affected Projects" entries (de-duped, normalized).
        val fromJira =
            issue.affectedProjects
                .map { it.replace('_', '-') }
                .filter { it.isNotBlank() }
                .distinct()
        if (fromJira.isNotEmpty()) return fromJira
        // 2. Fallback: search for open PRs/branches containing the issue key — first match only.
        val discovered = discoverRepoByPr(issue.key)
        return if (discovered != null) listOf(discovered) else emptyList()
    }

    /** A best-effort guess — none while the GitHub organization is not set: there is no organization to search. */
    private fun discoverRepoByPr(issueKey: String): String? {
        val org = GitHubOrgName.of(deliverySettingsResolver) ?: return null
        val repos = RepoNames.configured(deliverySettingsResolver)
        for (repo in repos) {
            try {
                val prs = gitHubClient.listOpenPrs(org, repo)
                if (prs.any { it.headRef.contains(issueKey, ignoreCase = true) || it.title.contains(issueKey, ignoreCase = true) }) {
                    logger.info { "Discovered $issueKey in repo $repo via open PR" }
                    return repo
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    internal fun branchName(
        issueKey: String,
        summary: String?,
    ): String {
        val marker = deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")
        val slug = slugify(summary ?: "")
        return if (slug.isBlank()) "$issueKey-$marker" else "$issueKey-$marker-$slug"
    }

    /** A "prior repo work" handoff for the next target's prompt: the same-phase doc of each previous target, capped per document. */
    private fun priorTargetsHandoff(
        task: DeliveryTask,
        current: DeliveryRepoTarget,
    ): String {
        val primaryRepo = PrimaryRepo.orderOf(deliverySettingsResolver)
        val sorted = task.targetsSorted(primaryRepo)
        val idx = sorted.indexOfFirst { it.repo == current.repo }
        if (idx <= 0) return ""
        val docName = PHASE_DOC_NAMES[task.phase.name] ?: return ""
        val maxChars = deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_HANDOFF_DOC_CHARS, 6000)
        val sb = StringBuilder()
        for (prev in sorted.subList(0, idx)) {
            val workingCopy = workspaceManager.sessionDir(prev.repo, prev.branch)
            val docFile = File(workingCopy, "docs/${task.issueKey}/$docName")
            val raw =
                (if (phaseDocuments.enabled()) documentStore.read(task.issueKey, prev.repo, docName) else null)
                    ?: AgentFiles.readText(docFile, workingCopy)
                    ?: continue
            val content = raw.take(maxChars)
            sb.append("--- ${prev.repo}/docs/${task.issueKey}/$docName ---\n")
            sb.append(content)
            if (content.length == maxChars) sb.append("\n[...truncated]")
            sb.append("\n\n")
        }
        return sb.toString().trim()
    }

    private fun slugify(text: String): String {
        val cleaned =
            text
                .lowercase()
                // Strip a leading "clone -" / "clone:" / "clone of" wrapper that Jira adds for cloned issues.
                .replace(Regex("^\\s*clone\\s*[-:]+\\s*"), "")
                .replace(Regex("^\\s*clone\\s+of\\s+"), "")
                .replace(Regex("[^a-z0-9\\s-]"), "")
                .replace(Regex("\\s+"), "-")
                .replace(Regex("-+"), "-")
                .trim('-')
        val slugMax = deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)
        return cleaned.take(slugMax).trim('-')
    }

    /** The external run worth showing: the one in flight, else the latest finished, whatever the phase status. [runs] are newest first. */
    private fun externalRunOf(runs: List<PhaseExecution>): ExternalRunInfo? {
        val external = runs.filter { it.workerId == EXTERNAL_WORKER_ID }
        val run =
            external.firstOrNull { it.state == ExecutionState.PENDING || it.state == ExecutionState.CLAIMED }
                ?: external.firstOrNull() ?: return null
        return ExternalRunInfo(
            kind = if (run.kind == ExecutionKind.PHASE) run.phaseKey else run.kind.name,
            state = run.state.name,
            agent = run.claimedBy,
            requiredAgent = run.requiredAgent,
            attempt = run.attempt,
            mode = run.mode.name,
            source = externalAgentDispatchService.feedbackSourceOf(run)?.name,
        )
    }

    /** What the cards of [tasks] read besides the tasks ([TaskCardReads]); one card at a time in a service built by hand without it. */
    private fun cardsOf(tasks: List<DeliveryTask>): TaskCards =
        taskCardReads?.of(tasks) ?: TaskCards(
            runs = tasks.associate { it.id to executionRepository.findByTaskIdOrderByCreatedAtDesc(it.id!!) },
            owners = tasks.associate { it.id!! to taskGitHubIdentityService.ownersOf(it) },
            cardSettings = CardSettings.of(deliverySettingsResolver),
            handovers = tasks.mapNotNull { task -> jiraHandoverService.cardInfo(task)?.let { task.id!! to it } }.toMap(),
            researchConflicts = tasks.mapNotNull { task -> researchConflicts?.cardInfo(task)?.let { task.id!! to it } }.toMap(),
            reviewsByAgent = tasks.filter { it.phase == DeliveryPhase.REVIEW && reviewByAgent(it) }.mapNotNullTo(HashSet()) { it.id },
        )

    /**
     * The card of this task, from what [cards] read for its list — a list of one when none is given. [includeQueueHold] is false for bulk reads: only
     * TaskDetail renders `queueHold`; its gate would run per queued task on every list read.
     */
    private fun DeliveryTask.toResponse(
        cards: TaskCards = cardsOf(listOf(this)),
        includeQueueHold: Boolean = true,
    ): DeliveryTaskResponse {
        // Read once for the list rather than per target: the card renders every repository off the same setting.
        val bots = cards.cardSettings.bots
        // Every run of the task: the run chip and the phase strip's "who ran it" both come from it.
        val runs = cards.runsOf(this)
        val owners = cards.ownersOf(this)
        val merge = PullRequestMergeRules.offer(this, deliverySettingsResolver, bots)
        return DeliveryTaskResponse(
            id = id.toString(),
            issueKey = issueKey,
            summary = summary,
            issueType = issueType,
            phase = phase,
            phaseStatus = phaseStatus,
            // A card's one read of its own, and no statement: a FAILED IMPLEMENT's implement.md, looked for on disk first.
            approvableDespiteFailure = phaseStatus == PhaseStatus.FAILED && isImplementEffectivelyComplete(this),
            jiraAheadStatus = JiraPhaseGap.aheadStatus(this, cards.cardSettings.jiraStatusMap),
            operatorEmail = operatorEmail,
            githubOwnerEmail = owners.owner,
            githubTokenOwner = owners.tokenOwner,
            mayHandOver = mayHandOver(this, owners.owner),
            mergeEnabled = merge != null,
            mergeMethod = merge?.method?.name,
            mergeDeletesBranch = merge?.deletesBranch == true,
            canClose = CloseByRole.callerMay(deliverySettingsResolver, phase),
            actionRefusal = TaskActionPermission.callerRefusal(phase),
            phases = phasesList(),
            startedBy = startedBy,
            assignee = assignee,
            assigneeEmail = assigneeEmail,
            startedAt = startedAt,
            completedAt = completedAt,
            createdAt = createdAt,
            lastActivityAt = lastActivityAt,
            updatedAt = updatedAt,
            preparingSince = startRequestedAt,
            jiraStatus = jiraStatus,
            jiraLabels = jiraLabelsList(),
            canActOnQa =
                QaPhasePermission.allowed(
                    roles = QaPhasePermission.currentRoles(),
                    labels = jiraLabelsList(),
                    devTestingLabel = cards.cardSettings.devTestingLabel,
                ),
            jiraTransitionError = jiraTransitionError,
            githubTokenError = githubTokenError,
            githubTokenErrorAt = githubTokenErrorAt,
            testServer = testServer,
            testServerUrl = TestServerUrl.from(testServer, cards.cardSettings.testServerPattern),
            source = source,
            tracker = tracker,
            description = description,
            currentRepoIndex = currentRepoIndex,
            reworkRepos = reworkReposList(),
            queued = queued,
            queuedAt = queuedAt,
            // A gate failure (a bad Claude token's decryption, say) must not 500 the whole response — null is the same as "nothing holds it" to the card,
            // which is a safer wrong answer than failing the request.
            queueHold = if (queued && includeQueueHold) runCatching { localStartRefusal(this) }.getOrNull() else null,
            autopilot = autopilot,
            qaAutoDeployStatus = qaAutoDeployStatus?.name,
            qaAgentResolution = qaAgentResolution,
            qaAgentResolutionAt = qaAgentResolutionAt,
            qaAgentResolutionPhase = qaAgentResolutionPhase,
            qaAgentName = qaAgentName,
            qaAgentTakenAt = qaAgentTakenAt,
            qaAgentWorking = qaAgentActivity?.workingOn(this)?.silentAfter(cards.cardSettings.qaSilenceMinutes, Instant.now()),
            qaHandedOverAt = qaHandedOverAt,
            qaTester = qaTester,
            qaCloseOnJiraStatus = qaHandedOverAt?.let { deliverySettingsResolver.jiraStatus(JiraStep.DONE) },
            qaClarifications =
                qaClarifications.sortedBy { it.round }.map {
                    QaClarificationView(
                        round = it.round,
                        phase = it.phase,
                        question = it.question,
                        askedAt = it.askedAt,
                        answeredAt = it.answeredAt,
                        answeredBy = it.answeredBy,
                        posted = it.questionCommentId != null,
                    )
                },
            reworkWarning = reworkWarning,
            jiraHandover = cards.handoverOf(this),
            handoverKept = cards.handoverKeptOf(this),
            needsHuman = cards.needsHumanOf(this),
            researchConflicts = cards.researchConflictsOf(this),
            qaAutoDeployNote = qaAutoDeployNote,
            skillPhases = skillPhasesSet().toList().sortedBy { DeliveryPhase.entries.indexOf(it) },
            skippedSkills = SkippedSkills.of(skippedSkills).mapKeys { (phase, _) -> phase.name },
            externalImplement = cards.externalImplement(this),
            externalRun = externalRunOf(runs),
            reviewByAgent = cards.reviewByAgent(this),
            phaseExecutors = phaseExecutorsMap().entries.associate { (p, v) -> p.name to v },
            phaseRunners = PhaseRunners.of(runs).entries.associate { (p, runner) -> p.name to runner },
            repoTargets =
                targetsSorted(cards.cardSettings.primaryRepo).map {
                    RepoTargetInfo(
                        repo = it.repo,
                        branch = it.branch,
                        branchCreated = it.branchCreated,
                        prUrl = it.prUrl,
                        reviewMonitorActive = it.reviewMonitorActive,
                        approvalCount = it.approvalCount,
                        humanApprovalCount = ApprovalGate.humanCount(it.approvedBy, bots),
                        lastReviewCheck = it.lastReviewCheck,
                        reviewCommentsHandled = it.reviewCommentsHandled,
                        reviewersRequested = it.reviewersRequested,
                        recommendedReviewers = it.recommendedReviewers,
                        prState = it.prState,
                        prConflicts = it.prConflicts,
                        prUnresolvedThreads = it.prUnresolvedThreads,
                        prCiState = it.prCiState,
                        prReviewRounds = it.prReviewRounds,
                        reviewRoundsAllowed = it.prReviewRounds?.let { _ -> cards.reviewRoundsAllowed(this, it) },
                        mergeRefusal = merge?.refusals?.get(it.repo),
                    )
                },
            phaseTimings =
                phaseTimings
                    .sortedBy { DeliveryPhase.entries.indexOf(it.phase) }
                    .map {
                        PhaseTimingInfo(it.phase, it.startedAt, it.completedAt)
                    },
            feedbackHistory =
                feedbackHistory
                    .sortedByDescending { it.createdAt }
                    .map {
                        FeedbackInfo(
                            phase = it.phase,
                            author = it.author,
                            comment = it.comment,
                            createdAt = it.createdAt,
                            repos = reposCsvToNames(it.repos),
                        )
                    },
            insights =
                insights
                    .sortedByDescending { it.createdAt }
                    .map {
                        InsightInfo(it.phase, it.source, it.summary, it.createdAt)
                    },
        )
    }
}
