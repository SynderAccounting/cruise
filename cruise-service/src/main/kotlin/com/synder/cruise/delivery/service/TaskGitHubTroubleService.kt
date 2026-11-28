package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import java.time.Instant
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * A GitHub token that refused the task's work, kept ON the task.
 *
 * The failure mode this exists for is silent by nature. The owner's token opens the pull request, so when it
 * has no access the agent's `gh pr create` fails inside its own session, the phase ends "successfully" with
 * nothing on GitHub, and the only trace is a warn in the container log. Same for a push, and for the
 * portal's own calls: every one of them had a catch that logged and moved on. Now the reason lands on the
 * card, and work that could not be done at all fails its phase instead of pretending to be finished.
 *
 * Mirrors [TaskJiraStatusService]: [record] and [clear] mutate the task they are handed and the caller writes it through
 * [DeliveryTaskWriter] — all but the log line, which [TaskLog] writes at once — and [recordOn] is for a background pass
 * that holds no instance.
 */
@Service
class TaskGitHubTroubleService(
    private val taskWriter: DeliveryTaskWriter,
    private val taskLog: TaskLog,
) {
    /**
     * Records [detail] as the task's current GitHub-credential problem.
     *
     * @param failPhase true when the trouble stopped the phase's own work (a pull request that was never
     *   opened, a branch that was never pushed) — a phase that produced nothing must not read as done.
     *   False for monitor-side calls, where the phase is not what failed.
     */
    fun record(
        task: DeliveryTask,
        detail: String,
        failPhase: Boolean,
    ) {
        task.githubTokenError = detail
        task.githubTokenErrorAt = Instant.now()
        taskLog.append(task, "\n--- GITHUB TOKEN PROBLEM ---\n$detail\n---\n")
        if (failPhase) task.phaseStatus = PhaseStatus.FAILED
        logger.warn { "${task.issueKey}: GitHub token problem${if (failPhase) " (phase failed)" else ""}: $detail" }
    }

    /** The same for a caller that only has an id: recorded on the task as it is now. */
    fun recordOn(
        taskId: UUID,
        detail: String,
        failPhase: Boolean = false,
    ) {
        taskWriter.update(taskId) { record(it, detail, failPhase) }
    }

    /**
     * Forgets the recorded problem — on a fresh phase start and on a hand-over to a working token, so the
     * banner is about what is wrong NOW and not about a token somebody has since fixed.
     */
    fun clear(task: DeliveryTask) {
        task.githubTokenError = null
        task.githubTokenErrorAt = null
    }
}
