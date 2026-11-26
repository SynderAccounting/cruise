package com.synder.cruise.delivery.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.dto.CloseTaskRequest
import com.synder.cruise.delivery.dto.CloseTaskResponse
import com.synder.cruise.delivery.dto.PullRequestMergeResponse
import com.synder.cruise.delivery.service.CloseByRole
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.PullRequestMergeService
import com.synder.cruise.delivery.service.TaskActionGuard
import com.synder.cruise.delivery.service.TaskCloseService
import jakarta.validation.Valid
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Merge on the task's Pull requests card and Close as done in its header's ⋯ — kept out of [DeliveryController], already the
 * widest file of the package. Every refusal is answered `{message, code}` with the reason.
 */
@RestController
@RequestMapping("/api/delivery")
class TaskActionsController(
    private val pullRequestMergeService: PullRequestMergeService,
    private val taskCloseService: TaskCloseService,
    private val deliveryService: DeliveryService,
    private val actionGuard: TaskActionGuard,
) {
    /** Merges one repository's pull request: the project's Lead, from Review approved until Done, under their own GitHub token. */
    @PostMapping("/{id}/repos/{repo}/merge")
    @Audited(action = "merge pull request", module = "delivery")
    fun mergeOne(
        @PathVariable id: UUID,
        @PathVariable repo: String,
    ): ResponseEntity<PullRequestMergeResponse> {
        actionGuard.requireMayActOn(id)
        val result = pullRequestMergeService.mergeOne(id, repo)
        return ResponseEntity.ok(PullRequestMergeResponse(results = listOf(result), task = deliveryService.getById(id)))
    }

    /** Merges every ready pull request of the task, one after another; the answer says per repository what became of it. */
    @PostMapping("/{id}/merge")
    @Audited(action = "merge pull requests", module = "delivery")
    fun mergeAll(
        @PathVariable id: UUID,
    ): ResponseEntity<PullRequestMergeResponse> {
        actionGuard.requireMayActOn(id)
        val results = pullRequestMergeService.mergeAll(id)
        return ResponseEntity.ok(PullRequestMergeResponse(results = results, task = deliveryService.getById(id)))
    }

    /**
     * Close as done: whatever runs is stopped and the task goes to Done from its phase, by whoever the project lets ([CloseByRole]
     * at its phase) — somebody with no project role never.
     */
    @PostMapping("/{id}/close")
    @Audited(action = "close task as done", module = "delivery")
    fun close(
        @PathVariable id: UUID,
        @Valid @RequestBody request: CloseTaskRequest,
    ): ResponseEntity<CloseTaskResponse> {
        actionGuard.requireMayActInProject()
        val outcome = taskCloseService.close(id, request)
        return ResponseEntity.ok(CloseTaskResponse(task = deliveryService.getById(id), done = outcome.done, warnings = outcome.warnings))
    }
}
