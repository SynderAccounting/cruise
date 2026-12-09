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
import com.synder.cruise.notifications.slack.decision.DecisionModal
import com.synder.cruise.notifications.slack.decision.service.SlackDecisionsService
import com.synder.cruise.notifications.slack.service.SlackEventRouterService
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyMap
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.http.ResponseEntity

/**
 * The Slack endpoints find the organization the URL names and its Slack project before anything is read, and run the
 * rest as that project: the signature is checked with that organization's secret, the modal opened with its token, the
 * submission handed over with its target.
 */
@Suppress("UNCHECKED_CAST")
private fun <T> anyOfClass(type: Class<T>): T = ArgumentMatchers.any(type) as T

private fun eqUuid(value: UUID): UUID = ArgumentMatchers.eq(value) ?: value

private fun anyJson(): JsonNode = anyOfClass(JsonNode::class.java)

class SlackControllerTest {
    private val credentials: CredentialResolver = mock(CredentialResolver::class.java)
    private val slack: SlackClient = mock(SlackClient::class.java)
    private val slackTaskService: SlackTaskService = mock(SlackTaskService::class.java)
    private val targets: SlackTargets = mock(SlackTargets::class.java)
    private val slackEventRouterService: SlackEventRouterService = mock(SlackEventRouterService::class.java)
    private val slackDecisionsService: SlackDecisionsService = mock(SlackDecisionsService::class.java)
    private val controller =
        SlackController(
            credentials,
            slack,
            slackTaskService,
            ObjectMapper(),
            targets,
            slackEventRouterService,
            SlackEventDeliveries(),
            slackDecisionsService,
        )

    private val acmeProject = UUID.randomUUID()
    private val acme = SlackTarget("Acme", acmeProject, "Web", Tenant(UUID.randomUUID(), acmeProject, "acme-web"))
    private val secretsReadAs = mutableListOf<Tenant?>()

    /** Acme's Slack app: its signing secret, read only as Acme's Slack project. */
    private fun acmeSecret(secret: String = "acme-secret") {
        `when`(targets.resolve("acme")).thenReturn(acme)
        `when`(credentials.resolveOrNull(IntegrationKeys.SLACK_SIGNING_SECRET)).thenAnswer {
            secretsReadAs += TenantContext.get()
            secret.takeIf { TenantContext.get() == acme.tenant }
        }
    }

    /** No answer tells a stranger which organizations exist: a URL with no target is refused as a bad signature is. */
    @Test
    fun `an unknown organization, or one with no live project, is 401 like a bad signature, before anything is read`() {
        `when`(targets.resolve("nobody-here")).thenReturn(null)
        acmeSecret()
        val body = "trigger_id=t1"
        val (ts, sig) = signed("acme-secret", body)
        val (_, forged) = signed("not-the-secret", body)

        val unknown = controller.command("nobody-here", ts, sig, body)
        val badSignature = controller.command("acme", ts, forged, body)

        assertThat(unknown.statusCode.value()).isEqualTo(401)
        assertThat(controller.interactive("nobody-here", ts, sig, body).statusCode.value()).isEqualTo(401)
        assertThat(unknown.statusCode).isEqualTo(badSignature.statusCode)
        assertThat(unknown.body).isNull()
        assertThat(badSignature.body).isNull()
        assertThat(secretsReadAs).describedAs("only Acme's secret, for the forged request").containsExactly(acme.tenant)
        verifyNoInteractions(slack, slackTaskService)
    }

    @Test
    fun `a command signed with the organization's secret opens the modal as its Slack project`() {
        acmeSecret()
        val modalOpenedAs = mutableListOf<Tenant?>()
        doAnswer {
            modalOpenedAs += TenantContext.get()
            null
        }.`when`(slack).openModal(anyString(), anyMap())
        val body = "trigger_id=t1&text=" + URLEncoder.encode("Fix export", StandardCharsets.UTF_8)
        val (ts, sig) = signed("acme-secret", body)

        val response = controller.command("acme", ts, sig, body)

        assertThat(response.statusCode.value()).isEqualTo(200)
        assertThat(secretsReadAs).containsExactly(acme.tenant)
        assertThat(modalOpenedAs).containsExactly(acme.tenant)
        assertThat(TenantContext.get()).isNull()
    }

