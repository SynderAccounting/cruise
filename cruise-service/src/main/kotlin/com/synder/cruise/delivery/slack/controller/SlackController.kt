package com.synder.cruise.delivery.slack.controller

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.slack.SlackEventDeliveries
import com.synder.cruise.delivery.slack.SlackModalBuilder
import com.synder.cruise.delivery.slack.SlackTarget
import com.synder.cruise.delivery.slack.SlackTargets
import com.synder.cruise.delivery.slack.service.SlackTaskService
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.integration.slack.SlackSignatureVerifier
import com.synder.cruise.notifications.slack.decision.DecisionModal
import com.synder.cruise.notifications.slack.decision.service.SlackDecisionsService
import com.synder.cruise.notifications.slack.service.SlackEventRouterService
import com.synder.cruise.tenancy.TenantContext
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The Slack app of an organization: its slash command opens the "create a task" modal, the modal's submission creates the
 * task, the decision button of a task's pinned status posts a decision to Jira ([SlackDecisionsService]), and its events bring what people write to Cruise ([SlackEventRouterService]): replies that answer its questions, requests for a
 * task's status. The request URL
 * names the organization (`/api/slack/{orgSlug}/command`, `/interactive`, `/events`); its Slack project
 * ([SlackTargets]) is found before anything else is read, and everything after — the signature check with the
 * organization's secret, the modal with its token, the submission — runs as that project. A URL that names no
 * organization serves nothing.
 *
 * A request with no target — an unknown organization, one that is not ACTIVE, or one with no live project — answers as a
 * bad signature does, 401 with no body, so the URL tells a stranger nothing of which organizations exist; the reason is
 * logged ([SlackTargets.resolve]).
 */
