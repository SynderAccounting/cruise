package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import jakarta.persistence.LockModeType
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

/**
 * Paged + filtered listing goes through [org.springframework.data.jpa.domain.Specification]s — see DeliveryTaskSpecs.
 *
 * The task's log and its activity time are written by [appendLog], [appendLogWithActivity], [replaceLog] and
 * [touchActivity] and by nothing else — always through [com.synder.cruise.delivery.service.TaskLog], never
 * directly. Each changes the row as it is now rather than as some copy of it was when it was loaded, and returns the
 * number of rows it changed — [replaceLog], the logs it archived: 0 when the task is gone.
 */
interface DeliveryTaskRepository :
    JpaRepository<DeliveryTask, UUID>,
    JpaSpecificationExecutor<DeliveryTask> {
    fun findByIssueKey(issueKey: String): DeliveryTask?

    fun existsByIssueKey(issueKey: String): Boolean

    /**
     * Task [id], its row locked until the transaction ends (PostgreSQL's `FOR NO KEY UPDATE`, as Hibernate writes a
     * pessimistic write lock): a second writer of the task waits until the first one commits, while a row that only refers
     * to the task — a repo target, a run, a snapshot — can still be inserted meanwhile. Null when the request's project has
     * no such task. Must run inside a transaction: [com.synder.cruise.delivery.service.DeliveryTaskWriter.update] reads
     * through here.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM DeliveryTask t WHERE t.id = :id")
    fun findByIdForUpdate(
        @Param("id") id: UUID,
    ): DeliveryTask?

    /** The phase task [id] is in, read alone; null when the request's project has no such task. */
    @Query("SELECT t.phase FROM DeliveryTask t WHERE t.id = :id")
    fun findPhaseById(
        @Param("id") id: UUID,
    ): DeliveryPhase?

    /**
     * The ids of the tasks in [phaseStatus], oldest first. For a pass that loads each task when its turn comes rather than
     * all of them up front: what it decides and writes about a task then is about the task as it is, not as it was when
     * the pass began.
     */
    @Query("SELECT t.id FROM DeliveryTask t WHERE t.phaseStatus = :phaseStatus ORDER BY t.createdAt")
    fun findIdsByPhaseStatus(
        @Param("phaseStatus") phaseStatus: PhaseStatus,
    ): List<UUID>

    /**
     * The ids of the tasks the review monitor watches, oldest first: not DONE, with at least one repository whose pull
     * request is watched. What the ten-minute pass reads instead of every task with its whole log; it loads each task when
     * its turn comes.
     */
    @Query(
        """
        SELECT t.id FROM DeliveryTask t
        WHERE t.phase <> com.synder.cruise.delivery.domain.DeliveryPhase.DONE
          AND EXISTS (
            SELECT r.id FROM DeliveryRepoTarget r
            WHERE r.taskId = t.id AND r.reviewMonitorActive = true AND r.prUrl IS NOT NULL
          )
        ORDER BY t.createdAt
        """,
    )
    fun findIdsUnderReviewWatch(): List<UUID>

    /**
     * The ids of the tasks, oldest first, that are not DONE and have a pull request the review monitor no longer watches
     * and that was not last seen merged or closed: what the PR Info pass re-reads, so a pull request merged after QA
     * started still reaches the card.
     */
    @Query(
        """
        SELECT t.id FROM DeliveryTask t
        WHERE t.phase <> com.synder.cruise.delivery.domain.DeliveryPhase.DONE
          AND EXISTS (
            SELECT r.id FROM DeliveryRepoTarget r
            WHERE r.taskId = t.id AND r.reviewMonitorActive = false AND r.prUrl IS NOT NULL
              AND (r.prState IS NULL OR r.prState = 'OPEN')
          )
        ORDER BY t.createdAt
        """,
    )
    fun findIdsWithUnwatchedOpenPrs(): List<UUID>

    /** The tasks in the auto-start queue — what the queue job reads every 30 s, rather than every task with its whole log. */
    fun findByQueuedTrue(): List<DeliveryTask>

    fun findByPhaseIn(phases: Collection<DeliveryPhase>): List<DeliveryTask>

    /** The tasks in [phase] that still carry a refused Jira move — for DONE, the closed tasks whose issue was left behind. */
    fun findByPhaseAndJiraTransitionErrorIsNotNull(phase: DeliveryPhase): List<DeliveryTask>

    fun findByPhaseNot(phase: DeliveryPhase): List<DeliveryTask>

    /** The columns ([DeliveryTaskRow]) of every task not in [phase] — the Dashboard's unfinished tasks. */
    fun findRowsByPhaseNot(phase: DeliveryPhase): List<DeliveryTaskRow>

    /** The columns of the tasks completed in [from, until). */
    fun findRowsByCompletedAtGreaterThanEqualAndCompletedAtLessThan(
        from: Instant,
        until: Instant,
    ): List<DeliveryTaskRow>

    /** The columns of the tasks started in [from, until). */
    fun findRowsByStartedAtGreaterThanEqualAndStartedAtLessThan(
        from: Instant,
        until: Instant,
    ): List<DeliveryTaskRow>

    @Query("SELECT DISTINCT t.jiraStatus FROM DeliveryTask t WHERE t.jiraStatus IS NOT NULL ORDER BY t.jiraStatus")
    fun distinctJiraStatuses(): List<String>

    @Query("SELECT DISTINCT t.issueType FROM DeliveryTask t WHERE t.issueType IS NOT NULL ORDER BY t.issueType")
    fun distinctIssueTypes(): List<String>

    @Query("SELECT DISTINCT r.repo FROM DeliveryRepoTarget r ORDER BY r.repo")
    fun distinctRepos(): List<String>

    /** Adds [text] to the end of the log; a task with no log yet starts one. */
    @Modifying
    @Transactional
    @Query(
        value = "UPDATE delivery_tasks SET log_output = COALESCE(log_output, '') || :text WHERE id = :id",
        nativeQuery = true,
    )
    fun appendLog(
        @Param("id") id: UUID,
        @Param("text") text: String,
    ): Int

    /** [appendLog] that also records [at] as the task's last activity — a session's or an agent's output. */
    @Modifying
    @Transactional
    @Query(
        value = "UPDATE delivery_tasks SET log_output = COALESCE(log_output, '') || :text, last_activity_at = :at WHERE id = :id",
        nativeQuery = true,
    )
    fun appendLogWithActivity(
        @Param("id") id: UUID,
        @Param("text") text: String,
        @Param("at") at: Instant,
    ): Int

    /**
     * Replaces the whole log with [text]; null clears it. The log's epoch moves on, so a follower knows to start over, and
     * the log the update replaced goes to the archive as [phase]'s, gone for [reason] — when there was one. `RETURNING old`
     * (Postgres 18) hands back the row as the update found it, after waiting for its lock, so a line another writer
     * appended just before is archived with the rest. Answers how many logs it archived: 0 for an empty log, or a task that
     * is gone.
     */
    @Modifying
    @Transactional
    @Query(
        value = """
            WITH replaced AS (
                UPDATE delivery_tasks SET log_output = :text, log_epoch = log_epoch + 1 WHERE id = :id
                RETURNING id, project_id, old.log_output AS old_log, old.log_epoch AS old_epoch
            )
            INSERT INTO delivery_task_log_archive (task_id, project_id, phase, epoch, reason, log_text, log_length)
            SELECT id, project_id, :phase, old_epoch, :reason, old_log, char_length(old_log) FROM replaced
            WHERE old_log IS NOT NULL AND old_log <> ''
        """,
        nativeQuery = true,
    )
    fun replaceLog(
        @Param("id") id: UUID,
        @Param("text") text: String?,
        @Param("phase") phase: String,
        @Param("reason") reason: String,
    ): Int

    /**
     * The log past its first [after] characters, the whole log's length and its epoch — counted by the database, in its
     * characters. Null when the task is gone.
     */
    @Query(
        value =
            "SELECT substring(coalesce(log_output, '') from :after + 1) AS text, " +
                "char_length(coalesce(log_output, '')) AS length, log_epoch AS epoch FROM delivery_tasks WHERE id = :id",
        nativeQuery = true,
    )
    fun logSince(
        @Param("id") id: UUID,
        @Param("after") after: Int,
    ): LogSinceRow?

    /** A row of [logSince]. */
    interface LogSinceRow {
        val text: String
        val length: Int
        val epoch: Int
    }

    /** The whole log of task [id]; null when it has none, or the task is gone. */
    @Query(value = "SELECT log_output FROM delivery_tasks WHERE id = :id", nativeQuery = true)
    fun logOf(
        @Param("id") id: UUID,
    ): String?

    /** Whether task [id]'s log holds [text], answered by the database without handing the log over. */
    @Query(value = "SELECT coalesce(strpos(log_output, :text) > 0, false) FROM delivery_tasks WHERE id = :id", nativeQuery = true)
    fun logContains(
        @Param("id") id: UUID,
        @Param("text") text: String,
    ): Boolean?

    /**
     * The keys of organization [orgId]'s tasks that sit in one of [phases], in any of its projects, by key. Native, so it
     * reads across the projects: it names the organization itself.
     */
    @Query(
        value =
            "SELECT issue_key FROM delivery_tasks WHERE project_id IN (SELECT id FROM projects WHERE org_id = :orgId) " +
                "AND phase IN (:phases) ORDER BY issue_key",
        nativeQuery = true,
    )
    fun keysInPhasesOfOrganization(
        @Param("orgId") orgId: UUID,
        @Param("phases") phases: Collection<String>,
    ): List<String>

    /** The keys of project [projectId]'s tasks that sit in one of [phases], by key. Native: it names the project itself. */
    @Query(
        value = "SELECT issue_key FROM delivery_tasks WHERE project_id = :projectId AND phase IN (:phases) ORDER BY issue_key",
        nativeQuery = true,
    )
    fun keysInPhasesOfProject(
        @Param("projectId") projectId: UUID,
        @Param("phases") phases: Collection<String>,
    ): List<String>

    /**
     * How many tasks of project [projectId] have a phase running — or being prepared, which is RUNNING too. Native SQL, which no
     * tenant filters: archiving a project from the Projects page names it here, whatever project the request runs in.
     */
    @Query(value = "SELECT count(*) FROM delivery_tasks WHERE project_id = :projectId AND phase_status = 'RUNNING'", nativeQuery = true)
    fun countRunningInProject(
        @Param("projectId") projectId: UUID,
    ): Long

    /**
     * Per project of [projectIds] that has tasks: how many, and how many are not DONE — the Projects page. Native SQL naming
     * the projects, as [countRunningInProject].
     */
    @Query(
        value =
            "SELECT project_id AS project, count(*) AS total, count(*) FILTER (WHERE phase <> 'DONE') AS unfinished " +
                "FROM delivery_tasks WHERE project_id IN (:projectIds) GROUP BY project_id",
        nativeQuery = true,
    )
    fun countByProjectIdIn(
        @Param("projectIds") projectIds: Collection<UUID>,
    ): List<ProjectTaskCount>

    interface ProjectTaskCount {
        val project: UUID
        val total: Long
        val unfinished: Long
    }

    /** Records [at] as the task's last activity, leaving the log alone. */
    @Modifying
    @Transactional
    @Query(value = "UPDATE delivery_tasks SET last_activity_at = :at WHERE id = :id", nativeQuery = true)
    fun touchActivity(
        @Param("id") id: UUID,
        @Param("at") at: Instant,
    ): Int

    /**
     * Clears [email] (any case) as the operator — the owner — of organization [orgId]'s open tasks, archived projects'
     * included: they are leaving it, and the next person who acts on a task owns it ([DeliveryTask.claimOperator]). A DONE
     * task keeps the name as history. One statement across its projects, whatever project the caller works in: native, so
     * no tenant narrows it. Answers how many tasks it cleared.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        value = """
            UPDATE delivery_tasks SET operator_email = NULL, updated_at = :at
             WHERE project_id IN (SELECT id FROM projects WHERE org_id = :orgId)
               AND lower(trim(operator_email)) = lower(:email) AND phase <> 'DONE'
        """,
        nativeQuery = true,
    )
    fun clearOperatorInOrganization(
        @Param("orgId") orgId: UUID,
        @Param("email") email: String,
        @Param("at") at: Instant,
    ): Int
}
