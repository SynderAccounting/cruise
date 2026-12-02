package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.CascadeType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.JoinColumn
import jakarta.persistence.OneToMany
import jakarta.persistence.Table
import java.time.Instant
import org.hibernate.annotations.DynamicUpdate
import org.hibernate.annotations.OnDelete
import org.hibernate.annotations.OnDeleteAction

/**
 * A repo-scope CSV (`delivery_tasks.rework_repos`, `delivery_feedback.repos`) as names — null when there is
 * no scope, i.e. "every repository". Blank, whitespace-only and comma-only values read as no scope, so a
 * hand-edited row can never narrow a run down to nothing.
 */
internal fun reposCsvToNames(csv: String?): List<String>? =
    csv
        ?.split(",")
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        ?.ifEmpty { null }

/**
 * `@DynamicUpdate`: a change made through [com.synder.cruise.delivery.service.DeliveryTaskWriter] writes the columns
 * it changed and no others, so two writers that change different columns of the same task no longer undo each other.
 */
@Entity
@Table(name = "delivery_tasks")
@DynamicUpdate
class DeliveryTask(
    @Column(nullable = false, length = 20)
    val issueKey: String,
    @Column(length = 500)
    var summary: String? = null,
    @Column(name = "issue_type", length = 50)
    var issueType: String? = null,
    @Column(name = "phases", nullable = false, length = 100)
    var phases: String = "",
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var phase: DeliveryPhase = DeliveryPhase.RESEARCH,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var phaseStatus: PhaseStatus = PhaseStatus.PENDING,
    /**
     * The phase log the card shows. Written only by [com.synder.cruise.delivery.service.TaskLog], with statements
     * of its own: `updatable = false` keeps every save, of a fresh copy or of one loaded minutes ago, from writing a
     * copy's version of it back over lines appended meanwhile. The insert that creates the row still writes it.
     */
    @Column(columnDefinition = "text", updatable = false)
    var logOutput: String? = null,
    /**
     * Who set this task in motion, recorded once. Whoever created it to begin with — a person for a task
     * added here, `jira-sync` for a synced one, which is nobody — and then claimed by the first person to
     * actually launch a phase ([claimStarter]). Never rewritten after that.
     */
    @Column(length = 100)
    var startedBy: String? = null,
    /**
     * The issue's Jira labels as CSV, mirrored on every sync like [jiraStatus] is. Read to answer "may this
     * person start QA here?" without a Jira call per card. Jira labels hold neither commas nor spaces.
     */
    @Column(name = "jira_labels", columnDefinition = "text")
    var jiraLabels: String? = null,
    /** Jira's Assignee display name, mirrored on every sync — the owner shown in the list. */
    @Column(length = 200)
    var assignee: String? = null,
    /** The assignee's email when Jira exposes it; makes "only my tasks" exact instead of a name match. */
    @Column(name = "assignee_email", length = 200)
    var assigneeEmail: String? = null,
    var startedAt: Instant? = null,
    var completedAt: Instant? = null,
    // Idle-watchdog: last time this task's session produced output (liveness heartbeat). Written only by TaskLog,
    // for the same reason as [logOutput]: a stale copy's save would move it back.
    @Column(name = "last_activity_at", updatable = false)
    var lastActivityAt: Instant? = null,
    // Idle-watchdog: auto-restarts of the current phase; reset to 0 on phase advance.
    @Column(name = "watchdog_restarts", nullable = false)
    var watchdogRestarts: Int = 0,
    // Crash-loop guard: times the startup reconciler auto-resumed this phase after a server restart;
    // reset to 0 on phase advance. Capped by delivery.reconcile-max-resumes → FAILED, so an OOM/restart
    // loop can't resume the same phase forever.
    @Column(name = "reconcile_resumes", nullable = false)
    var reconcileResumes: Int = 0,
    @Column(length = 50)
    var jiraStatus: String? = null,
    /** Why the last automatic transition did not land; null when the issue is where the portal expects. */
    @Column(name = "jira_transition_error", columnDefinition = "text")
    var jiraTransitionError: String? = null,
    /**
     * Why this task's GitHub work is failing on credentials — set when a call, a push or the agent's own
     * `gh pr create` was refused by the token in force, and shown on the card. Null when nothing is wrong.
     */
    @Column(name = "github_token_error", columnDefinition = "text")
    var githubTokenError: String? = null,
    @Column(name = "github_token_error_at")
    var githubTokenErrorAt: Instant? = null,
    @Column(name = "test_server", length = 100)
    var testServer: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(name = "qa_auto_deploy_status", length = 20)
    var qaAutoDeployStatus: QaAutoDeployStatus? = null,
    /** Why the attempt ended that way — the QA app's own words when it refused. */
    @Column(name = "qa_auto_deploy_note", columnDefinition = "text")
    var qaAutoDeployNote: String? = null,
    // QA-comment rework: newest main-issue comment already processed while the task was in the Rework
    // status. Only comments created after this trigger a rework pass. Null until the task is first seen.
    @Column(name = "qa_comment_watermark")
    var qaCommentWatermark: Instant? = null,
    /**
     * What an external QA agent reported after testing the QA environment: PASSED or FAILED. Advisory by
     * default — a person still presses Approve — so this is a verdict on the card, not a state the
     * lifecycle branches on. Null on every task no QA agent ever looked at, which is most of them.
     */
    @Column(name = "qa_agent_resolution", length = 20)
    var qaAgentResolution: String? = null,
    @Column(name = "qa_agent_resolution_at")
    var qaAgentResolutionAt: Instant? = null,
    /**
     * Which QA phase the verdict in [qaAgentResolution] was given on. The queue reads it: a task is hidden
     * from the agent only while its verdict names the phase the task is in, so one report per phase is
     * possible and a Preparation report cannot hide the task for the rest of the group.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "qa_agent_resolution_phase", length = 20)
    var qaAgentResolutionPhase: DeliveryPhase? = null,
    /** The registry name of the agent that took PREPARATION (called Start QA on it); null when a person did. */
    @Column(name = "qa_agent_name", length = 100)
    var qaAgentName: String? = null,
    @Column(name = "qa_agent_taken_at")
    var qaAgentTakenAt: Instant? = null,
    /**
     * When a QA agent handed this task to people (a NEED_HUMAN verdict). From then on no agent is offered
     * the task, whatever phase it is in, and the Jira sync closes it once the issue reaches the mapped done
     * status. Null — the normal case — means agents may still work on it.
     */
    @Column(name = "qa_handed_over_at")
    var qaHandedOverAt: Instant? = null,
    /** The display names in the issue's QA field, CSV, mirrored on every sync; the card shows it under TESTING once handed over. */
    @Column(name = "qa_tester", columnDefinition = "text")
    var qaTester: String? = null,
    /**
     * The Jira move into Rework that the triage has already acted on. The scan runs every quarter of an
     * hour and the issue stays in Rework until somebody moves it, so this is what stops the same move
     * from sending the task back to IMPLEMENT again on every pass.
     */
    @Column(name = "rework_handled_at")
    var reworkHandledAt: Instant? = null,
    /** Why nobody could act on a Rework: shown on the card until the task leaves that status. */
    @Column(name = "rework_warning", columnDefinition = "text")
    var reworkWarning: String? = null,
    // Index into repoTargets for the target whose Claude session is currently
    // running (or, when WAITING_APPROVAL, the last target completed in this phase).
    @Column(name = "current_repo_index", nullable = false)
    var currentRepoIndex: Int = 0,
    /**
     * When the start being prepared was accepted: the task is RUNNING, but its session is not — the portal is still
     * reading Jira, preparing the workspaces and staging the documents on a worker. Cleared when the session launches or
     * the start is given up. Set with no worker behind it, it is a start the portal lost: the startup reconciler fails
     * such a task instead of resuming it, and the idle watchdog fails one that outlived its idle timeout.
     */
    @Column(name = "start_requested_at")
    var startRequestedAt: Instant? = null,
    /**
     * What the start last accepted carried, as JSON (com.synder.cruise.delivery.service.StartRequest): its mode, the
     * guidance — a Request Changes text, a chat brief, rework evidence — whether the start hooks run, and whether the phase
     * runs with its skills. Written with [startRequestedAt], cleared when the session launches, and kept when the preparation
     * fails: Retry & continue on a start that never reached its session sends that start again instead of continuing a
     * session that never ran. Null once a start has launched.
     */
    @Column(name = "start_request", columnDefinition = "text")
    var startRequest: String? = null,
    // Queue (Phase 5)
    @Column(nullable = false)
    var queued: Boolean = false,
    var queuedAt: Instant? = null,
    /** Auto-starts from the queue that failed in a row; at the limit the task leaves the queue. Reset by enqueueing. */
    @Column(name = "queue_start_failures", nullable = false)
    var queueStartFailures: Int = 0,
    // Autopilot — when true the task auto-advances + auto-starts each next phase on completion
    // (no manual approvals), stopping at the human-driven QA phase / DONE.
    @Column(nullable = false)
    var autopilot: Boolean = false,
    // Skills — CSV of DeliveryPhase names that run with the skills their project gives them; set for a new task from the
    // project's choice (New tasks run with skills), changed per phase on the card. Example: "RESEARCH,PLAN". Empty: none does.
    @Column(name = "skill_phases", nullable = false, length = 100)
    var skillPhases: String = "",
    /** The skills its project offers a phase that this task turns off: CSV of `PHASE:skill id`, read through [SkippedSkills]. */
    @Column(name = "skipped_skills", nullable = false, columnDefinition = "text")
    var skippedSkills: String = "",
    /**
     * Who runs which phase of THIS task: CSV of `PHASE=executor`, where executor is `external` (any
     * registered agent enabled for the phase) or `external:<agent name>` (that one only). A phase
     * absent here falls back to the global `delivery.implement-executor`, which is every phase of
     * every task until a manager assigns one. Read through [phaseExecutorsMap].
     */
    @Column(name = "phase_executors", length = 1000)
    var phaseExecutors: String? = null,
    /**
     * Repositories the rework currently in flight applies to — CSV in [targetsSorted] order, null for all of
     * them. Written by Request Changes / QA rework / full rework, cleared by a plain phase start and by
     * advancePhase; deliberately survives Retry & continue, the idle watchdog and the startup reconciler, so
     * an interrupted scoped run resumes in the same repositories.
     */
    @Column(name = "rework_repos", length = 1000)
    var reworkRepos: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var source: TaskSource = TaskSource.JIRA,
    /**
     * Where the task reports its progress: its Jira issue, or nowhere outside Cruise. Every place the
     * portal reads or writes Jira for a task asks [inJira] first.
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val tracker: TaskTracker = TaskTracker.JIRA,
    /**
     * The text of a task made in Cruise — what a Jira task's description is to its phases. Null for a Jira task: its text
     * stays in Jira and is read live.
     */
    @Column(columnDefinition = "text")
    var description: String? = null,
    /**
     * The portal user this task belongs to — the FIRST person who started or continued a phase, or whoever
     * an explicit hand-over named. Unlike [startedBy] (which is "jira-sync" for a synced task) this is always
     * a person, and every GitHub operation for the task runs under their saved token. Null → nobody has
     * claimed it, and [assigneeEmail] (Jira's assignee) decides instead.
     *
     * Set through [claimOperator], which never overwrites an existing owner — see the doc there.
     */
    @Column(name = "operator_email", length = 200)
    var operatorEmail: String? = null,
    @OneToMany(cascade = [CascadeType.PERSIST, CascadeType.MERGE], fetch = FetchType.EAGER)
    @JoinColumn(name = "task_id", insertable = false, updatable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    var repoTargets: MutableList<DeliveryRepoTarget> = mutableListOf(),
    @OneToMany(cascade = [CascadeType.PERSIST, CascadeType.MERGE], fetch = FetchType.EAGER)
    @JoinColumn(name = "task_id", insertable = false, updatable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    var phaseTimings: MutableList<DeliveryPhaseTiming> = mutableListOf(),
    /**
     * The questions a QA agent asked on this task (NEED_CLARIFICATION), one row per round. Owned by the
     * task: removing one from this list deletes its row on flush, and deleting the task takes them all.
     */
    @OneToMany(cascade = [CascadeType.ALL], orphanRemoval = true, fetch = FetchType.EAGER)
    @JoinColumn(name = "task_id", insertable = false, updatable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    var qaClarifications: MutableList<QaClarification> = mutableListOf(),
    @OneToMany(cascade = [CascadeType.PERSIST, CascadeType.MERGE], fetch = FetchType.EAGER)
    @JoinColumn(name = "task_id", insertable = false, updatable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    var feedbackHistory: MutableList<DeliveryFeedback> = mutableListOf(),
    @OneToMany(cascade = [CascadeType.PERSIST, CascadeType.MERGE], fetch = FetchType.EAGER)
    @JoinColumn(name = "task_id", insertable = false, updatable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    var insights: MutableList<DeliveryInsight> = mutableListOf(),
) : ProjectScopedEntity() {
    /** Whether the task reports to its Jira issue: every Jira read and write for a task asks this first. */
    val inJira: Boolean get() = tracker == TaskTracker.JIRA

    /** Whether the task reports to a GitHub issue — its primary [TaskLink]. */
    val inGitHub: Boolean get() = tracker == TaskTracker.GITHUB

    /**
     * Stable execution order: [primaryRepo] first when present, then the remaining repos alphabetically. The project's
     * primary repository ([com.synder.cruise.delivery.config.PrimaryRepo]) — empty while it is not set: every
     * repository in alphabetical order.
     */
    fun targetsSorted(primaryRepo: String): List<DeliveryRepoTarget> {
        val (primary, others) = repoTargets.partition { it.repo == primaryRepo }
        return primary + others.sortedBy { it.repo }
    }

    /** Targets this run acts on: the scope CSV applied to [targetsSorted], all targets when unscoped. */
    fun scopedTargets(primaryRepo: String): List<DeliveryRepoTarget> {
        val all = targetsSorted(primaryRepo)
        val wanted = reworkReposList()?.toSet() ?: return all
        // A stale or mistyped scope must never leave a task unable to run — fall back to every target.
        return all.filter { it.repo in wanted }.ifEmpty { all }
    }

    /**
     * Every repository that has a pull request has reached [threshold] approvals AND been approved by at
     * least one account outside [bots] — the bar for telling Jira the work is ready and for leaving REVIEW
     * automatically. False when the task has no pull request at all: nothing to approve is not the same as
     * approved. A repository without a PR (IMPLEMENT decided it needed no change) cannot block, which is the
     * same rule PrReviewMonitorService applies to its active targets.
     *
     * Both arguments are required on purpose. An overload that asked only about the count is exactly the
     * mistake this gate exists to prevent — see [ApprovalGate].
     */
    fun allPrTargetsApproved(
        threshold: Int,
        bots: Set<String>,
    ): Boolean = ApprovalGate.approved(repoTargets, threshold, bots)

    /**
     * Records [actor] as this task's owner and returns whether that changed anything.
     *
     * Sticky on purpose: an owner already recorded is never replaced. Ownership decides whose GitHub account
     * every later PR, push, review request and merge of this task carries, so re-claiming on each action
     * scattered one task's work across several accounts — pressing Approve on someone else's task was enough
     * to move it. Hand-overs are explicit (DeliveryService.setOwner) instead.
     *
     * [actor] is null on threads with no authenticated user (schedulers, session callbacks) and can be a
     * service account like "jira-sync" — neither owns anything, so both leave the task as it is.
     */
    fun claimOperator(actor: String?): Boolean {
        val person = actor?.trim()?.takeIf { it.contains('@') } ?: return false
        if (operatorEmail?.trim()?.contains('@') == true) return false
        operatorEmail = person
        return true
    }

    /**
     * Records [actor] as the person who started this task, and returns whether that changed anything.
     *
     * Claimed at most once, by the first person to launch a phase, and only over a value that names nobody:
     * a null, or the `jira-sync` service account a synced task is created with. A person already recorded —
     * whoever created the task, or whoever launched its first phase — is never replaced, so the card keeps
     * naming who actually set the work going rather than whoever touched it last.
     */
    fun claimStarter(actor: String?): Boolean {
        val person = actor?.trim()?.takeIf { it.contains('@') } ?: return false
        if (startedBy?.trim()?.contains('@') == true) return false
        startedBy = person
        return true
    }

    /**
     * Forgets an external QA agent's verdict, because what it tested is not what is deployed any more —
     * a fix was merged into the branch, a QA-comment rework changed it, or the environment was deployed
     * again. Returns true when there was one to forget, so a caller can say so in the log.
     *
     * More than tidiness: the QA queue skips a task that carries a verdict, so a stale one keeps the task
     * out of the agent's queue for good, and the card would show a PASSED badge for a build that no
     * longer exists.
     */
    fun clearQaAgentVerdict(): Boolean {
        if (qaAgentResolution == null && qaAgentResolutionAt == null && qaAgentResolutionPhase == null) return false
        qaAgentResolution = null
        qaAgentResolutionAt = null
        qaAgentResolutionPhase = null
        return true
    }

    /**
     * Removes [phase] from this task's phase list and says whether anything changed. An empty CSV means "every
     * phase", so the full set is materialised first — otherwise the drop would be lost. Refuses the phase the
     * task is sitting on: the strip would then show a task on a phase it does not have.
     */
    fun dropPhase(phase: DeliveryPhase): Boolean {
        if (phase == this.phase) return false
        val current = phasesList()
        if (phase !in current) return false
        phases = current.filter { it != phase }.joinToString(",") { it.name }
        return true
    }

    /** The round number the next NEED_CLARIFICATION opens: one past the highest so far, 1 when none. */
    fun nextClarificationRound(): Int = (qaClarifications.maxOfOrNull { it.round } ?: 0) + 1

    /** The latest question nobody has answered yet, or null. */
    fun openClarification(): QaClarification? = qaClarifications.filter { it.answeredAt == null }.maxByOrNull { it.round }

    /**
     * Forgets that people own this task's QA — the hand-over, the tester, every question asked and the agent's
     * verdict — because the attempt they belonged to is being thrown away (full rework). The verdict goes too:
     * one naming a QA phase would otherwise keep the reworked task hidden from agents when it gets back there.
     * Returns whether there was anything.
     */
    fun clearQaHandover(): Boolean {
        val hadVerdict = clearQaAgentVerdict()
        val hadHandover = qaHandedOverAt != null || qaTester != null || qaClarifications.isNotEmpty()
        qaHandedOverAt = null
        qaTester = null
        qaClarifications.clear()
        return hadVerdict || hadHandover
    }

    /** The mirrored Jira labels, split; empty when the issue has none or was never synced. */
    fun jiraLabelsList(): List<String> =
        jiraLabels
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

    /** The scope as names, null when unscoped — for DTOs and log markers. */
    fun reworkReposList(): List<String>? = reposCsvToNames(reworkRepos)

    fun currentTarget(primaryRepo: String): DeliveryRepoTarget? = scopedTargets(primaryRepo).getOrNull(currentRepoIndex)

    /** Ordered (canonical) phases for this task from the snapshot CSV; empty CSV → the full set (no DONE). */
    fun phasesList(): List<DeliveryPhase> {
        val set =
            phases
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { runCatching { DeliveryPhase.valueOf(it) }.getOrNull() }
                .toSet()
        val ordered = DeliveryPhase.entries.filter { it != DeliveryPhase.DONE && it in set }
        return ordered.ifEmpty { DeliveryPhase.entries.filter { it != DeliveryPhase.DONE } }
    }

    /**
     * Whether this task's phase snapshot contains any QA phase. False for a dev-tested task, whose REVIEW is
     * its last phase — which is why "QUEUED FOR TEST" never applies to it and approving REVIEW is what
     * closes it. The snapshot is the authority, not the label: phases stay editable on the card.
     */
    fun hasQaPhases(): Boolean = phasesList().any { it.isQaPhase }

    /**
     * The phase this task moves to from [phase]: the next one in its own sequence, DONE after its last one — and after a
     * phase it does not have, as the phase mover has it. DONE is the task closing, with Jira told to merge to prod.
     */
    fun phaseAfter(phase: DeliveryPhase = this.phase): DeliveryPhase {
        val seq = phasesList()
        val idx = seq.indexOf(phase)
        return if (idx >= 0) seq.getOrNull(idx + 1) ?: DeliveryPhase.DONE else DeliveryPhase.DONE
    }

    fun skillPhasesSet(): Set<DeliveryPhase> =
        skillPhases
            .split(",")
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { runCatching { DeliveryPhase.valueOf(it) }.getOrNull() }
            .toSet()

    fun runsWithSkills(phase: DeliveryPhase): Boolean = phase in skillPhasesSet()

    /** The per-phase executor assignment, phase → `external` or `external:<agent>`; empty when none. */
    fun phaseExecutorsMap(): Map<DeliveryPhase, String> =
        phaseExecutors
            .orEmpty()
            .split(",")
            .asSequence()
            .map { it.trim() }
            .filter { it.contains('=') }
            .mapNotNull { entry ->
                val phase = runCatching { DeliveryPhase.valueOf(entry.substringBefore('=').trim()) }.getOrNull()
                val value = entry.substringAfter('=').trim()
                if (phase == null || value.isEmpty()) null else phase to value
            }.toMap()

    fun setPhaseSkills(
        phase: DeliveryPhase,
        enabled: Boolean,
    ) {
        val set = skillPhasesSet().toMutableSet()
        if (enabled) set.add(phase) else set.remove(phase)
        skillPhases = set.joinToString(",") { it.name }
    }
}
