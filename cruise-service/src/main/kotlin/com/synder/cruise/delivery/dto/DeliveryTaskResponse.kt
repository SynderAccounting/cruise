package com.synder.cruise.delivery.dto

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.TaskSource
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.needshuman.dto.NeedsHumanView
import java.time.Instant
import java.util.UUID

data class DeliveryTaskResponse(
    val id: String,
    val issueKey: String,
    val summary: String?,
    val issueType: String? = null,
    val phase: DeliveryPhase,
    val phaseStatus: PhaseStatus,
    /** IMPLEMENT phase is FAILED but effectively complete (>=1 PR, every repo has a PR or its implement.md). */
    val approvableDespiteFailure: Boolean = false,
    val phases: List<DeliveryPhase> = emptyList(),
    val startedBy: String?,
    /** Jira's Assignee (display name) and their email when the instance exposes it. */
    val assignee: String? = null,
    val assigneeEmail: String? = null,
    val startedAt: Instant?,
    val completedAt: Instant?,
    val createdAt: Instant?,
    /** Last time the running session produced output (liveness heartbeat) — null until a phase runs. */
    val lastActivityAt: Instant? = null,
    /** Last time the task row changed (any save); a fallback liveness signal alongside [lastActivityAt]. */
    val updatedAt: Instant? = null,
    /**
     * When the start being prepared was accepted — the task is RUNNING but its session has not started: the portal is
     * still preparing it. Null otherwise.
     */
    val preparingSince: Instant? = null,
    val jiraStatus: String?,
    /** The issue's Jira labels, mirrored on sync. */
    val jiraLabels: List<String> = emptyList(),
    /**
     * Whether the CURRENT user may act on this task's QA phase — starting it, and approving it. The QA role,
     * or the dev-testing label on the issue; computed by the same rule the services enforce, so a button
     * cannot offer what the API refuses.
     */
    val canActOnQa: Boolean = false,
    /** Why the portal could not move the issue, when that happened. */
    val jiraTransitionError: String? = null,
    /**
     * Why the task's GitHub work is failing on credentials — a pull request the owner's token could not open,
     * a push it was refused, a repository it cannot see. Null when nothing is wrong.
     */
    val githubTokenError: String? = null,
    val githubTokenErrorAt: Instant? = null,
    /** The portal user who claimed the task — the first person to drive a phase, or an explicit hand-over. */
    val operatorEmail: String? = null,
    /**
     * The person the task's GitHub work belongs to: [operatorEmail], else whoever created it by hand, else
     * Jira's assignee. Null when nobody — then the work can only run under the shared token.
     */
    val githubOwnerEmail: String? = null,
    /**
     * The user whose GitHub token the task's work runs under (PRs, pushes, review traffic). Null means the
     * shared bot token — either the task has no owner, or its owner saved no personal token, for the task's project nor for
     * their account.
     */
    val githubTokenOwner: String? = null,
    /**
     * Whether the caller may hand the task to anybody or clear its owner: its owner, a manager, the project's manager. Anybody
     * else may only take a task with no owner ([githubOwnerEmail] null) for themselves.
     */
    val mayHandOver: Boolean = false,
    /**
     * Whether the caller gets Merge on this task's pull requests: the project merges from Cruise, the caller is its Lead, and the
     * task is between Review approved and Done. Each pull request says why it is not ready ([RepoTargetInfo.mergeRefusal]).
     */
    val mergeEnabled: Boolean = false,
    /** How a merge from Cruise merges — SQUASH, MERGE or REBASE; null while [mergeEnabled] is false. */
    val mergeMethod: String? = null,
    /** Whether a merge from Cruise deletes the pull request's branch afterwards. */
    val mergeDeletesBranch: Boolean = false,
    /** Whether the caller may close the task as done now: the organization's manager, or a role the project lets close in its phase. */
    val canClose: Boolean = false,
    /**
     * Why the caller may not act on this task now — any of its buttons but Close as done ([canClose]) — or null when they
     * may: no project role, or a Product Owner on a task in Review or past it
     * ([com.synder.cruise.delivery.service.TaskActionPermission]). The page shows it on every button it holds back.
     */
    val actionRefusal: String? = null,
    /**
     * The Jira status when the issue is further along than [phase] — the portal moves Jira at the end of a
     * phase but its own phase waits for an approval, so the two can legitimately disagree. Null when they agree.
     */
    val jiraAheadStatus: String? = null,
    val testServer: String?,
    val testServerUrl: String?,
    val source: TaskSource,
    /** Where the task reports its progress: JIRA, or NONE for a task made in Cruise. */
    val tracker: TaskTracker = TaskTracker.JIRA,
    /** The text of a task made in Cruise; null for a Jira task, whose text is in Jira. */
    val description: String? = null,
    val currentRepoIndex: Int,
    /** Repositories the rework in flight applies to; null when the run covers all of them. */
    val reworkRepos: List<String>? = null,
    val queued: Boolean,
    val queuedAt: Instant?,
    /**
     * Why a queued task does not start — the local-session gate's sentence: its organization's sessions do not
     * run here, its project is archived, its Claude subscription is missing or paused. Null while it only waits for a slot,
     * and for a task not queued.
     */
    val queueHold: String? = null,
    val autopilot: Boolean = false,
    /** Outcome of the autopilot's QA deploy attempt: REQUESTED / FAILED / SKIPPED, null if never attempted. */
    val qaAutoDeployStatus: String? = null,
    val qaAutoDeployNote: String? = null,
    /** An external QA agent's verdict: PASSED, FAILED, NEED_HUMAN or NEED_CLARIFICATION; null if none reported. */
    val qaAgentResolution: String? = null,
    val qaAgentResolutionAt: Instant? = null,
    /** Which QA phase the verdict was given on — the card puts the badge under that chip. */
    val qaAgentResolutionPhase: DeliveryPhase? = null,
    /** The agent holding the QA work, and since when; null while a person is driving it. */
    val qaAgentName: String? = null,
    val qaAgentTakenAt: Instant? = null,
    /**
     * The QA agent its heartbeat says is working on the phase the task is in, when it was last heard and what it said; null
     * when none was heard on this phase, or since its report on it ([com.synder.cruise.delivery.external.QaAgentActivity]).
     */
    val qaAgentWorking: QaAgentWorkingInfo? = null,
    /** When a QA agent handed the task to people; the agent queue skips it from then on. Null otherwise. */
    val qaHandedOverAt: Instant? = null,
    /** The issue's QA field, mirrored from Jira — who is testing a handed-over task. */
    val qaTester: String? = null,
    /** The Jira status that closes a handed-over task by itself; null unless handed over. */
    val qaCloseOnJiraStatus: String? = null,
    /** The QA agent's questions on this task, in round order. */
    val qaClarifications: List<QaClarificationView> = emptyList(),
    /** Somebody sent this task to Rework in Jira and said nowhere why; null when nothing is wrong. */
    val reworkWarning: String? = null,
    /**
     * The QA hand-over approving REVIEW starts, while there is something to show: one under way, or one that failed while
     * the task still waits on it. Null otherwise — what a hand-over wrote is in Jira, not on the card.
     */
    val jiraHandover: JiraHandoverInfo? = null,
    /** The QA hand-over fields left as a person wrote them on the Jira issue, each with Cruise's version: none for most tasks. */
    val handoverKept: List<HandoverKeptView> = emptyList(),
    /** Why Cruise stopped the task and waits for a person, a flag each nobody settled: none for most tasks. */
    val needsHuman: List<NeedsHumanView> = emptyList(),
    /** NEED_CLARIFICATION from Research ([com.synder.cruise.delivery.docs.ResearchConflicts]); null outside RESEARCH. */
    val researchConflicts: ResearchConflictsView? = null,
    /** The phases that run with the skills the project gives them ([com.synder.cruise.delivery.domain.DeliveryTask.skillPhases]), in phase order. */
    val skillPhases: List<DeliveryPhase> = emptyList(),
    /**
     * The skills of the project's offer this task turns off, by phase name, in phase order — `{"PLAN": [skill id, …]}`; only
     * phases with some ([com.synder.cruise.delivery.domain.DeliveryTask.skippedSkills]).
     */
    val skippedSkills: Map<String, List<UUID>> = emptyMap(),
    /** A queued/claimed external-agent execution is doing this task's IMPLEMENT right now. */
    val externalImplement: Boolean = false,
    /**
     * The external run to show on the card: what it is doing and who has it. Survives past RUNNING so
     * a finished task still says an agent did it — `externalImplement` alone said only "right now",
     * and only for IMPLEMENT.
     */
    val externalRun: ExternalRunInfo? = null,
    /**
     * REVIEW is run by the external agent that implemented the task: there is nothing to Start, and comments and
     * Request Changes go to that agent. Only ever true while the task is in REVIEW.
     */
    val reviewByAgent: Boolean = false,
    /**
     * The task's own executor per phase — phase name → `local`, `external` or `external:<agent>`. A phase absent follows
     * the global setting ([DeliveryConfigResponse.executorDefaults]).
     */
    val phaseExecutors: Map<String, String> = emptyMap(),
    /**
     * Who ran each phase that has run, Research to Review — phase name → its latest run. Not who WILL run it: a task that
     * chose nothing follows the global setting, and that setting may have changed since.
     */
    val phaseRunners: Map<String, PhaseRunnerInfo> = emptyMap(),
    val repoTargets: List<RepoTargetInfo> = emptyList(),
    val phaseTimings: List<PhaseTimingInfo> = emptyList(),
    val feedbackHistory: List<FeedbackInfo> = emptyList(),
    val insights: List<InsightInfo> = emptyList(),
    /** The task's links to tracker items: its GitHub issue, and further items of the same work. Oldest first. */
    val links: List<TaskLinkInfo> = emptyList(),
)
