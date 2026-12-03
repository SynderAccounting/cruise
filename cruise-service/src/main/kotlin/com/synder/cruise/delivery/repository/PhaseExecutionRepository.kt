package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import jakarta.persistence.LockModeType
import java.time.Instant
import java.util.UUID
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

interface PhaseExecutionRepository : JpaRepository<PhaseExecution, UUID> {
    fun findByState(state: ExecutionState): List<PhaseExecution>

    /**
     * Prior runs of the same unit of work — drives the attempt number. A null [repo]
     * never matches (SQL null semantics), so repo-less specs always count as attempt 1;
     * acceptable: every current launch site provides a repo in practice.
     */
    fun countByTaskIdAndKindAndPhaseKeyAndRepo(
        taskId: UUID,
        kind: ExecutionKind,
        phaseKey: String,
        repo: String?,
    ): Long

    fun findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(
        state: ExecutionState,
        workerId: String,
        kind: ExecutionKind,
    ): List<PhaseExecution>

    fun findByStateAndWorkerIdAndLeaseExpiresAtBefore(
        state: ExecutionState,
        workerId: String,
        cutoff: Instant,
    ): List<PhaseExecution>

    fun findByTaskIdAndWorkerIdAndStateIn(
        taskId: UUID,
        workerId: String,
        states: Collection<ExecutionState>,
    ): List<PhaseExecution>

    /** Every run of [taskId], newest first, whoever ran it — what the card's run chip and its phase strip are read from. */
    fun findByTaskIdOrderByCreatedAtDesc(taskId: UUID): List<PhaseExecution>

    /** [findByTaskIdOrderByCreatedAtDesc] for each of [taskIds] in one statement: the runs of a page of cards. */
    fun findByTaskIdInOrderByCreatedAtDesc(taskIds: Collection<UUID>): List<PhaseExecution>

    /** Newest first — the card shows the run that is happening, or the last one that did. */
    fun findByTaskIdAndWorkerIdOrderByCreatedAtDesc(
        taskId: UUID,
        workerId: String,
    ): List<PhaseExecution>

    /** The latest of [taskId]'s runs by [workerId] among [kinds] — what a task left RUNNING was last doing. */
    fun findFirstByTaskIdAndWorkerIdAndKindInOrderByCreatedAtDesc(
        taskId: UUID,
        workerId: String,
        kinds: Collection<ExecutionKind>,
    ): PhaseExecution?

    /** [taskId]'s runs by [workerId] among [kinds], newest first, as many as [page] holds. */
    fun findByTaskIdAndWorkerIdAndKindInOrderByCreatedAtDesc(
        taskId: UUID,
        workerId: String,
        kinds: Collection<ExecutionKind>,
        page: Pageable,
    ): List<PhaseExecution>

    /** The latest run of one unit of work, whoever ran it — local runs are recorded too. */
    fun findFirstByTaskIdAndKindAndPhaseKeyOrderByCreatedAtDesc(
        taskId: UUID,
        kind: ExecutionKind,
        phaseKey: String,
    ): PhaseExecution?

    /** Whether anything but a [kind] run started on the task after [after] — a review round, a CI fix, a merge. */
    fun existsByTaskIdAndKindNotAndCreatedAtAfter(
        taskId: UUID,
        kind: ExecutionKind,
        after: Instant,
    ): Boolean

    /** Whether [taskId] has ever had a run, local or external — what tells a task's first start from one under way. */
    fun existsByTaskId(taskId: UUID): Boolean

    /**
     * How many runs of [taskId] each of its settings versions was current for — one row per version that had any; a run from
     * before settings versions were kept, which names none, is not counted. One statement, whatever the number of versions.
     */
    @Query(
        "SELECT e.settingsVersion AS version, count(e) AS runs FROM PhaseExecution e " +
            "WHERE e.taskId = :taskId AND e.settingsVersion IS NOT NULL GROUP BY e.settingsVersion",
    )
    fun countRunsBySettingsVersion(
        @Param("taskId") taskId: UUID,
    ): List<SettingsVersionRuns>

    /** One settings version's count of [countRunsBySettingsVersion]. */
    interface SettingsVersionRuns {
        val version: Int

        val runs: Long
    }

