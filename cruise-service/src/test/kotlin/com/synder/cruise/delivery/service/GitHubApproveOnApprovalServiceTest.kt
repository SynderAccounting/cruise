package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.sourceSettingsOf
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.service.Membership
import com.synder.cruise.tenancy.service.ProjectAccess
import com.synder.cruise.tenancy.service.ProjectStanding
import com.synder.cruise.tenancy.service.TenantAccessService
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`

/**
 * Approve on GitHub when Review is approved, against a GitHub of our own: the approval goes out under the approver's saved
 * token — never the portal's — as a review with the event APPROVE and no body; each pull request answers for itself in
 * the task's log; nothing at all happens for an approver the setting does not cover; and the approval, once on GitHub,
 * counts as theirs without becoming a comment for the review monitor to answer.
 */
class GitHubApproveOnApprovalServiceTest {
    /** One request GitHub got: its method, path, Authorization header and body. */
    private data class Request(
        val method: String,
        val path: String,
        val authorization: String?,
        val body: String,
    )

    private val requests = CopyOnWriteArrayList<Request>()

    /** Pull request number → what GitHub answers the approval with, when it refuses it: status and body. */
    private val refusals = ConcurrentHashMap<Int, Pair<Int, String>>()

    /** Pull request number → its author and whether it is merged / its state. */
    private val pulls = ConcurrentHashMap<Int, Triple<String, Boolean, String>>()

    /** Pull request number → the reviews GitHub has recorded on it, as its listing answers them. */
    private val reviews = ConcurrentHashMap<Int, MutableList<Map<String, Any>>>()

    /** Token → the account it belongs to. */
    private val accounts = mapOf("Bearer tok-dan" to "dan-gh", "Bearer portal-token" to "cruise-bot")

    private val mapper = ObjectMapper()

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            createContext("/") { exchange -> answer(exchange) }
            start()
        }

    private fun answer(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        val authorization = exchange.requestHeaders.getFirst("Authorization")
        requests += Request(exchange.requestMethod, path, authorization, exchange.requestBody.readAllBytes().decodeToString())
        val number =
            PULL
                .find(path)
                ?.groupValues
                ?.get(1)
                ?.toInt()
        when {
            path == "/user" -> exchange.reply(200, mapper.writeValueAsString(mapOf("login" to accounts[authorization])))
            number == null -> exchange.reply(404, """{"message":"Not Found"}""")
            path.endsWith("/reviews") && exchange.requestMethod == "POST" -> {
                val refused = refusals[number]
                if (refused != null) {
                    exchange.reply(refused.first, refused.second)
                } else {
                    // An APPROVE without a body is recorded with an empty one, as GitHub records it.
                    val review = mapOf("id" to 900 + number, "user" to mapOf("login" to accounts[authorization]), "state" to "APPROVED", "body" to "")
                    reviews.getOrPut(number) { CopyOnWriteArrayList() } += review + ("submitted_at" to "2026-10-28T10:00:00Z")
                    exchange.reply(200, mapper.writeValueAsString(review))
                }
            }
            path.endsWith("/reviews") -> exchange.reply(200, mapper.writeValueAsString(reviews[number].orEmpty()))
            path.endsWith("/comments") -> exchange.reply(200, "[]")
            else -> {
                val (author, merged, state) = pulls[number] ?: Triple("cruise-bot", false, "open")
                val pr =
                    mapOf(
                        "number" to number,
                        "title" to "ACME-9",
                        "state" to state,
                        "merged" to merged,
                        "head" to mapOf("ref" to "ACME-9-AI"),
                        "base" to mapOf("ref" to "production"),
                        "user" to mapOf("login" to author),
                        "assignees" to emptyList<Any>(),
                    )
                exchange.reply(200, mapper.writeValueAsString(pr))
            }
        }
    }

    private fun HttpExchange.reply(
        status: Int,
        body: String,
    ) {
        val bytes = body.toByteArray()
        responseHeaders.add("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private val credentials = mock(CredentialResolver::class.java)

    private val gitHub =
        GitHubClient(
            credentials,
            mapper,
            unguardedHttp(),
            sourceSettingsOf(
                ExampleSources.values +
                    (
                        SourceSettingKeys.GIT to
                            ExampleSources.values
                                .getValue(SourceSettingKeys.GIT)
                                .replace("https://api.github.com", "http://127.0.0.1:${server.address.port}")
                    ),
            ),
        )

    private val settings = mock(DeliverySettingsResolver::class.java)
    private val access = mock(TenantAccessService::class.java)
    private val tokens = mock(UserTokenService::class.java)
    private val taskLog = taskLogSpy()
    private val audit = mock(AuditLogRepository::class.java)

    private val acme = withId(Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE))
    private val web = withId(Project(orgId = acme.id!!, key = "web", name = "Web", storageKey = "acme-web"))
    private val api = withId(Project(orgId = acme.id!!, key = "api", name = "API", storageKey = "acme-api"))

    private val approvals =
        GitHubApproveOnApprovalService(
            settings,
            access,
            tokens,
            gitHub,
            taskLog,
            audit,
            Tenancy({ emptyList() }, { id -> Tenant(acme.id!!, id) }),
        )

    /** ACME-9 of web, just approved out of REVIEW, with a pull request in core and one in ui. */
    private val task =
        withId(DeliveryTask(issueKey = "ACME-9", phase = DeliveryPhase.PREPARATION, phaseStatus = PhaseStatus.WAITING_APPROVAL)).apply {
            projectId = web.id
            repoTargets += DeliveryRepoTarget(taskId = id!!, repo = "core", branch = "ACME-9-AI", prUrl = "https://github.com/acme-gh/core/pull/12")
            repoTargets += DeliveryRepoTarget(taskId = id!!, repo = "ui", branch = "ACME-9-AI", prUrl = "https://github.com/acme-gh/ui/pull/3")
            repoTargets += DeliveryRepoTarget(taskId = id!!, repo = "docs", branch = "ACME-9-AI")
        }

    private fun <T : BaseEntity> withId(entity: T): T {
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(entity, UUID.randomUUID())
        return entity
    }

    /** [email] in Acme, holding [roles] in web — and QA in api, which must not count for a task of web. */
    private fun person(
        email: String,
        vararg roles: String,
        manager: Boolean = false,
    ) {
        val membership =
            Membership(
                organization = acme,
                member = OrgMember(orgId = acme.id!!, userId = UUID.randomUUID(), role = if (manager) Role(name = Roles.MANAGER) else null),
                projects = listOf(ProjectAccess(web, roles.toSet()), ProjectAccess(api, setOf(Roles.DEVELOPER))),
            )
        membership.projects.forEach { `when`(access.standingIn(email, it.project.id!!)).thenReturn(ProjectStanding(membership, it)) }
    }

    private fun savedToken(
        email: String,
        token: String?,
    ) {
        `when`(tokens.githubTokenFor(ArgumentMatchers.eq(email) ?: email, ArgumentMatchers.any())).thenReturn(token)
    }

    private fun enabled(
        email: String,
        value: Boolean,
    ) {
        `when`(tokens.isEnabled(email)).thenReturn(value)
    }

    private fun approvalPosts() = requests.filter { it.method == "POST" }

    private fun log(): List<String> = taskLog.appendedTo(task).flatMap { it.lines() }.filter { it.isNotBlank() }

    private fun auditRows(): List<AuditLog> =
        mockingDetails(audit).invocations.filter { it.method.name == "save" }.map { it.arguments[0] as AuditLog }

    @BeforeEach
    fun setUp() {
        `when`(settings.getList(DeliverySettingKeys.GITHUB_APPROVE_PHASES, emptyList())).thenReturn(listOf("REVIEW", "TESTING"))
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-gh")
        `when`(credentials.resolve(IntegrationKeys.GITHUB_TOKEN)).thenReturn("portal-token")
        person("dan@acme.example", Roles.DEVELOPER)
        savedToken("dan@acme.example", "tok-dan")
        enabled("dan@acme.example", true)
    }

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    @Test
    fun `with no phase named nothing reaches GitHub and nothing is said`() {
        `when`(settings.getList(DeliverySettingKeys.GITHUB_APPROVE_PHASES, emptyList())).thenReturn(emptyList())

        approvals.approve(task, "dan@acme.example", DeliveryPhase.REVIEW)

        assertThat(requests).isEmpty()
        assertThat(log()).isEmpty()
        assertThat(auditRows()).isEmpty()
    }

    /** The project names Review and Testing: approving Implement posts nothing, approving Testing posts like Review does. */
    @Test
    fun `only the phases the project names are approved on GitHub`() {
        approvals.approve(task, "dan@acme.example", DeliveryPhase.IMPLEMENT)

        assertThat(requests).isEmpty()
        assertThat(log()).isEmpty()

        approvals.approve(task, "dan@acme.example", DeliveryPhase.TESTING)

        assertThat(approvalPosts()).hasSize(2)
        assertThat(log()).containsExactly("Approved core#12 on GitHub as dan-gh", "Approved ui#3 on GitHub as dan-gh")
    }

    @Test
    fun `a developer's approval goes to each pull request as an APPROVE under their own token`() {
        approvals.approve(task, "dan@acme.example", DeliveryPhase.REVIEW)

        val posts = approvalPosts()
        assertThat(posts.map { it.path }).containsExactly("/repos/acme-gh/core/pulls/12/reviews", "/repos/acme-gh/ui/pulls/3/reviews")
        assertThat(posts.map { it.authorization }).describedAs("the approver's token, never the portal's").containsOnly("Bearer tok-dan")
        posts.forEach { assertThat(mapper.readTree(it.body)).isEqualTo(mapper.readTree("""{"event":"APPROVE"}""")) }
        assertThat(requests.filter { it.method == "GET" }.map { it.authorization })
            .describedAs("whether a pull request is open is read as the portal")
            .containsOnly("Bearer portal-token")
        assertThat(log()).containsExactly("Approved core#12 on GitHub as dan-gh", "Approved ui#3 on GitHub as dan-gh")
        val row = auditRows().single()
        assertThat(row.username).isEqualTo("dan@acme.example")
        assertThat(row.action).isEqualTo(GitHubApproveOnApprovalService.AUDIT_ACTION)
        assertThat(row.outcome).isEqualTo(AuditOutcome.SUCCESS)
        assertThat(row.orgId).isEqualTo(acme.id)
        assertThat(row.projectId).isEqualTo(web.id)
        assertThat(row.details).contains("ACME-9: approved on GitHub core#12, ui#3")
    }

    /** The approval goes under the token the approver saved for the task's project. */
    @Test
    fun `the approval goes under the token saved for the task's project`() {
        `when`(tokens.githubTokenFor(ArgumentMatchers.eq("dan@acme.example") ?: "", ArgumentMatchers.eq(web.id) ?: web.id))
            .thenReturn("tok-dan-web")

        approvals.approve(task, "dan@acme.example", DeliveryPhase.REVIEW)

        assertThat(approvalPosts().map { it.authorization }).containsOnly("Bearer tok-dan-web")
    }

    @Test
    fun `a lead's approval goes out too`() {
        person("lea@acme.example", Roles.LEAD)
        savedToken("lea@acme.example", "tok-dan")
        enabled("lea@acme.example", true)

        approvals.approve(task, "lea@acme.example", DeliveryPhase.REVIEW)

        assertThat(approvalPosts()).hasSize(2)
    }

    /** A project manager has everything a lead has in the project. */
    @Test
    fun `a project manager's approval goes out too`() {
        person("pia@acme.example", Roles.PROJECT_MANAGER)
        savedToken("pia@acme.example", "tok-pia")
        enabled("pia@acme.example", true)

        approvals.approve(task, "pia@acme.example", DeliveryPhase.REVIEW)

        assertThat(approvalPosts()).hasSize(2)
    }

    @Test
    fun `an approver who is neither developer nor lead in the task's project gets nothing posted and nothing said`() {
        person("qa@acme.example", Roles.QA)
        savedToken("qa@acme.example", "tok-dan")
        person("boss@acme.example", manager = true)
        savedToken("boss@acme.example", "tok-dan")

        approvals.approve(task, "qa@acme.example", DeliveryPhase.REVIEW)
        approvals.approve(task, "boss@acme.example", DeliveryPhase.REVIEW)
        approvals.approve(task, "stranger@elsewhere.example", DeliveryPhase.REVIEW)

        assertThat(requests).isEmpty()
        assertThat(log()).isEmpty()
        assertThat(auditRows()).isEmpty()
    }

    @Test
    fun `an approver with no GitHub token saved is told where to save one, per pull request`() {
        savedToken("dan@acme.example", null)

        approvals.approve(task, "dan@acme.example", DeliveryPhase.REVIEW)

        assertThat(approvalPosts()).isEmpty()
        assertThat(log()).containsExactly(
            "GitHub approval not posted for core#12: you have no GitHub token saved for Web — save one in My profile → GitHub tokens",
            "GitHub approval not posted for ui#3: you have no GitHub token saved for Web — save one in My profile → GitHub tokens",
        )
        assertThat(auditRows().single().outcome).isEqualTo(AuditOutcome.FAILURE)
    }

    /** Disabling an account does not clear its saved token — checked fresh at posting time, not only when it was saved. */
    @Test
    fun `an approver whose account is disabled gets nothing posted, per pull request`() {
        enabled("dan@acme.example", false)

        approvals.approve(task, "dan@acme.example", DeliveryPhase.REVIEW)

        assertThat(approvalPosts()).isEmpty()
        assertThat(log()).containsExactly(
            "GitHub approval not posted for core#12: your account is disabled",
            "GitHub approval not posted for ui#3: your account is disabled",
        )
        assertThat(auditRows().single().outcome).isEqualTo(AuditOutcome.FAILURE)
    }

    /** GitHub refuses an approval of your own pull request; the approver is told so, and the other one is approved. */
    @Test
    fun `a pull request the approver opened is not approved, and says why — the other one is`() {
        pulls[12] = Triple("dan-gh", false, "open")
        refusals[12] = 422 to """{"message":"Unprocessable Entity","errors":["Can not approve your own pull request"]}"""

        approvals.approve(task, "dan@acme.example", DeliveryPhase.REVIEW)

        assertThat(log()).containsExactly(
            "GitHub approval not posted for core#12: you opened this pull request",
            "Approved ui#3 on GitHub as dan-gh",
        )
        // Your own pull request is an expected outcome, not an error — it does not turn the row to FAILURE.
        assertThat(auditRows().single().outcome).isEqualTo(AuditOutcome.SUCCESS)
    }

    @Test
    fun `any other refusal is said with GitHub's own words`() {
        refusals[12] = 422 to """{"message":"Unprocessable Entity","errors":["Pull request is locked"]}"""

        approvals.approve(task, "dan@acme.example", DeliveryPhase.REVIEW)

        assertThat(log().first()).isEqualTo("GitHub approval not posted for core#12: GitHub answered 422: Pull request is locked")
    }

    @Test
    fun `a token that may not write to the repository is said so, and the other pull request is still approved`() {
        refusals[12] = 403 to """{"message":"Resource not accessible by personal access token"}"""
        refusals[3] = 401 to """{"message":"Bad credentials"}"""

        approvals.approve(task, "dan@acme.example", DeliveryPhase.REVIEW)

        assertThat(log()).containsExactly(
            "GitHub approval not posted for core#12: your GitHub token can't write to acme-gh/core, or isn't authorized for the " +
                "organization's SSO (403)",
            "GitHub approval not posted for ui#3: GitHub did not accept your token (401) — save a new one for this project in My profile → GitHub tokens",
        )
    }

    @Test
    fun `one refused pull request does not stop the next`() {
        refusals[12] = 403 to """{"message":"Forbidden"}"""

        approvals.approve(task, "dan@acme.example", DeliveryPhase.REVIEW)

        assertThat(approvalPosts()).hasSize(2)
        assertThat(log().last()).isEqualTo("Approved ui#3 on GitHub as dan-gh")
        assertThat(auditRows().single().outcome).isEqualTo(AuditOutcome.FAILURE)
        assertThat(auditRows().single().details).contains("core#12", "1 not posted")
    }

    @Test
    fun `a merged or closed pull request is left alone, and said so`() {
        pulls[12] = Triple("cruise-bot", true, "closed")
        pulls[3] = Triple("cruise-bot", false, "closed")

        approvals.approve(task, "dan@acme.example", DeliveryPhase.REVIEW)

        assertThat(approvalPosts()).isEmpty()
        assertThat(log()).containsExactly(
            "GitHub approval not posted for core#12: the pull request is already merged",
            "GitHub approval not posted for ui#3: the pull request is closed",
        )
        // Nothing to approve on either pull request is not an error — the row still reads SUCCESS.
        assertThat(auditRows().single().outcome).isEqualTo(AuditOutcome.SUCCESS)
    }

    /**
     * What the review monitor reads afterwards: the approval counts as dan's, like one from GitHub's own page, and is no
     * comment — nothing for a session to answer, nothing to hand a rework.
     */
    @Test
    fun `the approval counts as the approver's and gives the review monitor no comment to answer`() {
        approvals.approve(task, "dan@acme.example", DeliveryPhase.REVIEW)

        assertThat(gitHub.approvalLogins("acme-gh", "core", 12)).containsExactly("dan-gh")
        assertThat(gitHub.getPrReviewComments("acme-gh", "core", 12)).isEmpty()
    }

    private companion object {
        /** A pull request's own paths, and its conversation's — which GitHub keeps under the issues. */
        val PULL = Regex("^/repos/[^/]+/[^/]+/(?:pulls|issues)/(\\d+)")
    }
}
