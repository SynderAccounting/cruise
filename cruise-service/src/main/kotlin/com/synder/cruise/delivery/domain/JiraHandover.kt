package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.DynamicUpdate

/**
 * One attempt at the QA hand-over of a task: the run that, once REVIEW is approved, works out the Jira fields Settings names
 * — Notes for QA, Migration config — from the ticket and the final pull requests, writes them, and only then lets the task
 * move on ([com.synder.cruise.delivery.service.JiraHandoverService]). Every approval, Retry or fill-in by hand is an
 * attempt of its own, so what was asked, made and written stays on record after a retry; the task itself carries none of
 * it. At most one attempt of a task is [JiraHandoverState.RUNNING] — a unique index says so.
 *
 * Not the QA agent's hand-over to people ([DeliveryTask.qaHandedOverAt]), which is another thing altogether.
 */
@Entity
@Table(name = "jira_handovers")
@DynamicUpdate
class JiraHandover(
    @Column(name = "task_id", nullable = false, updatable = false)
    val taskId: UUID,
    /** The phase it hands over from: REVIEW, or IMPLEMENT on a task whose phases have no REVIEW. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    val phase: DeliveryPhase,
    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_kind", nullable = false, updatable = false, length = 30)
    val trigger: JiraHandoverTrigger,
    /** Who approved, or "autopilot". */
    @Column(name = "requested_by", nullable = false, updatable = false)
    val requestedBy: String,
    /** Who works the texts out — "local session", "agent mac-1", "any agent", "x@y.com by hand" — or did. */
    @Column(name = "worked_by")
    var workedBy: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var state: JiraHandoverState = JiraHandoverState.RUNNING,
    /** The Notes for QA text it made — written, or refused by Jira; null when the field is off or nothing was made. */
    @Column(name = "qa_notes", columnDefinition = "text")
    var qaNotes: String? = null,
    /** The Migration config text it made. */
    @Column(name = "migration_config", columnDefinition = "text")
    var migrationConfig: String? = null,
    /** Notes for QA held a person's text on the issue, so [qaNotes] was kept here for the card rather than written. */
    @Column(name = "qa_notes_kept", nullable = false)
    var qaNotesKept: Boolean = false,
    /** Migration config held a person's text on the issue, so [migrationConfig] was kept here for the card rather than written. */
    @Column(name = "migration_config_kept", nullable = false)
    var migrationConfigKept: Boolean = false,
    /** Why it failed; null otherwise. */
    @Column(columnDefinition = "text")
    var error: String? = null,
    @Column(name = "started_at", nullable = false, updatable = false)
    val startedAt: Instant = Instant.now(),
    /** When the fields were written, or the attempt failed. */
    @Column(name = "finished_at")
    var finishedAt: Instant? = null,
) : ProjectScopedEntity() {
    /** Ends this running attempt as FAILED for [reason], keeping texts it made, if any, for a fill-in by hand. */
    fun fail(
        reason: String,
        at: Instant = Instant.now(),
    ) {
        state = JiraHandoverState.FAILED
        error = reason
        finishedAt = at
    }

    /**
     * Ends this running attempt as WRITTEN: [notes] and [migration] are what is now on the issue, but for a field it kept as a
     * person wrote it ([notesKept], [migrationKept]) — that text is Cruise's own, kept for the card.
     */
    fun written(
        notes: String?,
        migration: String?,
        by: String,
        notesKept: Boolean = false,
        migrationKept: Boolean = false,
        at: Instant = Instant.now(),
    ) {
        state = JiraHandoverState.WRITTEN
        qaNotes = notes
        migrationConfig = migration
        qaNotesKept = notesKept
        migrationConfigKept = migrationKept
        workedBy = by
        error = null
        finishedAt = at
    }
}
