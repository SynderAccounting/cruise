package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.util.UUID

/**
 * An acceptance bug of a task made in Cruise (a task with no Jira issue) — what a Jira task's bug sub-issue is
 * to it: its key ([bugKey], the project's next task key), its title and text, and where its fix stands ([status], the
 * bug-status map's word, "Open" until a fix starts). The bug-fix flow fixes it as it fixes a Jira bug.
 */
@Entity
@Table(name = "task_bugs")
class TaskBug(
    @Column(name = "task_id", nullable = false)
    val taskId: UUID,
    @Column(name = "bug_key", nullable = false, length = 20)
    val bugKey: String,
    @Column(nullable = false, length = 500)
    var summary: String,
    @Column(columnDefinition = "text")
    var description: String? = null,
    @Column(nullable = false, length = 50)
    var status: String = OPEN,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val source: TaskBugSource,
    @Column(name = "reported_by", length = 200)
    val reportedBy: String? = null,
) : ProjectScopedEntity() {
    companion object {
        const val OPEN = "Open"
    }
}
