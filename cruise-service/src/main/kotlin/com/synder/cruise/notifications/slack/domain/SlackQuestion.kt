package com.synder.cruise.notifications.slack.domain

import com.synder.cruise.notifications.QuestionKind
import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A question Cruise posted in a task's Slack channel, and its answer: the first human reply in the thread of the message
 * [channelId]/[messageTs]. [refId] is the row the question belongs to — the Research conflicts' or the QA round's.
 */
@Entity
@Table(name = "slack_questions")
class SlackQuestion(
    @Column(name = "task_id", nullable = false, updatable = false)
    val taskId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 30)
    val kind: QuestionKind,
    @Column(name = "ref_id", nullable = false, updatable = false)
    val refId: UUID,
    @Column(name = "channel_id", nullable = false, updatable = false, length = 32)
    val channelId: String,
    @Column(name = "message_ts", nullable = false, updatable = false, length = 32)
    val messageTs: String,
    @Column(name = "asked_at", nullable = false, updatable = false)
    val askedAt: Instant = Instant.now(),
    @Column(name = "answered_at")
    var answeredAt: Instant? = null,
    /** The answerer's email when Slack shows it, else their name. */
    @Column(name = "answered_by")
    var answeredBy: String? = null,
    @Column(name = "answer_text", columnDefinition = "text")
    var answerText: String? = null,
) : ProjectScopedEntity()