    /**
     * Adds the keys of [facts], a JSON object, to run [id]'s `run_facts`, over any of the same name: the model its CLI
     * reported, the drift at its claim. One statement, so a save of a copy loaded earlier — which leaves the column alone —
     * never undoes it. Native: [id] is a run read through its project or just written. Answers how many runs it changed.
     */
    @Modifying
    @Transactional
    @Query(
        value = "UPDATE phase_executions SET run_facts = COALESCE(run_facts, CAST('{}' AS jsonb)) || CAST(:facts AS jsonb) WHERE id = :id",
        nativeQuery = true,
    )
    fun mergeRunFacts(
        @Param("id") id: UUID,
        @Param("facts") facts: String,
    ): Int

    /** The claim's row lock: two agents racing the same execution serialize here. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from PhaseExecution e where e.id = :id")
    fun findByIdForUpdate(id: UUID): PhaseExecution?

    /**
     * Ends run [id] as [state] — with [error], no claim token left and [at] as its finish — only while it is still claimed
     * under [claimToken]. A run taken back meanwhile (a Stop, a full rework or an expired lease abandons it) or ended already
     * is left as it is. One statement, so nothing that takes the run back between a read and this write is written over.
     * Answers how many runs it ended: 1, or 0 when the run was no longer that claim's.
     */
    @Modifying
    @Transactional
    @Query(
        "UPDATE PhaseExecution e SET e.state = :state, e.error = :error, e.claimToken = NULL, e.finishedAt = :at, e.updatedAt = :at " +
            "WHERE e.id = :id AND e.claimToken = :claimToken " +
            "AND e.state = com.synder.cruise.delivery.domain.ExecutionState.CLAIMED",
    )
    fun closeClaim(
        @Param("id") id: UUID,
        @Param("claimToken") claimToken: String,
        @Param("state") state: ExecutionState,
        @Param("error") error: String?,
        @Param("at") at: Instant,
    ): Int

    /**
     * Moves run [id]'s lease on to [until] — the lease and the row's update time [at], nothing else — only while the run is
     * still claimed under [claimToken]. A run taken back meanwhile (a Stop, a full rework or an expired lease abandons it)
     * or ended already is left as it is. One statement, so nothing that takes the run back between a read and this write is
     * written over. Answers how many runs it changed: 1, or 0 when the run was no longer that claim's.
     */
    @Modifying
    @Transactional
    @Query(
        "UPDATE PhaseExecution e SET e.leaseExpiresAt = :until, e.updatedAt = :at " +
            "WHERE e.id = :id AND e.claimToken = :claimToken " +
            "AND e.state = com.synder.cruise.delivery.domain.ExecutionState.CLAIMED",
    )
    fun extendLease(
        @Param("id") id: UUID,
        @Param("claimToken") claimToken: String,
        @Param("until") until: Instant,
        @Param("at") at: Instant,
    ): Int

    /**
     * Abandons run [id] because its lease ran out — with [error], no claim token left and [at] as its finish — only while
     * it is still claimed and its lease ended before [at]. A heartbeat that moved the lease on, a result that ended the
     * run, a Stop that took it back: whatever reached the run after the sweep read it stands. One statement, so nothing is
     * written over between that read and this write. Answers how many runs it abandoned: 1, or 0 when the run's lease was
     * no longer one that had run out.
     */
    @Modifying
    @Transactional
    @Query(
        "UPDATE PhaseExecution e SET e.state = com.synder.cruise.delivery.domain.ExecutionState.ABANDONED, e.error = :error, " +
            "e.claimToken = NULL, e.finishedAt = :at, e.updatedAt = :at " +
            "WHERE e.id = :id AND e.state = com.synder.cruise.delivery.domain.ExecutionState.CLAIMED AND e.leaseExpiresAt < :at",
    )
    fun abandonExpiredLease(
        @Param("id") id: UUID,
        @Param("error") error: String,
        @Param("at") at: Instant,
    ): Int

    /**
     * Abandons run [id], still waiting for an agent to take it — with [error] and [at] as its finish — only while it is still
     * PENDING. A claim that took the run after it was read, a Stop or a rework that ended it: whatever reached the run since
     * stands. One statement, so nothing is written over between that read and this write. Answers how many runs it
     * abandoned: 1, or 0 when the run was no longer waiting.
     */
    @Modifying
    @Transactional
    @Query(
        "UPDATE PhaseExecution e SET e.state = com.synder.cruise.delivery.domain.ExecutionState.ABANDONED, e.error = :error, " +
            "e.finishedAt = :at, e.updatedAt = :at " +
            "WHERE e.id = :id AND e.state = com.synder.cruise.delivery.domain.ExecutionState.PENDING",
    )
    fun abandonPending(
        @Param("id") id: UUID,
        @Param("error") error: String,
        @Param("at") at: Instant,
    ): Int
}
