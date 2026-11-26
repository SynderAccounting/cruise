package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.JoinColumn
import jakarta.persistence.OneToMany
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.DynamicUpdate
import org.hibernate.annotations.OnDelete
import org.hibernate.annotations.OnDeleteAction

/**
 * One automated fix attempt for a single QA bug (a Jira Bug/Acceptance Bug sub-task of a delivery task).
 * Owns the Claude session (keyed by [sessionKey], separate from the parent task's phase session) and
 * one [DeliveryBugFixPr] per repo the fix touched.
 *
 * Written only through [com.synder.cruise.delivery.service.DeliveryBugFixWriter], and `@DynamicUpdate` for the same
 * reason as [DeliveryTask]: a change writes the columns it changed and no others. The log is never set on the entity —
 * [com.synder.cruise.delivery.repository.DeliveryBugFixRepository.appendLog] adds to it on the row.
 */
@Entity
@Table(name = "delivery_bug_fixes")
@DynamicUpdate
class DeliveryBugFix(
    @Column(name = "task_id", nullable = false)
    val taskId: UUID,
    @Column(name = "bug_key", nullable = false, length = 20)
    val bugKey: String,
    @Column(name = "bug_summary", length = 500)
    var bugSummary: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: BugFixStatus = BugFixStatus.PENDING,
    @Column(name = "session_key", nullable = false)
    val sessionKey: UUID = UUID.randomUUID(),
    @Column(name = "log_output", columnDefinition = "text")
    var logOutput: String? = null,
    /** When the fix first started running (bug moved to "In Progress"). */
    @Column(name = "started_at")
    var startedAt: Instant? = null,
    /** When the fix's PR(s) merged and the bug fix completed. */
    @Column(name = "merged_at")
    var mergedAt: Instant? = null,
    /** Idle-watchdog auto-restart counter for a hung fix session; reset to 0 on real progress. */
    @Column(name = "watchdog_restarts", nullable = false)
    var watchdogRestarts: Int = 0,
    /** How many times QA sent this bug back after a merged fix; each rework re-runs the fix on a -rN branch. */
    @Column(name = "rework_count", nullable = false)
    var reworkCount: Int = 0,
    /**
     * The card's copy of the fix report the session wrote (docs/{bugKey}/fix-report.md), captured at PR-open; null if none.
     * The file itself goes where Settings → Files says — see BugFixReports.
     */
    @Column(name = "fix_report", columnDefinition = "text")
    var fixReport: String? = null,
    /**
     * The fix's pull requests, read with it — for reading only. Each row is written through its own repository: a save of a
     * fix used to carry these along as they were when the fix was loaded, and undid whatever the monitor had recorded on
     * them since.
     */
    @OneToMany(fetch = FetchType.EAGER)
    @JoinColumn(name = "bug_fix_id", insertable = false, updatable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    var prs: MutableList<DeliveryBugFixPr> = mutableListOf(),
) : ProjectScopedEntity() {
    fun isTerminal(): Boolean = status == BugFixStatus.MERGED || status == BugFixStatus.FAILED
}
