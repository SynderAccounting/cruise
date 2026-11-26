package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.DeliveryInsight
import com.synder.cruise.delivery.domain.DeliveryPhase
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface DeliveryInsightRepository : JpaRepository<DeliveryInsight, UUID> {
    fun existsByTaskIdAndPhaseAndSourceAndSummary(
        taskId: UUID,
        phase: DeliveryPhase,
        source: String,
        summary: String,
    ): Boolean
}