    @Test
    fun `a request signed with another organization's secret is 401`() {
        acmeSecret()
        val body = "trigger_id=t1"
        val (ts, sig) = signed("globex-secret", body)

        assertThat(controller.command("acme", ts, sig, body).statusCode.value()).isEqualTo(401)
        assertThat(controller.interactive("acme", ts, sig, "payload=%7B%7D").statusCode.value()).isEqualTo(401)
        verify(slack, never()).openModal(anyString(), anyMap())
        verifyNoInteractions(slackTaskService)
    }

    @Test
    fun `a command with no trigger is 400, as before`() {
        acmeSecret()
        val body = "text=hi"
        val (ts, sig) = signed("acme-secret", body)

        assertThat(controller.command("acme", ts, sig, body).statusCode.value()).isEqualTo(400)
    }

    @Test
    fun `Slack's URL check is answered with its challenge, once the signature holds`() {
        acmeSecret()
        val body = """{"type":"url_verification","challenge":"c-123"}"""
        val (ts, sig) = signed("acme-secret", body)
        val (_, forged) = signed("not-the-secret", body)

        val response = controller.events("acme", ts, sig, null, body)

        assertThat(response.statusCode.value()).isEqualTo(200)
        assertThat(response.body).isEqualTo(mapOf("challenge" to "c-123"))
        assertThat(controller.events("acme", ts, forged, null, body).statusCode.value()).isEqualTo(401)
        assertThat(controller.events("nobody-here", ts, sig, null, body).statusCode.value()).isEqualTo(401)
        verifyNoInteractions(slackEventRouterService)
    }

    @Test
    fun `a message event goes to the answers as the organization's, and a retry of it is dropped`() {
        acmeSecret()
        val body = """{"type":"event_callback","event":{"type":"message","channel":"G1","user":"U1","text":"yes","ts":"2.0","thread_ts":"1.0"}}"""
        val (ts, sig) = signed("acme-secret", body)

        assertThat(controller.events("acme", ts, sig, null, body).statusCode.value()).isEqualTo(200)
        assertThat(controller.events("acme", ts, sig, "1", body).statusCode.value()).isEqualTo(200)

        verify(slackEventRouterService, times(1)).onEvent(eqUuid(acme.tenant.orgId), anyJson())
    }

    /** Slack sends an event again when it heard no answer in time, the first delivery handled or not: it is handled once. */
    @Test
    fun `an event Slack sends again is handed to the answers once`() {
        acmeSecret()
        val body = reply(eventId = "Ev01")
        val (ts, sig) = signed("acme-secret", body)

        assertThat(controller.events("acme", ts, sig, null, body).statusCode.value()).isEqualTo(200)
        assertThat(controller.events("acme", ts, sig, "1", body).statusCode.value()).isEqualTo(200)
        assertThat(controller.events("acme", ts, sig, "2", body).statusCode.value()).isEqualTo(200)

        verify(slackEventRouterService, times(1)).onEvent(eqUuid(acme.tenant.orgId), anyJson())
    }

    /**
     * Every retry used to be dropped, as if the first delivery had been handled; when it never reached the portal (down for
     * a deploy, say), the reply was lost. The first delivery of an event that arrives is handled, a retry included.
     */
    @Test
    fun `a retry of an event that never arrived before is handed to the answers, once`() {
        acmeSecret()
        val body = reply(eventId = "Ev02")
        val (ts, sig) = signed("acme-secret", body)

        assertThat(controller.events("acme", ts, sig, "1", body).statusCode.value()).isEqualTo(200)
        assertThat(controller.events("acme", ts, sig, "2", body).statusCode.value()).isEqualTo(200)

        verify(slackEventRouterService, times(1)).onEvent(eqUuid(acme.tenant.orgId), anyJson())
    }

