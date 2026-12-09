package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import jakarta.persistence.LockModeType
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface JiraHandoverRepository : JpaRepository<JiraHandover, UUID> {
    /** The task's latest attempt, however it ended. */
    fun findFirstByTaskIdOrderByStartedAtDesc(taskId: UUID): JiraHandover?

    /** [findFirstByTaskIdOrderByStartedAtDesc] for each of [taskIds] in one statement: the hand-overs of a page of cards. */
    @Query(
        "select h from JiraHandover h where h.taskId in :taskIds " +
            "and h.startedAt = (select max(l.startedAt) from JiraHandover l where l.taskId = h.taskId)",
    )
    fun findLatestByTaskIdIn(
        @Param("taskIds") taskIds: Collection<UUID>,
    ): List<JiraHandover>

    /** The task's latest attempt in [state] — for RUNNING there is at most one. */
    fun findFirstByTaskIdAndStateOrderByStartedAtDesc(
        taskId: UUID,
        state: JiraHandoverState,
    ): JiraHandover?

    /** The task's attempts in [state], newest first. */
    fun findByTaskIdAndStateOrderByStartedAtDesc(
        taskId: UUID,
        state: JiraHandoverState,
    ): List<JiraHandover>

    fun existsByTaskIdAndState(
        taskId: UUID,
        state: JiraHandoverState,
    ): Boolean

    /**
     * The task's running attempt, locked until the transaction ends: whoever ends an attempt — its answer, a failure, a
     * Stop, recovery, a full rework — reads it through here, so two of them racing serialize, and the second finds it
     * ended. Must run inside a transaction.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        "select h from JiraHandover h where h.taskId = :taskId " +
            "and h.state = com.synder.cruise.delivery.domain.JiraHandoverState.RUNNING",
    )
    fun lockRunning(taskId: UUID): JiraHandover?
}

/**
 * Fails task [taskId]'s running attempt, if it has one, for [reason] — inside the caller's transaction, beside whatever the
 * caller does to the task: a Stop, a lost session, a full rework, a rework from Jira. Answers the attempt it failed.
 */
fun JiraHandoverRepository.failRunning(
    taskId: UUID,
    reason: String,
): JiraHandover? = lockRunning(taskId)?.also { it.fail(reason) }
