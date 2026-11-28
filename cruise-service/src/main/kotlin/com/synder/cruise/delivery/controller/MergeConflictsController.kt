package com.synder.cruise.delivery.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.dto.MergeConflictsRequest
import com.synder.cruise.delivery.dto.MergeConflictsResponse
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.MergeConflictService
import com.synder.cruise.delivery.service.TaskActionGuard
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The Repositories card's Merge conflicts action — one endpoint with one service behind it, kept out of
 * [DeliveryController], which is already the widest file in the package.
 */
@RestController
@RequestMapping("/api/delivery")
class MergeConflictsController(
    private val mergeConflictService: MergeConflictService,
    private val deliveryService: DeliveryService,
    private val actionGuard: TaskActionGuard,
) {
    /**
     * Merges the base branch into [MergeConflictsRequest.repo]'s pull request, the base winning every conflict: a local
     * session, or a round for the agent that owns the pull request. A refusal is a 409 with the reason.
     */
    @PostMapping("/{id}/merge-conflicts")
    @Audited(action = "merge conflicts", module = "delivery")
    fun mergeConflicts(
        @PathVariable id: UUID,
        @RequestBody body: MergeConflictsRequest,
    ): ResponseEntity<MergeConflictsResponse> {
        actionGuard.requireMayActOn(id)
        val outcome = mergeConflictService.start(id, body.repo)
        return ResponseEntity.ok(
            MergeConflictsResponse(started = outcome.started, message = outcome.message, task = deliveryService.getById(id)),
        )
    }
}
