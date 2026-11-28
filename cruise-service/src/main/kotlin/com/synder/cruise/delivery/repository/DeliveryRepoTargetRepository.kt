package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

/**
 * Targets are normally reached through [com.synder.cruise.delivery.domain.DeliveryTask.repoTargets],
 * whose mapping has neither `orphanRemoval` nor a REMOVE cascade — dropping an element leaves the row
 * behind. This exists so a repo that leaves a task can actually be deleted.
 */
@Repository
interface DeliveryRepoTargetRepository : JpaRepository<DeliveryRepoTarget, UUID>
