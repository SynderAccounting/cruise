package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.docs.domain.ResearchConflict
import com.synder.cruise.delivery.docs.repository.ResearchConflictRepository
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.ResearchConflictsView
import com.synder.cruise.notifications.QuestionKind
import com.synder.cruise.notifications.slack.domain.SlackQuestion
import com.synder.cruise.notifications.slack.repository.SlackQuestionRepository
import java.time.Instant
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * The Research conflicts each card of a list shows, as [ResearchConflicts.cardInfo] answers it for one card: the conflicts of
 * every task whose Research waits for approval are read in one statement for the whole list, and the Slack questions that
 * asked about them in one more, only when a card shows conflicts.
 */
@Component
class ResearchConflictCards(
    private val repository: ResearchConflictRepository,
    private val slackQuestions: SlackQuestionRepository,
) {
    /** The conflicts each card of [tasks] shows, by the task's id — none for a card that shows none. */
    fun of(tasks: List<DeliveryTask>): Map<UUID, ResearchConflictsView> {
        val started = tasks.mapNotNull { task -> startOf(task)?.let { task.id!! to it } }.toMap()
        if (started.isEmpty()) return emptyMap()
        val rows = repository.findByTaskIdInOrderByCreatedAtDesc(started.keys)
        val rowsById = rows.associateBy { it.id }
        val questions by lazy(LazyThreadSafetyMode.NONE) {
            slackQuestions
                .findByTaskIdInAndKindOrderByAskedAtDesc(started.keys, QuestionKind.RESEARCH)
                .distinctBy { it.taskId }
                .associateBy { it.taskId }
        }
        // Newest first: a task's first row is its latest.
        return rows
            .distinctBy { it.taskId }
            .mapNotNull { row ->
                view(row, started.getValue(row.taskId)) { questionOf(row, questions[row.taskId]) { id -> rowsById[id] } }
                    ?.let { row.taskId to it }
            }.toMap()
    }

    companion object {
        /**
         * When [task]'s Research, waiting for approval, started; null when its card shows no conflicts: another phase or state,
         * or no start on the clock — a Full rework clears it.
         */
        fun startOf(task: DeliveryTask): Instant? {
            if (task.id == null || task.phase != DeliveryPhase.RESEARCH || task.phaseStatus != PhaseStatus.WAITING_APPROVAL) return null
            return task.phaseTimings.find { it.phase == DeliveryPhase.RESEARCH }?.startedAt
        }

        /**
         * The card's view of [latest], its task's latest row, asked in Slack by what [slack] answers. Null for a row from before
         * [started], the start of the run that waits now: it belongs to the run Request Changes or a Full rework replaced.
         */
        fun view(
            latest: ResearchConflict,
            started: Instant,
            slack: () -> SlackQuestion?,
        ): ResearchConflictsView? {
            val at = latest.createdAt ?: return null
            if (at.isBefore(started)) return null
            val question = slack()
            return ResearchConflictsView(
                conflicts = latest.conflicts.lines().filter { it.isNotBlank() },
                foundBy = latest.foundBy,
                askedAt = latest.jiraPostedAt ?: at,
                asked = latest.asked,
                posted = latest.jiraCommentId != null,
                jiraError = latest.jiraError,
                askedInSlack = question != null,
                answer = question?.answerText,
                answeredBy = question?.answeredBy,
                answeredAt = question?.answeredAt,
            )
        }

        /**
         * The Slack question [row]'s conflicts were asked by: [question], the task's last Research question, when it was asked for
         * [row] or for an earlier row naming the very same conflicts — a rerun asks nothing new, and its row takes the question
         * over. [rowOf] finds a row by its id.
         */
        fun questionOf(
            row: ResearchConflict,
            question: SlackQuestion?,
            rowOf: (UUID) -> ResearchConflict?,
        ): SlackQuestion? {
            if (question == null) return null
            if (question.refId == row.id) return question
            return question.takeIf { rowOf(question.refId)?.conflicts == row.conflicts }
        }
    }
}
