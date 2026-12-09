package com.synder.cruise.delivery.needshuman.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.util.UUID

/**
 * The files a pull request changed when Cruise took them as its baseline ([com.synder.cruise.delivery.needshuman.service.PrGrowthGuard]),
 * those the project leaves out not among them. A pull request's latest row is its baseline: a look reads its [fileCount]
 * alone, a stop for its growth its [files] too, to name the new ones.
 */
@Entity
@Table(name = "pr_file_baselines")
class PrFileBaseline(
    @Column(name = "task_id", nullable = false, updatable = false)
    val taskId: UUID,
    @Column(nullable = false, updatable = false, length = 255)
    val repo: String,
    @Column(name = "pr_number", nullable = false, updatable = false)
    val prNumber: Int,
    /** The files, one a line. */
    @Column(nullable = false, updatable = false, columnDefinition = "text")
    val files: String,
    @Column(name = "file_count", nullable = false, updatable = false)
    val fileCount: Int,
    @Enumerated(EnumType.STRING)
    @Column(name = "taken_when", nullable = false, updatable = false, length = 30)
    val takenWhen: BaselineMoment,
) : ProjectScopedEntity() {
    fun fileList(): List<String> = files.lines().filter { it.isNotBlank() }
}
