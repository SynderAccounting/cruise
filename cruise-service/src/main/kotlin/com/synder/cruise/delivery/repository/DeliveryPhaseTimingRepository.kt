package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

/**
 * Phase timings are written through [com.synder.cruise.delivery.domain.DeliveryTask.phaseTimings]; this reads them for many
 * tasks in one query, without loading the tasks.
 */
@Repository
interface DeliveryPhaseTimingRepository : JpaRepository<DeliveryPhaseTiming, UUID> {
    fun findByTaskIdIn(taskIds: Collection<UUID>): List<DeliveryPhaseTiming>
}
