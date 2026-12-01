package com.synder.cruise.delivery.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.ArchivedLogResponse
import com.synder.cruise.delivery.dto.ArchivedLogSummary
import com.synder.cruise.delivery.dto.BugFixFullReworkRequest
import com.synder.cruise.delivery.dto.BugFixResponse
import com.synder.cruise.delivery.dto.CreateCruiseTaskRequest
import com.synder.cruise.delivery.dto.CreateDeliveryTaskRequest
import com.synder.cruise.delivery.dto.DeleteDeliveryTaskResult
import com.synder.cruise.delivery.dto.DeliveryConfigResponse
import com.synder.cruise.delivery.dto.DeliveryFilterOptionsResponse
import com.synder.cruise.delivery.dto.DeliveryTaskPageResponse
import com.synder.cruise.delivery.dto.DeliveryTaskResponse
import com.synder.cruise.delivery.dto.DuplicateOfRequest
import com.synder.cruise.delivery.dto.EngineInfo
import com.synder.cruise.delivery.dto.ExpertSkillDto
import com.synder.cruise.delivery.dto.FullReworkRequest
import com.synder.cruise.delivery.dto.FullReworkResponse
import com.synder.cruise.delivery.dto.JiraFieldRefDto
import com.synder.cruise.delivery.dto.JiraFieldsResponse
import com.synder.cruise.delivery.dto.JiraHandoverByHandRequest
import com.synder.cruise.delivery.dto.JiraHandoverForm
import com.synder.cruise.delivery.dto.LinkItemRequest
import com.synder.cruise.delivery.dto.PhaseDocumentResponse
import com.synder.cruise.delivery.dto.PhaseGroupInfo
import com.synder.cruise.delivery.dto.QaReworkRequest
import com.synder.cruise.delivery.dto.QaStatusResponse
import com.synder.cruise.delivery.dto.RefreshBugFixesResponse
import com.synder.cruise.delivery.dto.RefreshPrStatusResponse
import com.synder.cruise.delivery.dto.RepoAgentsFileResponse
import com.synder.cruise.delivery.dto.RepoInitStatusResponse
import com.synder.cruise.delivery.dto.ReportBugRequest
import com.synder.cruise.delivery.dto.RequestChangesRequest
import com.synder.cruise.delivery.dto.SourcesSyncResult
import com.synder.cruise.delivery.dto.StartQaRequest
import com.synder.cruise.delivery.dto.StartQaResponse
import com.synder.cruise.delivery.dto.TaskBugResponse
import com.synder.cruise.delivery.dto.TaskDescriptionRequest
import com.synder.cruise.delivery.dto.TaskLogResponse
import com.synder.cruise.delivery.dto.UpdatePhaseExecutorsRequest
import com.synder.cruise.delivery.dto.UpdatePhasesRequest
import com.synder.cruise.delivery.dto.UpdateReposRequest
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.EngineModels
import com.synder.cruise.delivery.engine.EngineSubscriptionPolicy
import com.synder.cruise.delivery.engine.service.OrgClaudeSubscriptionService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.github.service.SourceSyncService
import com.synder.cruise.delivery.github.service.TaskLinkActionsService
import com.synder.cruise.delivery.service.DeliveryQaBugfixService
import com.synder.cruise.delivery.service.DeliveryQueueService
import com.synder.cruise.delivery.service.DeliveryRepoInitService
import com.synder.cruise.delivery.service.DeliveryRepoRefreshService
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.DeliverySortKey
import com.synder.cruise.delivery.service.DeliveryTaskQuery
import com.synder.cruise.delivery.service.DeliveryTaskSort
import com.synder.cruise.delivery.service.FullReworkService
import com.synder.cruise.delivery.service.GitHubMemberCatalog
import com.synder.cruise.delivery.service.GitHubMemberList
import com.synder.cruise.delivery.service.JiraLabelCatalog
import com.synder.cruise.delivery.service.JiraLabelPage
import com.synder.cruise.delivery.service.NewTaskTarget
import com.synder.cruise.delivery.service.PhasePromptBuilder
import com.synder.cruise.delivery.service.PrReviewMonitorService
import com.synder.cruise.delivery.service.QaCommentReworkService
import com.synder.cruise.delivery.service.QaDeployService
import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.delivery.service.TaskActionGuard
import com.synder.cruise.delivery.service.TaskActionPermission
import com.synder.cruise.delivery.service.TaskLogArchiveService
import com.synder.cruise.delivery.service.TaskOwner
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraProjectInfo
import com.synder.cruise.tenancy.TenantContext
import jakarta.validation.Valid
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import mu.KotlinLogging
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

