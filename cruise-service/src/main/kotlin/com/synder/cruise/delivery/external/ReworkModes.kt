package com.synder.cruise.delivery.external

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionMode
import com.synder.cruise.delivery.dto.AgentFeedback
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.dto.PreviousRequest
import com.synder.cruise.delivery.service.PhaseGuidance
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * What a re-queued external run is told: the [ExecutionMode] it runs in and what its [AgentFeedback] says.
 *
 * Pure, and in one place, because every way work goes back to an agent — a phase start, Request Changes, a Full
 * rework, a retry, a round of review fixes — asks the same questions, and the answer must not depend on which of
 * them asked.
 */
object ReworkModes {
    /** How many earlier requests travel as context — the newest ones; the rest stay on the card. */
    const val PREVIOUS_LIMIT = 10

    /**
     * IMPLEMENT's mode, read off the repositories it is about to work on. A discarded attempt wins: that branch has to
     * be started over whatever else the run carries. A change request amends what is there, and so does a brief handed
     * to a phase whose pull request already exists — the Jira-rework path restarts IMPLEMENT with one.
     */
    fun forImplement(
        targets: List<DeliveryRepoTarget>,
        guidanceKind: PhaseGuidance.Kind?,
    ): ExecutionMode =
        when {
            targets.any { it.attemptDiscarded } -> ExecutionMode.FULL_REWORK
            guidanceKind == PhaseGuidance.Kind.CHANGES -> ExecutionMode.REQUEST_CHANGES
            guidanceKind == PhaseGuidance.Kind.BRIEF && targets.any { it.prUrl != null } -> ExecutionMode.REQUEST_CHANGES
            else -> ExecutionMode.INITIAL
        }

    /**
     * An analysis phase's mode. The relaunch a Full rework makes of the phase it restarts from starts that document
     * over — its previous version was thrown away with the attempt; a change request revises it; a brief starts it.
     */
    fun forAnalysis(
        fullReworkRelaunch: Boolean,
        guidanceKind: PhaseGuidance.Kind?,
    ): ExecutionMode =
        when {
            fullReworkRelaunch -> ExecutionMode.FULL_REWORK
            guidanceKind == PhaseGuidance.Kind.CHANGES -> ExecutionMode.REQUEST_CHANGES
            else -> ExecutionMode.INITIAL
        }

    /** Whose words a request is: a person on the portal, or a text a phase start was handed. */
    fun sourceOf(guidanceKind: PhaseGuidance.Kind?): FeedbackSource =
        if (guidanceKind == PhaseGuidance.Kind.BRIEF) FeedbackSource.BRIEF else FeedbackSource.OPERATOR

    /**
     * The task's change requests, newest first and capped — `feedback.previous`. [current] is the request this run
     * carries: the feedback history already holds it (Request Changes records it before dispatching), and handing it
     * over twice would read as two requests.
     */
    fun previousRequests(
        task: DeliveryTask,
        current: String?,
    ): List<PreviousRequest> {
        val history = task.feedbackHistory.sortedByDescending { it.createdAt }.toMutableList()
        if (current != null) {
            val own = history.indexOfFirst { it.phase == task.phase && it.comment == current }
            if (own >= 0) history.removeAt(own)
        }
        return history.take(PREVIOUS_LIMIT).map {
            PreviousRequest(phase = it.phase.name, text = it.comment, author = it.author, requestedAt = it.createdAt)
        }
    }

    /**
     * A round of pull-request comments' watermark, as the run keeps it ([com.synder.cruise.delivery.domain.PhaseExecution.payloadGuidance]):
     * the ids of the comments the pull request had when the round was queued, [commentIds], and how many there were. Its
     * result marks those comments handled and moves the repository's count to theirs, so a comment that came in during the
     * round is still new afterwards.
     */
    fun watermark(
        mapper: ObjectMapper,
        commentIds: List<Long>,
    ): String = mapper.writeValueAsString(mapOf("totalComments" to commentIds.size, "commentIds" to commentIds))

    /** How many comments [watermark] kept, or 0 — also for a run that kept none, or JSON that no longer parses. */
    fun watermarkOf(
        mapper: ObjectMapper,
        kept: String?,
    ): Int = runCatching { mapper.readTree(kept ?: "{}").path("totalComments").asInt(0) }.getOrDefault(0)

    /**
     * The ids [watermark] kept; null for a round queued before the ids were kept, which has only its count, for a run that
     * kept none, and for JSON that no longer parses.
     */
    fun commentIdsOf(
        mapper: ObjectMapper,
        kept: String?,
    ): List<Long>? {
        if (kept == null) return null
        val ids = runCatching { mapper.readTree(kept).path("commentIds") }.getOrNull() ?: return null
        return if (ids.isArray) ids.map { it.asLong() } else null
    }

    fun encode(
        mapper: ObjectMapper,
        feedback: AgentFeedback?,
    ): String? = feedback?.let { mapper.writeValueAsString(it) }

    /** A stored request, or null — also for JSON that no longer parses: the run is still worth handing out without it. */
    fun decode(
        mapper: ObjectMapper,
        json: String?,
    ): AgentFeedback? {
        if (json.isNullOrBlank()) return null
        return try {
            mapper.readValue(json, AgentFeedback::class.java)
        } catch (e: Exception) {
            logger.warn { "external: a stored feedback payload does not parse — the run goes out without it: ${e.message}" }
            null
        }
    }
}
