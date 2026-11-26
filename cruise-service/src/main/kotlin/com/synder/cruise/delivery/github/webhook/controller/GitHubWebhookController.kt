package com.synder.cruise.delivery.github.webhook.controller

import com.synder.cruise.delivery.github.webhook.service.GitHubWebhooksService
import com.synder.cruise.delivery.github.webhook.service.WebhookStatus
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The GitHub App's webhook. `POST /api/github/webhook` is public — GitHub signs what it sends, and
 * [GitHubWebhooksService] takes nothing unsigned; `GET /api/github/webhook/status` is the open project's managers'.
 */
@RestController
@RequestMapping("/api/github/webhook")
class GitHubWebhookController(
    private val gitHubWebhooksService: GitHubWebhooksService,
) {
    @PostMapping
    fun receive(
        @RequestHeader("X-GitHub-Event", required = false) event: String?,
        @RequestHeader("X-GitHub-Delivery", required = false) deliveryId: String?,
        @RequestHeader("X-Hub-Signature-256", required = false) signature: String?,
        @RequestBody(required = false) body: ByteArray?,
    ): ResponseEntity<Map<String, Any>> =
        when (val outcome = gitHubWebhooksService.receive(event, deliveryId, signature, body ?: ByteArray(0))) {
            GitHubWebhooksService.Outcome.NotSetUp ->
                ResponseEntity.status(HttpStatus.NOT_FOUND).body(mapOf("message" to "GitHub webhooks are not set up on this portal"))
            GitHubWebhooksService.Outcome.BadSignature ->
                ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(mapOf("message" to "The signature does not match"))
            GitHubWebhooksService.Outcome.Incomplete ->
                ResponseEntity.badRequest().body(mapOf("message" to "X-GitHub-Event and X-GitHub-Delivery are required"))
            GitHubWebhooksService.Outcome.Duplicate -> ResponseEntity.ok(mapOf("status" to "duplicate"))
            is GitHubWebhooksService.Outcome.Taken -> ResponseEntity.status(HttpStatus.ACCEPTED).body(mapOf("projects" to outcome.projects))
        }

    @GetMapping("/status")
    @PreAuthorize("hasRole('MANAGER')")
    fun status(): WebhookStatus = gitHubWebhooksService.statusForProject()
}
