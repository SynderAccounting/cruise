package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.Instant
import java.util.UUID

/**
 * One question a QA agent asked on a task (a NEED_CLARIFICATION verdict), and what came of it.
 *
 * The question is posted on the Jira issue as a bot comment; [questionPostedAt] is Jira's own clock for
 * that comment and the baseline later comments are compared against, so the portal's and Jira's clocks never
 * have to agree. [askedAt] is the fallback baseline when the post failed ([questionCommentId] null).
 *
 * Answered by the first human comment newer than the baseline: [answeredAt] / [answeredBy] name it, and
 * [answerComments] holds every such comment at detection time (see [QaClarificationComments]).
 */
@Entity
@Table(
    name = "delivery_qa_clarifications",
    uniqueConstraints = [UniqueConstraint(columnNames = ["task_id", "round_no"])],
)
class QaClarification(
    @Column(name = "task_id", nullable = false)
    val taskId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val phase: DeliveryPhase,
    @Column(name = "round_no", nullable = false)
    val round: Int,
    @Column(nullable = false, columnDefinition = "text")
    val question: String,
    @Column(name = "asked_at", nullable = false)
    val askedAt: Instant,
    @Column(name = "question_comment_id", length = 32)
    var questionCommentId: String? = null,
    @Column(name = "question_posted_at")
    var questionPostedAt: Instant? = null,
    @Column(name = "answered_at")
    var answeredAt: Instant? = null,
    @Column(name = "answered_by", length = 200)
    var answeredBy: String? = null,
    @Column(name = "answer_comments", columnDefinition = "text")
    var answerComments: String? = null,
) : ProjectScopedEntity() {
    /** The clock later comments are compared against. */
    val baseline: Instant
        get() = questionPostedAt ?: askedAt
}
