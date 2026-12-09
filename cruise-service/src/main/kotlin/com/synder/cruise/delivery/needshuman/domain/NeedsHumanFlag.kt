package com.synder.cruise.delivery.needshuman.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A task Cruise stopped because it needs a person, and how that was settled. While a task has a flag nobody settled, its
 * autopilot and Cruise's own work on its pull requests wait ([com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService]).
 * Raised when it is: its creation time is when Cruise stopped. At most one unsettled flag of a [reason] and [repo] a task —
 * a unique index says so.
 */
@Entity
@Table(name = "needs_human_flags")
class NeedsHumanFlag(
    @Column(name = "task_id", nullable = false, updatable = false)
    val taskId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 40)
    val reason: NeedsHumanReason,
    /** What the card and the message say of it: a sentence or two, ending with a full stop. */
    @Column(nullable = false, updatable = false, columnDefinition = "text")
    val detail: String,
    /** Who or what raised it: the check's name, or the agent's. */
    @Column(name = "raised_by", nullable = false, updatable = false, length = 100)
    val raisedBy: String,
    /** The repository the reason is about; null for one about the whole task. */
    @Column(updatable = false, length = 255)
    val repo: String? = null,
    /** The pull request's number, when the reason is about one. */
    @Column(name = "pr_number", updatable = false)
    val prNumber: Int? = null,
    @Column(name = "cleared_at")
    var clearedAt: Instant? = null,
    /** Who settled it: a person's login, or Cruise. */
    @Column(name = "cleared_by", length = 255)
    var clearedBy: String? = null,
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    var decision: NeedsHumanDecision? = null,
    /** What the person who settled it wrote; null when they wrote nothing. */
    @Column(name = "decision_comment", columnDefinition = "text")
    var comment: String? = null,
) : ProjectScopedEntity() {
    val open: Boolean get() = clearedAt == null

    fun settle(
        decision: NeedsHumanDecision,
        by: String,
        comment: String?,
        at: Instant = Instant.now(),
    ) {
        this.decision = decision
        this.clearedBy = by
        this.comment = comment?.trim()?.ifEmpty { null }
        this.clearedAt = at
    }
}
