package com.synder.cruise.notifications.slack.repository

import com.synder.cruise.delivery.domain.DeliveryTask
import java.util.UUID
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param

/** Tasks found across an organization's live projects — by key or by id — for a person who asks Cruise about one in Slack. */
interface TaskKeyRepository : Repository<DeliveryTask, UUID> {
    /**
     * The tasks keyed [issueKey] (case aside) among the live projects of organization [orgId], the newest first: native, since
     * no project is open yet when Slack's event arrives — and so it names the organization itself.
     */
    @Query(
        value =
            "SELECT t.project_id AS projectId, t.id AS taskId FROM delivery_tasks t JOIN projects p ON p.id = t.project_id " +
                "WHERE p.org_id = :orgId AND p.archived_at IS NULL AND upper(t.issue_key) = upper(:issueKey) ORDER BY t.created_at DESC",
        nativeQuery = true,
    )
    fun findByKey(
        @Param("orgId") orgId: UUID,
        @Param("issueKey") issueKey: String,
    ): List<TaskTarget>

    /** Task [taskId] when it is one of organization [orgId]'s live projects: native, as [findByKey]. */
    @Query(
        value =
            "SELECT t.project_id AS projectId, t.id AS taskId FROM delivery_tasks t JOIN projects p ON p.id = t.project_id " +
                "WHERE p.org_id = :orgId AND p.archived_at IS NULL AND t.id = :taskId",
        nativeQuery = true,
    )
    fun findTargetById(
        @Param("orgId") orgId: UUID,
        @Param("taskId") taskId: UUID,
    ): TaskTarget?
}
