package com.synder.cruise.delivery.docs.domain

import com.synder.cruise.delivery.docs.ResearchConflicts
import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * The conflicts one Research run named between its task's sources ([ResearchConflicts]), and the Jira comment that asked
 * about them. A row per run that named any — none for a run that found none.
 */
@Entity
@Table(name = "research_conflicts")
class ResearchConflict(
    @Column(name = "task_id", nullable = false, updatable = false)
    val taskId: UUID,
    /** The `Conflict:` lines, one a line — prefixed `[repo]` when the task has several repositories. */
    @Column(nullable = false, updatable = false, columnDefinition = "text")
    val conflicts: String,
    /** Who ran the Research: `local`, or the external agent's name. */
    @Column(name = "found_by", nullable = false, updatable = false, length = 100)
    val foundBy: String,
    /** Whom the Jira comment asked — "the assignee (Name)", "the reporter"; null when nobody could be mentioned. */
    @Column(length = 255)
    var asked: String? = null,
    @Column(name = "jira_comment_id", length = 32)
    var jiraCommentId: String? = null,
    @Column(name = "jira_posted_at")
    var jiraPostedAt: Instant? = null,
    /** Why the comment was not posted; null when it was. */
    @Column(name = "jira_error", columnDefinition = "text")
    var jiraError: String? = null,
) : ProjectScopedEntity()
