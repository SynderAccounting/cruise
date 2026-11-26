package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryBugFix
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

interface DeliveryBugFixRepository : JpaRepository<DeliveryBugFix, UUID> {
    fun findByTaskId(taskId: UUID): List<DeliveryBugFix>

    fun findByTaskIdAndBugKey(
        taskId: UUID,
        bugKey: String,
    ): DeliveryBugFix?

    /**
     * Next bug waiting to be fixed (serialized draining): the one waiting longest. A fix that could not start is saved back
     * to PENDING, which sends it to the end — it no longer comes first every time and keeps the others waiting.
     */
    fun findFirstByStatusOrderByUpdatedAtAsc(status: BugFixStatus): DeliveryBugFix?

    fun findByStatus(status: BugFixStatus): List<DeliveryBugFix>

    /** The ids alone: a fix row carries its whole session log and its pull requests, and a scan of them needs neither. */
    @Query("select b.id from DeliveryBugFix b where b.status in :statuses")
    fun findIdsByStatusIn(
        @Param("statuses") statuses: Collection<BugFixStatus>,
    ): List<UUID>

    /**
     * The bug keys of the fixes that may still run a session in their worktree: those in [statuses], and any with a pull
     * request still open, whatever its own status — the watchdog leaves a fix FAILED while its pull requests wait, and their
     * review and CI rounds still run. The keys alone, for the same reason as [findIdsByStatusIn].
     */
    @Query(
        "select distinct b.bugKey from DeliveryBugFix b left join b.prs p " +
            "where b.status in :statuses or (p.merged = false and p.closed = false)",
    )
    fun findLiveBugKeys(
        @Param("statuses") statuses: Collection<BugFixStatus>,
    ): List<String>

    /** Is a fix session currently running? (serialization guard) */
    fun existsByStatus(status: BugFixStatus): Boolean

    /**
     * Adds [text] to the end of fix [id]'s log — a statement on the row, the way [DeliveryTaskRepository.appendLog] keeps a
     * task's: a log carried by saves was only ever as current as the copy saved, and a session's output, written a chunk at
     * a time, went whenever something that had loaded the fix before saved it after. [at] is the row's last write, as any
     * save's would be: the idle watchdog reads a running fix's progress off it, and the queue its wait.
     */
    @Modifying
    @Transactional
    @Query(
        value = "UPDATE delivery_bug_fixes SET log_output = COALESCE(log_output, '') || :text, updated_at = :at WHERE id = :id",
        nativeQuery = true,
    )
    fun appendLog(
        @Param("id") id: UUID,
        @Param("text") text: String,
        @Param("at") at: Instant,
    ): Int

    /**
     * How many bug fixes of project [projectId] have a session running. Native SQL, which no tenant filters, as
     * [DeliveryTaskRepository.countRunningInProject].
     */
    @Query(value = "SELECT count(*) FROM delivery_bug_fixes WHERE project_id = :projectId AND status = 'RUNNING'", nativeQuery = true)
    fun countRunningInProject(
        @Param("projectId") projectId: UUID,
    ): Long
}
