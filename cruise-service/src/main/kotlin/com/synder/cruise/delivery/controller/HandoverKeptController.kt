package com.synder.cruise.delivery.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.dto.DeliveryTaskResponse
import com.synder.cruise.delivery.dto.HandoverKeptRequest
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.HandoverKeptService
import com.synder.cruise.delivery.service.TaskActionGuard
import java.util.UUID
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The card's decision on a QA hand-over field Cruise left as a person wrote it on the Jira issue ([HandoverKeptService]):
 * `{"replace": true}` writes Cruise's version over it, `{"replace": false}` keeps it. Whoever may act on the task decides;
 * answers the task as the card reads it.
 */
@RestController
@RequestMapping("/api/delivery/{id}/handover/kept")
class HandoverKeptController(
    private val handoverKeptService: HandoverKeptService,
    private val deliveryService: DeliveryService,
    private val actionGuard: TaskActionGuard,
) {
    @PostMapping("/{field}")
    @Audited(action = "decide a kept QA hand-over field", module = "delivery")
    fun decide(
        @PathVariable id: UUID,
        @PathVariable field: String,
        @RequestBody request: HandoverKeptRequest,
        authentication: Authentication,
    ): DeliveryTaskResponse {
        actionGuard.requireMayActOn(id)
        val named = HandoverField.entries.firstOrNull { it.name == field } ?: throw IllegalArgumentException("Unknown field: ${field.take(40)}")
        val replace = requireNotNull(request.replace) { "replace is true or false" }
        handoverKeptService.decide(id, named, replace, authentication.name)
        return deliveryService.getById(id)
    }
}
