package com.synder.cruise.delivery.needshuman.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.dto.DeliveryTaskResponse
import com.synder.cruise.delivery.needshuman.dto.NeedsHumanRequest
import com.synder.cruise.delivery.needshuman.service.NeedsHumanDecisionsService
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.TaskActionGuard
import jakarta.validation.Valid
import java.util.UUID
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The card's answer to a task Cruise stopped for a person ([NeedsHumanDecisionsService]): Continue with Cruise, by whoever may act on
 * the task, and Take over, by whoever may close it at its phase. Each answers the task as the card reads it.
 */
@RestController
@RequestMapping("/api/delivery/{id}/needs-human")
class NeedsHumanController(
    private val needsHumanDecisionsService: NeedsHumanDecisionsService,
    private val deliveryService: DeliveryService,
    private val actionGuard: TaskActionGuard,
) {
    @PostMapping("/continue")
    @Audited(action = "continue with Cruise", module = "delivery")
    fun continueWithCruise(
        @PathVariable id: UUID,
        @Valid @RequestBody request: NeedsHumanRequest,
        authentication: Authentication,
    ): DeliveryTaskResponse {
        actionGuard.requireMayActOn(id)
        needsHumanDecisionsService.continueWithCruise(id, authentication.name, request.comment)
        return deliveryService.getById(id)
    }

    @PostMapping("/take-over")
    @Audited(action = "take a task over from Cruise", module = "delivery")
    fun takeOver(
        @PathVariable id: UUID,
        @Valid @RequestBody request: NeedsHumanRequest,
        authentication: Authentication,
    ): DeliveryTaskResponse {
        actionGuard.requireMayActInProject()
        needsHumanDecisionsService.takeOver(id, authentication.name, request.comment)
        return deliveryService.getById(id)
    }
}
