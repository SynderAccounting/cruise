package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.ColumnTransformer

/**
 * The unified run record: one row per agent session, at (task, phase key, repo, attempt)
 * granularity. It is an audit/observability record wrapping the in-process
 * sessions, and the dispatch unit workers claim.
 */
@Entity
@Table(name = "phase_executions")
class PhaseExecution(
    @Column(name = "task_id")
    val taskId: UUID?,
    @Column(name = "bug_fix_id")
    val bugFixId: UUID? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val kind: ExecutionKind,
    @Column(name = "issue_key", nullable = false, length = 60)
    val issueKey: String,
    @Column(length = 100)
    val repo: String? = null,
    @Column(length = 200)
    val branch: String? = null,
    @Column(name = "phase_key", nullable = false, length = 40)
    val phaseKey: String,
    @Column(nullable = false)
    val attempt: Int = 1,
    /** How many times in a row the lease lapsed before this run was queued: zero on a run a dispatch or a retry queues. */
    @Column(name = "lease_expiries", nullable = false)
    val leaseExpiries: Int = 0,
    @Column(name = "worker_id", nullable = false, length = 100)
    val workerId: String = "local",
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var state: ExecutionState,
    @Column(name = "engine_id", length = 30)
    val engineId: String? = null,
    @Column(length = 100)
    val model: String? = null,
    @Column(name = "auth_method", length = 20)
    val authMethod: String? = null,
    @Column(length = 1000)
    var error: String? = null,
    @Column(name = "started_at")
    var startedAt: Instant? = null,
    @Column(name = "finished_at")
    var finishedAt: Instant? = null,
    @Column(name = "claim_token", length = 64)
    var claimToken: String? = null,
    @Column(name = "lease_expires_at")
    var leaseExpiresAt: Instant? = null,
    /**
     * What the portal keeps of an external run's order besides [payloadFeedback]: a first start's brief, which the work
     * order carries as `brief`; on a round of pull-request comments, `{"totalComments": n, "commentIds": [...]}` — the comments
     * the pull request had when the round was queued, how many and their ids ([com.synder.cruise.delivery.external.ReworkModes.watermark]);
     * a round queued before the ids were kept has the count alone. Null otherwise.
     */
    @Column(name = "payload_guidance", columnDefinition = "text")
    var payloadGuidance: String? = null,
    /** Which registry agent claimed this run — audit, and the card's attribution. */
    @Column(name = "claimed_by", length = 100)
    var claimedBy: String? = null,
    /**
     * The only agent allowed to take this run, from the task's per-phase assignment. Null means any
     * agent enabled for the phase may claim it. Enforced on discovery AND on claim: a named run that
     * another agent could grab would make the assignment a suggestion rather than a decision.
     */
    @Column(name = "required_agent", length = 100)
    var requiredAgent: String? = null,
    /** What this run is asked to do with the work already there — see [ExecutionMode]. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var mode: ExecutionMode = ExecutionMode.INITIAL,
    /**
     * The structured request an external agent receives as `feedback`, as JSON of
     * [com.synder.cruise.delivery.dto.AgentFeedback]; null on an INITIAL run.
     */
    @Column(name = "payload_feedback", columnDefinition = "text")
    var payloadFeedback: String? = null,
    /** See [com.synder.cruise.delivery.execution.ExecutionSpec.returnStatus]: null on a phase's own run. */
    @Enumerated(EnumType.STRING)
    @Column(name = "return_status", length = 20)
    val returnStatus: PhaseStatus? = null,
    /**
     * The version of the task's settings snapshot in force when the run was opened
     * ([com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService]); null for a run opened before settings versions were kept, and for one whose
     * snapshot could not be written.
     */
    @Column(name = "settings_version")
    val settingsVersion: Int? = null,
    /**
     * What the run ran on besides its engine, as a JSON object ([com.synder.cruise.delivery.snapshot.RunFacts]): the
     * task-scoped settings that differed from [settingsVersion] at its launch (`drift`), a local run's launch facts, the
     * model its CLI reported. Written with the row, and added to by one statement each
     * ([com.synder.cruise.delivery.repository.PhaseExecutionRepository.mergeRunFacts]) — never by a save of the entity, which
     * would write a copy loaded before over what was added since.
     */
    @ColumnTransformer(write = "CAST(? AS jsonb)")
    @Column(name = "run_facts", columnDefinition = "jsonb", updatable = false)
    val runFacts: String? = null,
) : ProjectScopedEntity()
