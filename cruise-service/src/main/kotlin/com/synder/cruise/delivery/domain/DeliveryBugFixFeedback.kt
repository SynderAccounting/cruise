package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.util.UUID

/** One feedback entry on a QA bug fix: a portal request-changes comment (HUMAN) or GitHub review activity (GITHUB). */
@Entity
@Table(name = "delivery_bug_fix_feedback")
class DeliveryBugFixFeedback(
    @Column(name = "bug_fix_id", nullable = false)
    val bugFixId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val source: BugFixFeedbackSource,
    @Column(length = 200)
    val author: String? = null,
    @Column(nullable = false, columnDefinition = "text")
    val comment: String,
) : ProjectScopedEntity()
