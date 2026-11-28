package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A task's link to an item of a tracker: the GitHub issue a GitHub task reports to ([primary]),
 * or a further item about the same work — a GitHub issue of a Jira task's, the Jira issue of a GitHub task's.
 * A Jira task's own issue is its key and has no row here.
 *
 * [externalId] names the item as its tracker does — `org/repo#123` for a GitHub issue, `ACME-1502` for a Jira issue — and an
 * item belongs to one task of a project. [state] is what the item was when last read ([stateCheckedAt]).
 */
@Entity
@Table(name = "task_links")
class TaskLink(
    @Column(name = "task_id", nullable = false)
    var taskId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val provider: LinkProvider,
    @Column(name = "external_id", nullable = false, length = 200)
    val externalId: String,
    @Column(length = 500)
    val url: String? = null,
    @Column(name = "is_primary", nullable = false)
    var primary: Boolean = false,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var state: LinkState = LinkState.OPEN,
    @Column(name = "state_checked_at")
    var stateCheckedAt: Instant? = null,
    @Column(name = "linked_by", length = 200)
    val linkedBy: String? = null,
) : ProjectScopedEntity()