    /** An event whose hand-over failed is answered with the error, and Slack's next delivery of it is handled. */
    @Test
    fun `an event whose hand-over failed is handed over again when Slack sends it again`() {
        acmeSecret()
        val body = reply(eventId = "Ev03")
        val (ts, sig) = signed("acme-secret", body)
        doThrow(IllegalStateException("no thread to run it on"))
            .doNothing()
            .`when`(slackEventRouterService)
            .onEvent(eqUuid(acme.tenant.orgId), anyJson())

        assertThatThrownBy { controller.events("acme", ts, sig, null, body) }.isInstanceOf(IllegalStateException::class.java)
        assertThat(controller.events("acme", ts, sig, "1", body).statusCode.value()).isEqualTo(200)

        verify(slackEventRouterService, times(2)).onEvent(eqUuid(acme.tenant.orgId), anyJson())
    }

    /** Slack's body of event [eventId]: a reply in a thread of a task channel. */
    private fun reply(eventId: String): String =
        """{"type":"event_callback","event_id":"$eventId","event":""" +
            """{"type":"message","channel":"G1","user":"U1","text":"yes","ts":"2.0","thread_ts":"1.0"}}"""

    @Test
    fun `a submission is handed over with the organization's target`() {
        acmeSecret()
        val payload =
            """
            {"type":"view_submission","user":{"id":"U1"},"view":{"callback_id":"${SlackModalBuilder.CALLBACK_ID}","state":{"values":{
              "${SlackModalBuilder.BLOCK_TITLE}":{"${SlackModalBuilder.ACTION_TITLE}":{"value":" Fix export "}},
              "${SlackModalBuilder.BLOCK_DESCRIPTION}":{"${SlackModalBuilder.ACTION_DESCRIPTION}":{"value":"It crashes"}}
            }}}}
            """.trimIndent()
        val body = "payload=" + URLEncoder.encode(payload, StandardCharsets.UTF_8)
        val (ts, sig) = signed("acme-secret", body)

        val handedOverAs = mutableListOf<Tenant?>()
        doAnswer {
            handedOverAs += TenantContext.get()
            null
        }.`when`(slackTaskService).handleSubmission(acme, "U1", "Fix export", "It crashes", false)

        val response = controller.interactive("acme", ts, sig, body)

        assertThat(response.statusCode.value()).isEqualTo(200)
        verify(slackTaskService).handleSubmission(acme, "U1", "Fix export", "It crashes", false)
        // `@Async` carries the caller's tenant: handed over as anything else, the task would be written there.
        assertThat(handedOverAs).describedAs("the tenant the submission is handed over as").containsExactly(acme.tenant)
        assertThat(TenantContext.get()).isNull()
    }

    @Test
    fun `the decision button opens its form, and a decision sent keeps the form open when Slack is to say why`() {
        acmeSecret()
        val button = """{"type":"block_actions","user":{"id":"U1"},"trigger_id":"t1","actions":[{"action_id":"post-decision","value":"x"}]}"""
        val form = """{"type":"view_submission","user":{"id":"U1"},"view":{"callback_id":"${DecisionModal.CALLBACK_ID}"}}"""
        `when`(slackDecisionsService.isButton(anyJson())).thenReturn(true)
        val why = mapOf("response_action" to "errors", "errors" to mapOf(DecisionModal.BLOCK to "Write the decision first."))
        `when`(slackDecisionsService.submit(eqUuid(acme.tenant.orgId), anyJson())).thenReturn(why)

        val pressed = interact(button)
        val sent = interact(form)

        assertThat(pressed.statusCode.value()).isEqualTo(200)
        verify(slackDecisionsService).open(eqUuid(acme.tenant.orgId), anyJson())
        assertThat(sent.body).isEqualTo(why)
        verifyNoInteractions(slackTaskService)
    }

    private fun interact(payload: String): ResponseEntity<Any> {
        val body = "payload=" + URLEncoder.encode(payload, StandardCharsets.UTF_8)
        val (ts, sig) = signed("acme-secret", body)
        return controller.interactive("acme", ts, sig, body)
    }

    /** Slack's own signature of [body] with [secret], now. */
    private fun signed(
        secret: String,
        body: String,
    ): Pair<String, String> {
        val ts = (System.currentTimeMillis() / 1000).toString()
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }
        return ts to "v0=" + mac.doFinal("v0:$ts:$body".toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
