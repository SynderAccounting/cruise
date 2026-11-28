package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask

/** What [DeliveryService.closeAsDone] did: the task as written, the phase it left, and what it stopped. */
internal data class ClosedAsDone(
    val task: DeliveryTask,
    val from: DeliveryPhase,
    val stopped: List<String>,
)
