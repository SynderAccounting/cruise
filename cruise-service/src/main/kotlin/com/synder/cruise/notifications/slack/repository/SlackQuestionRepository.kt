package com.synder.cruise.notifications.slack.repository

import com.synder.cruise.notifications.QuestionKind
import com.synder.cruise.notifications.slack.domain.SlackQuestion
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface SlackQuestionRepository : JpaRepository<SlackQuestion, UUID> {
    fun findFirstByRefIdOrderByAskedAtDesc(refId: UUID): SlackQuestion?

    fun findFirstByTaskIdAndKindOrderByAskedAtDesc(
        taskId: UUID,
        kind: QuestionKind,
    ): SlackQuestion?

    /** The [kind] questions of each of [taskIds], newest first, in one statement: the questions of a page of cards. */
    fun findByTaskIdInAndKindOrderByAskedAtDesc(
        taskIds: Collection<UUID>,
        kind: QuestionKind,
    ): List<SlackQuestion>

    /**
     * The question whose thread [threadTs] of [channelId] is, among the projects of organization [orgId]: native, since no project
     * is open yet when Slack's event arrives — and so it names the organization itself.
     */
    @Query(
        value =
            "SELECT q.project_id AS projectId, q.id AS questionId FROM slack_questions q JOIN projects p ON p.id = q.project_id " +
                "WHERE p.org_id = :orgId AND q.channel_id = :channelId AND q.message_ts = :threadTs",
        nativeQuery = true,
    )
    fun findTarget(
        @Param("orgId") orgId: UUID,
        @Param("channelId") channelId: String,
        @Param("threadTs") threadTs: String,
    ): SlackQuestionTarget?

    /** The latest question of [channelId] not answered yet, among the projects of organization [orgId]: native, as [findTarget]. */
    @Query(
        value =
            "SELECT q.project_id AS projectId, q.id AS questionId FROM slack_questions q JOIN projects p ON p.id = q.project_id " +
                "WHERE p.org_id = :orgId AND q.channel_id = :channelId AND q.answered_at IS NULL " +
                "ORDER BY q.asked_at DESC LIMIT 1",
        nativeQuery = true,
    )
    fun findOpenInChannel(
        @Param("orgId") orgId: UUID,
        @Param("channelId") channelId: String,
    ): SlackQuestionTarget?
}