@RestController
@RequestMapping("/api/delivery")
class DeliveryController(
    private val deliveryService: DeliveryService,
    private val deliveryQueueService: DeliveryQueueService,
    private val jiraClient: JiraClient,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val deliveryRepoInitService: DeliveryRepoInitService,
    private val deliveryQaBugfixService: DeliveryQaBugfixService,
    private val fullReworkService: FullReworkService,
    private val qaDeployService: QaDeployService,
    private val qaCommentReworkService: QaCommentReworkService,
    private val agentEngineRegistry: AgentEngineRegistry,
    private val deliveryRepoRefreshService: DeliveryRepoRefreshService,
    private val phaseExecutorPolicyService: PhaseExecutorPolicyService,
    private val prReviewMonitorService: PrReviewMonitorService,
    private val jiraLabelCatalog: JiraLabelCatalog,
    private val gitHubMemberCatalog: GitHubMemberCatalog,
    private val taskLogArchiveService: TaskLogArchiveService,
    private val jiraHandoverSettings: JiraHandoverSettings,
    /** QA's endpoints answer 409 in an organization without QA. */
    private val qa: QaFeature,
    /** The banner's question: is the project's Claude subscription paused, or missing? */
    private val orgClaudeSubscriptionService: OrgClaudeSubscriptionService,
    /** Sync sources: every intake the project uses. */
    private val sourceSyncService: SourceSyncService,
    /** Who may act here at all ([TaskActionPermission]): every write endpoint asks it first. */
    private val actionGuard: TaskActionGuard,
    /** Whether the open organization may run Codex and Gemini by subscription, for the engine-auth editor; none: it may. */
    private val engineSubscriptions: EngineSubscriptionPolicy? = null,
    /** Where the project's new tasks go: Add Task opens on the form of that place. */
    private val newTaskTarget: NewTaskTarget? = null,
    /** Link…, Unlink and Duplicate of… on a task's card. */
    private val taskLinkActionsService: TaskLinkActionsService? = null,
    /** The model names offered for each engine — the platform's settings of them; none: no name is offered. */
    private val engineModels: EngineModels? = null,
) {
    companion object {
        /**
         * The list's `completed` filter: a month as `YYYY-MM`, or days as `YYYY-MM-DD..YYYY-MM-DD` (both included) — what a
         * month or a week of the Dashboard's "Over time" links to. Parsed here rather than bound by Spring, so a bad value
         * is answered with the format it should have had. Blank is no filter at all.
         */
        fun completedOf(raw: String?): ClosedRange<LocalDate>? {
            val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val days =
                when {
                    MONTH.matches(value) -> runCatching { YearMonth.parse(value) }.getOrNull()?.let { it.atDay(1)..it.atEndOfMonth() }
                    DAYS.matches(value) ->
                        runCatching {
                            val (from, to) = value.split("..").map(LocalDate::parse)
                            from..to
                        }.getOrNull()?.takeIf { it.start <= it.endInclusive }
                    else -> null
                }
            return days ?: throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "\"$raw\" is neither a month nor days — expected YYYY-MM, e.g. 2026-09, or YYYY-MM-DD..YYYY-MM-DD, e.g. 2026-09-01..2026-09-07",
            )
        }

        private val MONTH = Regex("""\d{4}-\d{2}""")
        private val DAYS = Regex("""\d{4}-\d{2}-\d{2}\.\.\d{4}-\d{2}-\d{2}""")

        /** A Jira project's key: a letter, then letters, digits and underscores — nothing that could reach another path of Jira's API. */
        private val JIRA_PROJECT_KEY = Regex("""[A-Za-z][A-Za-z0-9_]{0,254}""")

        /** How much of a refused project key its refusal repeats. */
        private const val SHOWN_KEY = 40
    }

    @GetMapping("/config")
    fun getConfig(): ResponseEntity<DeliveryConfigResponse> =
        ResponseEntity.ok(
            DeliveryConfigResponse(
                approvalThreshold = deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2),
                // Both are configuration the UI must not guess; null when unset so the page degrades
                // instead of rendering links to the wrong Jira.
                jiraProjectKey = runCatching { deliverySettingsResolver.jiraProjectKey() }.getOrNull(),
                jiraBrowseUrl = runCatching { jiraClient.browseBaseUrl() }.getOrNull(),
                baseBranch = BaseBranch.of(deliverySettingsResolver),
                executorDefaults = phaseExecutorPolicyService.defaults().entries.associate { (phase, executor) -> phase.name to executor },
                claudeSubscription = TenantContext.get()?.let(orgClaudeSubscriptionService::statusFor),
                newTasksInJira = newTaskTarget?.inJira() ?: false,
                actionRefusal = TaskActionPermission.callerRefusal(null),
                syncRefusal = sourceSyncService.nothingToSync(),
            ),
        )

    @GetMapping("/expert-skills")
    fun getExpertSkills(): ResponseEntity<Map<DeliveryPhase, List<ExpertSkillDto>>> = ResponseEntity.ok(PhasePromptBuilder.expertSkills())

    @GetMapping("/engines")
    fun getEngines(): ResponseEntity<List<EngineInfo>> {
        val orgId = TenantContext.get()?.takeUnless { it.isPlatform }?.orgId
        return ResponseEntity.ok(
            agentEngineRegistry.all().map {
                EngineInfo(
                    it.id,
                    it.displayName,
                    engineModels?.of(it) ?: emptyList(),
                    it.supportedAuth.map { a -> a.name },
                    it.defaultAuth.name,
                    subscriptionAllowed = engineSubscriptions?.allowed(it, orgId) ?: true,
                )
            },
        )
    }

    /**
     * The pipeline list, paged and filtered server-side. `mine` defaults to the caller: the list is scoped to
     * your own tasks unless you ask otherwise, matched on the Jira assignee (email when the instance exposes
     * it, else display name) or on who started the task in the portal.
     */
    @GetMapping("/page")
    fun listPage(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "10") size: Int,
        @RequestParam(required = false) phase: List<DeliveryPhase>?,
        @RequestParam(required = false) group: List<PhaseGroup>?,
        @RequestParam(required = false) pipelineStatus: List<PhaseStatus>?,
        @RequestParam(required = false) jiraStatus: List<String>?,
        @RequestParam(required = false) issueType: List<String>?,
        @RequestParam(required = false) repo: List<String>?,
        @RequestParam(required = false) q: String?,
        @RequestParam(defaultValue = "true") mine: Boolean,
        @RequestParam(required = false) mineName: String?,
        @RequestParam(required = false) queued: Boolean?,
        @RequestParam(required = false) completed: String?,
        @RequestParam(defaultValue = "created") sort: String,
        @RequestParam(defaultValue = "desc") dir: String,
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<DeliveryTaskPageResponse> {
        val query =
            DeliveryTaskQuery(
                phases = phase.orEmpty(),
                groups = group.orEmpty(),
                phaseStatuses = pipelineStatus.orEmpty(),
                jiraStatuses = jiraStatus.orEmpty(),
                issueTypes = issueType.orEmpty(),
                repos = repo.orEmpty(),
                search = q,
                // The portal stores no display name on the principal, so the caller passes the one it shows.
                mine = if (mine) TaskOwner(email = user.username, displayName = mineName) else null,
                queued = queued,
                completedIn = completedOf(completed),
            )
        val taskSort = DeliveryTaskSort(key = DeliverySortKey.from(sort), ascending = dir.equals("asc", ignoreCase = true))
        return ResponseEntity.ok(deliveryService.page(query, page, size, taskSort))
    }

    @GetMapping("/filter-options")
    fun filterOptions(): ResponseEntity<DeliveryFilterOptionsResponse> = ResponseEntity.ok(deliveryService.filterOptions())

    /** The pipeline's stages — what the card frames and what the list filters by: the organization's own, so they change when its QA does. */
    @GetMapping("/phase-groups")
    fun phaseGroups(): ResponseEntity<List<PhaseGroupInfo>> = ResponseEntity.ok(deliveryService.phaseGroups())

    /** The card's URL carries the issue key, and a paged list can no longer resolve it client-side. */
    @GetMapping("/by-key/{issueKey}")
    fun getByIssueKey(
        @PathVariable issueKey: String,
    ): ResponseEntity<DeliveryTaskResponse> = ResponseEntity.ok(deliveryService.getByIssueKey(issueKey))

    @GetMapping("/{id}")
    fun getById(
        @PathVariable id: UUID,
    ): ResponseEntity<DeliveryTaskResponse> = ResponseEntity.ok(deliveryService.getById(id))

    /**
     * The session log. With `after` and `epoch` from the previous answer it holds only what came since — what a follower
     * polls for — and the whole log, from 0, when the log was replaced meanwhile. `after` counts the portal's own
     * characters: hand back the `length` the previous answer gave.
     */
    @GetMapping("/{id}/log")
    fun getLog(
        @PathVariable id: UUID,
        @RequestParam(required = false) after: Int?,
        @RequestParam(required = false) epoch: Int?,
    ): ResponseEntity<TaskLogResponse> =
        ResponseEntity.ok(deliveryService.logSince(id, after ?: 0, epoch).let { TaskLogResponse(it.text, it.from, it.length, it.epoch) })

    /** The logs this task's log replaced — when it moved on, a phase started again, a full rework — newest first. */
    @GetMapping("/{id}/logs")
    fun getArchivedLogs(
        @PathVariable id: UUID,
    ): ResponseEntity<List<ArchivedLogSummary>> =
        ResponseEntity.ok(
            taskLogArchiveService.summaries(id).map { ArchivedLogSummary(it.id, it.phase, it.epoch, it.reason, it.logLength, it.archivedAt) },
        )

    /** One of [getArchivedLogs], whole. */
    @GetMapping("/{id}/logs/{logId}")
    fun getArchivedLog(
        @PathVariable id: UUID,
        @PathVariable logId: UUID,
    ): ResponseEntity<ArchivedLogResponse> =
        taskLogArchiveService.log(id, logId).let {
            ResponseEntity.ok(ArchivedLogResponse(it.id!!, it.phase, it.epoch, it.reason, it.logLength, it.createdAt!!, it.logText))
        }

    @PostMapping("/create")
    @Audited(action = "create task", module = "delivery")
    fun create(
        @RequestBody request: CreateDeliveryTaskRequest,
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActInProject()
        return ResponseEntity.status(HttpStatus.CREATED).body(deliveryService.createFromJira(request.issueKey, user.username))
    }

    /**
     * A task made in Cruise, with no Jira issue behind it: the New task form and its API. With `start`, its first
     * phase starts at once; a start that is refused leaves the task made, as Slack's does.
     */
    @PostMapping("/tasks")
    @Audited(action = "create task in Cruise", module = "delivery")
    fun createInCruise(
        @Valid @RequestBody request: CreateCruiseTaskRequest,
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActInProject()
        val task = deliveryService.createInCruise(request, user.username)
        // A task with no repositories yet cannot start: its card asks for them first.
        val answer =
            if (!request.start || task.repoTargets.isEmpty()) {
                task
            } else {
                runCatching { deliveryService.startPhase(UUID.fromString(task.id)) }.getOrElse { task }
            }
        return ResponseEntity.status(HttpStatus.CREATED).body(answer)
    }

    /** Link…: a GitHub issue or a Jira issue is this task's work too. */
    @PostMapping("/{id}/links")
    @Audited(action = "link item", module = "delivery")
    fun linkItem(
        @PathVariable id: UUID,
        @Valid @RequestBody request: LinkItemRequest,
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(taskLinkActionsService().link(id, request.item, user.username))
    }

    /** Unlink: a further item is not this task's work, and is never linked to it again. */
    @DeleteMapping("/{id}/links/{linkId}")
    @Audited(action = "unlink item", module = "delivery")
    fun unlinkItem(
        @PathVariable id: UUID,
        @PathVariable linkId: UUID,
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(taskLinkActionsService().unlink(id, linkId, user.username))
    }

    /** Duplicate of…: this task, untouched yet, is another's work — its items move there and it goes. */
    @PostMapping("/{id}/duplicate-of")
    @Audited(action = "fold duplicate task", module = "delivery")
    fun duplicateOf(
        @PathVariable id: UUID,
        @Valid @RequestBody request: DuplicateOfRequest,
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(taskLinkActionsService().duplicateOf(id, request.key, user.username))
    }

    private fun taskLinkActionsService() = taskLinkActionsService ?: throw IllegalStateException("Task links are not available")

    /** The text of a task made in Cruise, edited by hand on its card. */
    @PutMapping("/{id}/description")
    @Audited(action = "edit task description", module = "delivery")
    fun updateDescription(
        @PathVariable id: UUID,
        @Valid @RequestBody request: TaskDescriptionRequest,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(deliveryService.updateDescription(id, request.description))
    }

    @PostMapping("/{id}/advance")
    @Audited(action = "approve phase", module = "delivery")
    fun advancePhase(
        @PathVariable id: UUID,
        @RequestParam(defaultValue = "false") autoStart: Boolean,
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(deliveryService.advancePhase(id, autoStart, approvedBy = user.username))
    }

    @PostMapping("/{id}/start-phase")
    @Audited(action = "start phase", module = "delivery")
    fun startPhase(
        @PathVariable id: UUID,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(deliveryService.startPhase(id))
    }

    @PostMapping("/{id}/continue")
    @Audited(action = "continue phase", module = "delivery")
    fun continuePhase(
        @PathVariable id: UUID,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(deliveryService.retryAndContinue(id))
    }

    @PostMapping("/{id}/stop-phase")
    @Audited(action = "stop phase", module = "delivery")
    fun stopPhase(
        @PathVariable id: UUID,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(deliveryService.stopPhase(id))
    }

    /** What Fill in by hand opens with: a text per QA hand-over field, prefilled with what the last attempt made. */
    @GetMapping("/{id}/handover/form")
    fun handoverForm(
        @PathVariable id: UUID,
    ): ResponseEntity<JiraHandoverForm> {
        qa.require()
        return ResponseEntity.ok(deliveryService.handoverForm(id))
    }

    /** Fill in by hand: the texts go to Jira as the QA hand-over, and the task moves on as an approval would move it. */
    @PostMapping("/{id}/handover/by-hand")
    @Audited(action = "fill in QA hand-over by hand", module = "delivery")
    fun handoverByHand(
        @PathVariable id: UUID,
        @RequestBody request: JiraHandoverByHandRequest,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        qa.require()
        return ResponseEntity.ok(deliveryService.handoverByHand(id, request))
    }

    @PutMapping("/{id}/phases/{phase}/expert")
    @Audited(action = "set expert mode", module = "delivery")
    fun setExpertMode(
        @PathVariable id: UUID,
        @PathVariable phase: DeliveryPhase,
        @RequestBody body: Map<String, Boolean>,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        val enabled = body["enabled"] ?: return ResponseEntity.badRequest().build()
        return ResponseEntity.ok(deliveryService.setExpertMode(id, phase, enabled))
    }

    @PutMapping("/{id}/autopilot")
    @Audited(action = "set autopilot", module = "delivery")
    fun setAutopilot(
        @PathVariable id: UUID,
        @RequestBody body: Map<String, Boolean>,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        val enabled = body["enabled"] ?: return ResponseEntity.badRequest().build()
        return ResponseEntity.ok(deliveryService.setAutopilot(id, enabled))
    }

    /**
     * Hands the task's GitHub identity to someone (`{"email": "dev@acme.example"}`) or clears it (`null`), so
     * Jira's assignee applies again. Ownership is sticky, so this is the only way to move a task that was
     * claimed by the wrong person.
     */
    @PutMapping("/{id}/owner")
    @Audited(action = "set task owner", module = "delivery")
    fun setOwner(
        @PathVariable id: UUID,
        @RequestBody body: Map<String, String?>,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(deliveryService.setOwner(id, body["email"]))
    }

    @PostMapping("/{id}/request-changes")
    @Audited(action = "request changes", module = "delivery")
    fun requestChanges(
        @PathVariable id: UUID,
        @RequestBody body: RequestChangesRequest,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        if (body.comment.isBlank()) return ResponseEntity.badRequest().build()
        return ResponseEntity.ok(deliveryService.requestChanges(id, body.comment, body.repos))
    }

    @PostMapping("/{id}/full-rework")
    @Audited(action = "full rework task", module = "delivery")
    fun fullRework(
        @PathVariable id: UUID,
        @RequestBody body: FullReworkRequest,
    ): ResponseEntity<FullReworkResponse> {
        actionGuard.requireMayActOn(id)
        val phase =
            runCatching { DeliveryPhase.valueOf(body.fromPhase.trim().uppercase()) }
                .getOrElse { return ResponseEntity.badRequest().build() }
        return ResponseEntity.ok(FullReworkResponse(fullReworkService.fullReworkTask(id, phase, body.comment, body.repos).warnings))
    }

    @PostMapping("/{id}/qa-rework")
    @Audited(action = "qa rework", module = "delivery")
    fun qaRework(
        @PathVariable id: UUID,
        @RequestBody(required = false) body: QaReworkRequest?,
    ): ResponseEntity<Map<String, Boolean>> {
        actionGuard.requireMayActOn(id)
        qa.require()
        return ResponseEntity.ok(mapOf("started" to qaCommentReworkService.manualRework(id, body?.comment, body?.repos)))
    }

    /**
     * Re-reads the task's pull requests right now — the approvals and the card's PR Info. The card shows a stored
     * snapshot — written by the review monitor every ten minutes while it watches the pull request, and by this,
     * so this is how an operator tells "nothing changed" from "the snapshot is behind" — and gets told which read
     * failed when it is neither.
     */
    @PostMapping("/{id}/refresh-pr-status")
    @Audited(action = "refresh pull requests", module = "delivery")
    fun refreshPrStatus(
        @PathVariable id: UUID,
    ): ResponseEntity<RefreshPrStatusResponse> {
        actionGuard.requireMayActOn(id)
        val problems = prReviewMonitorService.refreshPrStatus(id)
        return ResponseEntity.ok(RefreshPrStatusResponse(task = deliveryService.getById(id), problems = problems))
    }

    @DeleteMapping("/{id}")
    @Audited(action = "delete task", module = "delivery")
    fun delete(
        @PathVariable id: UUID,
        @RequestParam(defaultValue = "false") cascade: Boolean,
    ): ResponseEntity<DeleteDeliveryTaskResult> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(deliveryService.delete(id, cascade))
    }

    @GetMapping("/{id}/docs")
    fun getPhaseDocuments(
        @PathVariable id: UUID,
    ): ResponseEntity<List<PhaseDocumentResponse>> = ResponseEntity.ok(deliveryService.getPhaseDocuments(id))

    @GetMapping("/{id}/docs/{phase}/download")
    fun downloadPhaseDocument(
        @PathVariable id: UUID,
        @PathVariable phase: String,
        @RequestParam(required = false) repo: String?,
    ): ResponseEntity<ByteArray> {
        val docs = deliveryService.getPhaseDocuments(id).filter { it.phase.equals(phase, ignoreCase = true) }
        val doc =
            (if (repo != null) docs.find { it.repo == repo } else docs.firstOrNull())
                ?: return ResponseEntity.notFound().build()
        val name = "${doc.repo}-${doc.fileName}"
        return ResponseEntity
            .ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$name\"")
            .contentType(MediaType.parseMediaType("text/markdown"))
            .body(doc.content.toByteArray())
    }

    @PostMapping("/{id}/docs/{phase}/send-to-jira")
    @Audited(action = "send doc to Jira", module = "delivery")
    fun sendDocToJira(
        @PathVariable id: UUID,
        @PathVariable phase: String,
        @RequestParam(required = false) repo: String?,
    ): ResponseEntity<Map<String, String>> {
        actionGuard.requireMayActOn(id)
        deliveryService.sendDocToJira(id, phase, repo)
        return ResponseEntity.ok(mapOf("message" to "Document sent to Jira"))
    }

    @PostMapping("/{id}/enqueue")
    @Audited(action = "enqueue task", module = "delivery")
    fun enqueue(
        @PathVariable id: UUID,
    ): ResponseEntity<Map<String, String>> {
        actionGuard.requireMayActOn(id)
        deliveryQueueService.enqueueByHand(id)
        return ResponseEntity.ok(mapOf("message" to "Task enqueued"))
    }

    @GetMapping("/{id}/queue-position")
    fun getQueuePosition(
        @PathVariable id: UUID,
    ): ResponseEntity<Map<String, Any?>> = ResponseEntity.ok(mapOf("position" to deliveryQueueService.getQueuePosition(id)))

    @PutMapping("/{id}/phases")
    @Audited(action = "update phases", module = "delivery")
    fun updatePhases(
        @PathVariable id: UUID,
        @RequestBody body: UpdatePhasesRequest,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(deliveryService.updatePhases(id, body.phases))
    }

    /**
     * Who runs which phase of this task: `{"IMPLEMENT": "external"}` for any registered agent,
     * `"external:implement-bot-1"` for that one, or the phase omitted for the local default.
     *
     * A manager, the project's Project Manager or its Lead may assign any task; everyone else with a project role only a task
     * that is theirs — it decides whose machine gets the repository and whose GitHub account the work lands under, so it is
     * not a choice to make on somebody else's behalf. The agent may be any active one serving the phase, whoever owns it.
     * The rule needs the task, so it lives in the service ([com.synder.cruise.delivery.service.TaskOwnership]); somebody with
     * no project role is refused here.
     */
    @PutMapping("/{id}/phase-executors")
    @Audited(action = "assign phase executors", module = "delivery")
    fun updatePhaseExecutors(
        @PathVariable id: UUID,
        @RequestBody body: UpdatePhaseExecutorsRequest,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActInProject()
        return ResponseEntity.ok(deliveryService.updatePhaseExecutors(id, body.executors))
    }

    /** Which phases may be handed to an agent right now, given the registry. Empty = none can. */
    @GetMapping("/phase-executors/assignable")
    @PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER', 'LEAD', 'DEVELOPER', 'QA', 'PRODUCT_OWNER')")
    fun assignablePhases(): ResponseEntity<List<String>> = ResponseEntity.ok(phaseExecutorPolicyService.assignablePhases().map { it.name })

    @GetMapping("/repos/available")
    fun availableRepos(): ResponseEntity<List<String>> = ResponseEntity.ok(deliveryService.availableRepos())

    @PutMapping("/{id}/repos")
    @Audited(action = "set repo targets", module = "delivery")
    fun setRepoTargets(
        @PathVariable id: UUID,
        @RequestBody body: UpdateReposRequest,
    ): ResponseEntity<DeliveryTaskResponse> {
        actionGuard.requireMayActOn(id)
        return ResponseEntity.ok(deliveryService.setRepoTargets(id, body.repos))
    }

    /** Sync sources: Jira and GitHub issues, each the project uses, at once. */
    @PostMapping("/sync-sources")
    @Audited(action = "sync sources", module = "delivery")
    fun syncSources(): ResponseEntity<SourcesSyncResult> {
        actionGuard.requireMayActInProject()
        return ResponseEntity.ok(sourceSyncService.syncAll())
    }

    /**
     * The statuses of Jira project [project] — the key on the settings page, saved or not yet; the project's saved key when
     * none is given — for the status pickers. A refusal says why, for the page to show: a key that is not one, a project
     * Jira does not show its account, a Jira that is not connected or does not answer ([JiraClient.projectStatuses]).
     */
    @GetMapping("/jira/statuses")
    fun jiraStatuses(
        @RequestParam(required = false) project: String?,
    ): ResponseEntity<List<String>> {
        val projectKey = project?.trim()?.takeIf { it.isNotEmpty() } ?: deliverySettingsResolver.jiraProjectKey()
        require(JIRA_PROJECT_KEY.matches(projectKey)) {
            "\"${projectKey.take(SHOWN_KEY)}\" is not a Jira project key: letters, digits and underscores, starting with a letter"
        }
        return ResponseEntity.ok(jiraClient.projectStatuses(projectKey))
    }

    /**
     * For the settings picker behind the dev-testing label: this Jira's labels, searched and paged. Jira's own
     * endpoint offers neither, and there are hundreds of them — see [JiraLabelCatalog].
     */
    @GetMapping("/jira/labels")
    fun jiraLabels(
        @RequestParam(required = false) query: String?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "25") size: Int,
    ): ResponseEntity<JiraLabelPage> = ResponseEntity.ok(jiraLabelCatalog.search(query, page, size))

    @GetMapping("/jira/projects")
    fun jiraProjects(): ResponseEntity<List<JiraProjectInfo>> =
        try {
            ResponseEntity.ok(jiraClient.getProjects())
        } catch (e: Exception) {
            logger.warn { "Failed to fetch Jira projects: ${e.message}" }
            ResponseEntity.ok(emptyList())
        }

    /**
     * Who is in the GitHub organization, for the reviewer pickers on the PR & Review settings tab. The whole
     * list in one response, with no server-side search: an org is tens of people, unlike this Jira's ~600
     * labels. Guarded like the other lookup endpoints here — it exposes logins any authenticated user can
     * already read off any pull request.
     */
    @GetMapping("/github/members")
    fun githubMembers(): ResponseEntity<GitHubMemberList> = ResponseEntity.ok(gitHubMemberCatalog.members())

    /**
     * Every field on ONE issue, with its id, label and current value — how an operator finds the id of
     * a field they can see in Jira. It reads the issue itself (`?expand=names`) rather than a project's
     * create screen, which is the whole point: the fields worth looking up (the "Technical details" tab
     * and its neighbours) are filled in after creation and never appear in create-meta.
     *
     * Deliberately does NOT swallow Jira errors like the pickers above: for a diagnostic the failure IS
     * the answer.
     */
    @GetMapping("/jira/fields")
    fun jiraFields(
        @RequestParam issue: String,
    ): ResponseEntity<JiraFieldsResponse> {
        // The key goes straight into a REST path, so strip what a human might paste around it.
        val issueKey =
            issue.trim().trim('"', '\'').takeIf { it.isNotBlank() }
                ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "an issue key is required, e.g. ACME-38")
        val read = jiraClient.getIssueFields(issueKey)
        val byId = read.fields.associateBy { it.id }
        return ResponseEntity.ok(
            JiraFieldsResponse(
                issueKey = read.key.ifEmpty { issueKey },
                summary = read.summary,
                fields = read.fields,
                portalFields =
                    (jiraClient.portalFields().toList() + handoverFields()).map { (purpose, id) ->
                        val field = byId[id]
                        JiraFieldRefDto(
                            purpose = purpose,
                            fieldId = id,
                            nameInProject = field?.name,
                            hasValue = field?.hasValue ?: false,
                        )
                    },
            ),
        )
    }

    /** The fields the QA hand-over writes, as Settings names them — on this list only while it writes them. */
    private fun handoverFields(): List<Pair<String, String>> =
        jiraHandoverSettings.fields().ids.map { (field, id) -> "${field.label} ← QA hand-over" to id }

    @GetMapping("/jira/issue-types")
    fun jiraIssueTypes(): ResponseEntity<List<String>> {
        val projectKey = deliverySettingsResolver.jiraProjectKey()
        return try {
            ResponseEntity.ok(jiraClient.getProjectIssueTypes(projectKey))
        } catch (e: Exception) {
            logger.warn { "Failed to fetch Jira issue types for project $projectKey: ${e.message}" }
            ResponseEntity.ok(emptyList())
        }
    }

    @GetMapping("/{id}/bugs")
    fun taskBugs(
        @PathVariable id: UUID,
    ): ResponseEntity<List<TaskBugResponse>> =
        try {
            ResponseEntity.ok(deliveryService.acceptanceBugs(id))
        } catch (e: Exception) {
            logger.warn { "Failed to fetch bugs for delivery task $id: ${e.message}" }
            ResponseEntity.ok(emptyList())
        }

    @GetMapping("/{id}/bugfixes")
    fun taskBugFixes(
        @PathVariable id: UUID,
    ): ResponseEntity<List<BugFixResponse>> = ResponseEntity.ok(deliveryQaBugfixService.bugFixesFor(id))

    /** The Bugs tab's Refresh: every open fix pull request re-read from GitHub now — merged, closed, approvals. */
    @PostMapping("/{id}/bugfixes/refresh")
    @Audited(action = "refresh bug fix pull requests", module = "delivery")
    fun refreshBugFixes(
        @PathVariable id: UUID,
    ): ResponseEntity<RefreshBugFixesResponse> {
        actionGuard.requireMayActOn(id)
        qa.require()
        val problems = deliveryQaBugfixService.refreshFixPrs(id)
        return ResponseEntity.ok(RefreshBugFixesResponse(bugFixes = deliveryQaBugfixService.bugFixesFor(id), problems = problems))
    }

    /** Report bug on the card of a task made in Cruise, in a QA phase: the bug-fix flow then fixes it. */
    @PostMapping("/{id}/bugs")
    @Audited(action = "report bug", module = "delivery")
    fun reportBug(
        @PathVariable id: UUID,
        @Valid @RequestBody request: ReportBugRequest,
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<TaskBugResponse> {
        actionGuard.requireMayActOn(id)
        qa.require()
        return ResponseEntity.status(HttpStatus.CREATED).body(deliveryService.reportBug(id, request, user.username))
    }

    @PostMapping("/{id}/bugs/{bugKey}/retry")
    @Audited(action = "retry bug fix", module = "delivery")
    fun retryBugFix(
        @PathVariable id: UUID,
        @PathVariable bugKey: String,
    ): ResponseEntity<Void> {
        actionGuard.requireMayActOn(id)
        qa.require()
        deliveryQaBugfixService.retryBugFix(id, bugKey)
        return ResponseEntity.ok().build()
    }

    @PostMapping("/{id}/bugs/{bugKey}/rework")
    @Audited(action = "rework bug fix", module = "delivery")
    fun reworkBugFix(
        @PathVariable id: UUID,
        @PathVariable bugKey: String,
        @RequestBody(required = false) body: Map<String, String>?,
    ): ResponseEntity<Map<String, Boolean>> {
        actionGuard.requireMayActOn(id)
        qa.require()
        return ResponseEntity.ok(mapOf("started" to deliveryQaBugfixService.reworkBugFix(id, bugKey, body?.get("comment"))))
    }

    @PostMapping("/{id}/bugs/{bugKey}/request-changes")
    @Audited(action = "request bug-fix changes", module = "delivery")
    fun requestBugFixChanges(
        @PathVariable id: UUID,
        @PathVariable bugKey: String,
        @RequestBody body: Map<String, String>,
    ): ResponseEntity<Map<String, Boolean>> {
        actionGuard.requireMayActOn(id)
        qa.require()
        val comment = body["comment"] ?: return ResponseEntity.badRequest().build()
        return ResponseEntity.ok(mapOf("started" to deliveryQaBugfixService.requestBugFixChanges(id, bugKey, comment)))
    }

    @PostMapping("/{id}/bugs/{bugKey}/full-rework")
    @Audited(action = "full rework bug fix", module = "delivery")
    fun fullReworkBugFix(
        @PathVariable id: UUID,
        @PathVariable bugKey: String,
        @RequestBody(required = false) body: BugFixFullReworkRequest?,
    ): ResponseEntity<FullReworkResponse> {
        actionGuard.requireMayActOn(id)
        qa.require()
        return ResponseEntity.ok(FullReworkResponse(fullReworkService.fullReworkBugFix(id, bugKey, body?.comment).warnings))
    }

    @PostMapping("/{id}/qa/start")
    @Audited(action = "start qa", module = "delivery")
    fun startQa(
        @PathVariable id: UUID,
        @RequestBody request: StartQaRequest,
    ): ResponseEntity<StartQaResponse> {
        actionGuard.requireMayActOn(id)
        qa.require()
        request.refuseUnknown("Start QA", "mode and testServerNumber")
        return ResponseEntity.ok(qaDeployService.startQa(id, request.mode, request.testServerNumber))
    }

    @GetMapping("/{id}/qa/status")
    fun qaStatus(
        @PathVariable id: UUID,
    ): ResponseEntity<QaStatusResponse> {
        qa.require()
        return ResponseEntity.ok(qaDeployService.qaStatus(id))
    }

    @GetMapping("/repos/status")
    fun reposStatus(): ResponseEntity<RepoInitStatusResponse> =
        ResponseEntity.ok(deliveryRepoInitService.status().copy(refreshInProgress = deliveryRepoRefreshService.isRefreshing()))

    /**
     * Starts cloning the project's repositories. A start that is refused — one is running already, the project's work does
     * not run on this server, no GitHub organization is set — is a 409 whose `message` is the reason, as every refusal is
     * (`ErrorHandlingControllerAdvice`): the page shows that sentence.
     */
    @PostMapping("/repos/init")
    @Audited(action = "init repos", module = "delivery")
    fun initRepos(
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<Map<String, String>> {
        actionGuard.requireMayActInProject()
        deliveryRepoInitService.startInit(user.username)
        return ResponseEntity.accepted().body(mapOf("message" to "Repository initialization started"))
    }

    /** Starts fetching the project's clones; refused as [initRepos] is. */
    @PostMapping("/repos/refresh")
    @Audited(action = "refresh repos", module = "delivery")
    fun refreshRepos(
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<Map<String, String>> {
        actionGuard.requireMayActInProject()
        deliveryRepoRefreshService.startRefresh(user.username)
        return ResponseEntity.accepted().body(mapOf("message" to "Repository refresh started"))
    }

    /** A repository's guide for agents — its AGENTS.md, or the CLAUDE.md it commits instead — for the panel's preview. */
    @GetMapping("/repos/{repo}/agents-file")
    fun getRepoAgentsFile(
        @PathVariable repo: String,
    ): ResponseEntity<RepoAgentsFileResponse> {
        if (!deliveryRepoInitService.isTargetRepo(repo)) return ResponseEntity.notFound().build()
        val file = deliveryRepoInitService.agentsFileContentOrNull(repo) ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(file)
    }

    @GetMapping("/repos/{repo}/agents-file/download")
    fun downloadRepoAgentsFile(
        @PathVariable repo: String,
    ): ResponseEntity<ByteArray> {
        if (!deliveryRepoInitService.isTargetRepo(repo)) return ResponseEntity.notFound().build()
        val file = deliveryRepoInitService.agentsFileContentOrNull(repo) ?: return ResponseEntity.notFound().build()
        return ResponseEntity
            .ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$repo-${file.fileName}\"")
            .contentType(MediaType.parseMediaType("text/markdown"))
            .body(file.content.toByteArray())
    }

    /**
     * Generates the repository's AGENTS.md, or updates the one the portal generated, with the engine the project has
     * connected — Default's when it is ([com.synder.cruise.delivery.service.ConnectedEngines]). Refused with the reason
     * when the project has none, when one is being written already, or when the guide is the repository's own.
     */
    @PostMapping("/repos/{repo}/agents-file")
    @Audited(action = "generate repo AGENTS.md", module = "delivery")
    fun generateRepoAgentsFile(
        @PathVariable repo: String,
    ): ResponseEntity<Map<String, String>> {
        actionGuard.requireMayActInProject()
        if (!deliveryRepoInitService.isTargetRepo(repo)) return ResponseEntity.notFound().build()
        require(deliveryRepoInitService.isRepoPresent(repo)) { "$repo is not cloned on this server yet — run Initialize repositories first" }
        val engine = deliveryRepoInitService.startAgentsFile(repo)
        return ResponseEntity.accepted().body(mapOf("message" to "$engine is writing AGENTS.md", "engine" to engine))
    }

    // TEMP: manual Jira transition trigger for debugging workflow name mismatches.
}
