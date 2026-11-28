package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.DeliveryBugFixFeedback
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface DeliveryBugFixFeedbackRepository : JpaRepository<DeliveryBugFixFeedback, UUID> {
    fun findByBugFixIdOrderByCreatedAtAsc(bugFixId: UUID): List<DeliveryBugFixFeedback>
}