@RestController
@RequestMapping("/api/slack")
class SlackController(
    private val credentialResolver: CredentialResolver,
    private val slackClient: SlackClient,
    private val slackTaskService: SlackTaskService,
    private val objectMapper: ObjectMapper,
    private val targets: SlackTargets,
    private val slackEventRouterService: SlackEventRouterService,
    private val eventDeliveries: SlackEventDeliveries,
    /** "Post decision to Jira" on a task's pinned status. Null only in tests: no such button is answered. */
    private val slackDecisionsService: SlackDecisionsService? = null,
) {
    private fun verify(
        ts: String?,
        sig: String?,
        body: String,
    ): Boolean {
        if (ts == null || sig == null) return false
        val secret = credentialResolver.resolveOrNull(IntegrationKeys.SLACK_SIGNING_SECRET) ?: return false
        return SlackSignatureVerifier.isValid(secret, ts, body, sig, System.currentTimeMillis() / 1000)
    }

    private fun form(body: String): Map<String, String> =
        body.split("&").filter { it.contains("=") }.associate {
            val (k, v) = it.split("=", limit = 2)
            URLDecoder.decode(k, StandardCharsets.UTF_8) to URLDecoder.decode(v, StandardCharsets.UTF_8)
        }

    /** The organization [orgSlug]'s request, run as its Slack project; 401, as a bad signature, when it has none ([SlackTargets.resolve]). */
    private fun asTarget(
        orgSlug: String,
        handle: (SlackTarget) -> ResponseEntity<Any>,
    ): ResponseEntity<Any> {
        val target = targets.resolve(orgSlug) ?: return ResponseEntity.status(401).build()
        return TenantContext.run(target.tenant) { handle(target) }
    }

    @PostMapping("/{orgSlug}/command")
    fun command(
        @PathVariable orgSlug: String,
        @RequestHeader("X-Slack-Request-Timestamp", required = false) ts: String?,
        @RequestHeader("X-Slack-Signature", required = false) sig: String?,
        @RequestBody body: String,
    ): ResponseEntity<Any> = asTarget(orgSlug) { openModal(ts, sig, body) }

    @PostMapping("/{orgSlug}/interactive")
    fun interactive(
        @PathVariable orgSlug: String,
        @RequestHeader("X-Slack-Request-Timestamp", required = false) ts: String?,
        @RequestHeader("X-Slack-Signature", required = false) sig: String?,
        @RequestBody body: String,
    ): ResponseEntity<Any> = asTarget(orgSlug) { target -> submit(target, ts, sig, body) }

    /**
     * Slack's Events API: the URL check answered with its challenge; an event handed to [SlackEventRouterService] and answered at once, as
     * Slack wants within three seconds. Each event is handed over once ([handOverOnce]), however often Slack sends it.
     */
    @PostMapping("/{orgSlug}/events")
    fun events(
        @PathVariable orgSlug: String,
        @RequestHeader("X-Slack-Request-Timestamp", required = false) ts: String?,
        @RequestHeader("X-Slack-Signature", required = false) sig: String?,
        @RequestHeader("X-Slack-Retry-Num", required = false) retry: String?,
        @RequestBody body: String,
    ): ResponseEntity<Any> =
        asTarget(orgSlug) { target ->
            if (!verify(ts, sig, body)) return@asTarget ResponseEntity.status(401).build()
            val payload = objectMapper.readTree(body)
            when (payload["type"]?.asText()) {
                "url_verification" -> ResponseEntity.ok(mapOf("challenge" to payload["challenge"]?.asText().orEmpty()))
                "event_callback" -> {
                    payload["event"]?.let { event ->
                        handOverOnce(target, payload["event_id"]?.asText()?.takeIf { it.isNotBlank() }, retried = retry != null, event)
                    }
                    ResponseEntity.ok().build()
                }
                else -> ResponseEntity.ok().build()
            }
        }

    /**
     * Hands [event] to [SlackEventRouterService] on its first delivery only ([SlackEventDeliveries]). Slack sends an event again
     * when it heard no answer in time, whether or not the delivery before was handled: the first that reaches the portal is
     * handled, a retry of one that never got here included. One whose hand-over fails is forgotten, so Slack's next delivery
     * of it is handled. An event with no [eventId] cannot be told apart from its retries: only a delivery that is no retry is
     * handled.
     */
    private fun handOverOnce(
        target: SlackTarget,
        eventId: String?,
        retried: Boolean,
        event: JsonNode,
    ) {
        val orgId = target.tenant.orgId
        val first = if (eventId == null) !retried else eventDeliveries.firstDelivery(orgId, eventId)
        if (!first) return
        try {
            slackEventRouterService.onEvent(orgId, event)
        } catch (e: Exception) {
            eventId?.let { eventDeliveries.forget(orgId, it) }
            throw e
        }
    }

    private fun openModal(
        ts: String?,
        sig: String?,
        body: String,
    ): ResponseEntity<Any> {
        if (!verify(ts, sig, body)) return ResponseEntity.status(401).build()
        val f = form(body)
        val triggerId = f["trigger_id"] ?: return ResponseEntity.badRequest().build()
        slackClient.openModal(triggerId, SlackModalBuilder.createTaskView(prefillTitle = f["text"]))
        return ResponseEntity.ok().build()
    }

    private fun submit(
        target: SlackTarget,
        ts: String?,
        sig: String?,
        body: String,
    ): ResponseEntity<Any> {
        if (!verify(ts, sig, body)) return ResponseEntity.status(401).build()
        val payloadJson = form(body)["payload"] ?: return ResponseEntity.ok().build()
        val payload = objectMapper.readTree(payloadJson)
        val orgId = target.tenant.orgId
        if (slackDecisionsService != null && payload["type"]?.asText() == "block_actions" && slackDecisionsService.isButton(payload)) {
            slackDecisionsService.open(orgId, payload)
            return ResponseEntity.ok().build()
        }
        if (slackDecisionsService != null &&
            payload["type"]?.asText() == "view_submission" &&
            payload["view"]?.get("callback_id")?.asText() == DecisionModal.CALLBACK_ID
        ) {
            return slackDecisionsService.submit(orgId, payload)?.let { ResponseEntity.ok(it as Any) } ?: ResponseEntity.ok().build()
        }
        if (payload["type"]?.asText() == "view_submission" &&
            payload["view"]?.get("callback_id")?.asText() == SlackModalBuilder.CALLBACK_ID
        ) {
            val values = payload["view"]?.get("state")?.get("values") ?: return ResponseEntity.ok().build()
            val title =
                values[SlackModalBuilder.BLOCK_TITLE]
                    ?.get(SlackModalBuilder.ACTION_TITLE)
                    ?.get("value")
                    ?.asText()
                    ?.trim()
            val description =
                values[SlackModalBuilder.BLOCK_DESCRIPTION]
                    ?.get(
                        SlackModalBuilder.ACTION_DESCRIPTION,
                    )?.get("value")
                    ?.asText()
                    ?.trim()
                    .orEmpty()
            val startImmediately =
                values[SlackModalBuilder.BLOCK_START]
                    ?.get(SlackModalBuilder.ACTION_START)
                    ?.get("selected_options")
                    ?.any { it["value"]?.asText() == "start" } ?: false
            val userId = payload["user"]?.get("id")?.asText()
            if (title.isNullOrBlank() || userId.isNullOrBlank()) return ResponseEntity.ok().build()
            slackTaskService.handleSubmission(target, userId, title, description, startImmediately)
        }
        return ResponseEntity.ok().build()
    }
}
