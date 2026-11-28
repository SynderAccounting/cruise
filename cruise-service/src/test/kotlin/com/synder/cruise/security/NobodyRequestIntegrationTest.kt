package com.synder.cruise.security

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.controller.UserProfileController
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.UpdateProfileRequest
import com.synder.cruise.security.jwt.AccessTokenDetails
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantSessionGuard
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.messaging.MessageDeliveryException
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ExecutorSubscribableChannel
import org.springframework.messaging.support.MessageBuilder
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.FilterChainProxy
import org.springframework.test.context.ActiveProfiles

/**
 * A signed-in person in no organization runs as nobody — they read none of the seed project's data, are refused it by
 * name, follow none of its topics, and their audited actions name no organization — while a member of the seed organization's
 * requests run as the seed project. Work with no tenant set runs as no project. The security filter chain runs in-process, as in
 * TenantRequestIntegrationTest; the context is the one CompanyDomainsIntegrationTest uses.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class NobodyRequestIntegrationTest {
    @Autowired lateinit var securityFilterChain: FilterChainProxy

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var tenancy: Tenancy

    @Autowired lateinit var stomp: StompAuthenticationInterceptor

    @Autowired lateinit var profiles: UserProfileController

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val stranger = "nobody-stranger@acme.example"
    private val cleo = "nobody-cleo@acme.example"
    private val issueKey = "NOBODY-${UUID.randomUUID().toString().take(8)}"

    @BeforeEach
    fun setUp() {
        user(stranger, Roles.USER, Roles.DEVELOPER, Roles.LEAD)
        // A member of the seed organization with access to the seed project and no role there.
        TenancyMembers(members, projectMembers, roles).join(
            user(cleo, Roles.USER),
            SeedTenancy.ORG_ID,
            projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()),
        )
        TenantContext.run(TestTenancy.SEED) { tasks.save(DeliveryTask(issueKey = issueKey)) }
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        TenantContext.run(TestTenancy.SEED) { tasks.findByIssueKey(issueKey)?.let(tasks::delete) }
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?)", stranger, cleo)
        listOf(stranger, cleo).forEach { users.findByEmail(it)?.let(users::delete) }
    }

    private fun user(
        email: String,
        vararg roleNames: String,
    ) = users.save(
        User(email = email, authProvider = AuthProvider.GOOGLE, roles = roleNames.map { requireNotNull(roles.findByName(it)) }.toMutableSet()),
    )

    private data class Outcome(
        val status: Int,
        val reached: Boolean,
        val tenant: Tenant?,
        val nobody: Boolean,
        val roles: Set<String>,
        val body: String,
        val read: Any?,
    )

    /**
     * A request of [email] through the security filter chain, to an endpoint that records what it ran as and what [reading]
     * read. The default path is one a person in no organization reaches (their own profile): any other API path refuses them
     * before the chain (the nobody gate, NobodyGateIntegrationTest).
     */
    private fun call(
        email: String,
        path: String = "/api/users/me/profile",
        project: String? = null,
        reading: () -> Any? = { null },
    ): Outcome {
        val request =
            MockHttpServletRequest("GET", path).apply {
                addHeader("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                project?.let { addHeader("X-Cruise-Project", it) }
            }
        val response = MockHttpServletResponse()
        var reached = false
        var tenant: Tenant? = null
        var nobody = false
        var held = emptySet<String>()
        var read: Any? = null
        val endpoint =
            object : HttpServlet() {
                override fun service(
                    req: HttpServletRequest,
                    res: HttpServletResponse,
                ) {
                    reached = true
                    tenant = TenantContext.get()
                    nobody = TenantContext.isNobody()
                    held =
                        SecurityContextHolder
                            .getContext()
                            .authentication
                            ?.authorities
                            ?.mapNotNull { it.authority }
                            ?.toSet()
                            .orEmpty()
                    read = reading()
                    res.status = 200
                }
            }
        securityFilterChain.doFilter(request, response, MockFilterChain(endpoint))
        return Outcome(response.status, reached, tenant, nobody, held, response.contentAsString, read)
    }

    @Test
    fun `a person in no organization runs as nobody, reads none of the seed project's data and holds only platform roles`() {
        val reports = CopyOnWriteArrayList<String>()
        val logReport = TenantSessionGuard.warn
        TenantSessionGuard.warn = { reports += it }
        val outcome =
            try {
                call(stranger) { tasks.findByIssueKey(issueKey)?.issueKey to tenancy.current() }
            } finally {
                TenantSessionGuard.warn = logReport
            }

        assertThat(outcome.status).isEqualTo(200)
        assertThat(outcome.tenant).isNull()
        assertThat(outcome.nobody).isTrue()
        assertThat(outcome.read).isEqualTo(null to null)
        assertThat(outcome.roles).containsExactly("ROLE_USER")
        assertThat(reports.filter { "NobodyRequestIntegrationTest" in it }).isEmpty()
    }

    @Test
    fun `a person in no organization naming the seed project by its id is refused, and goes no further`() {
        val outcome = call(stranger, project = SeedTenancy.PROJECT_ID.toString())

        assertThat(outcome.status).isEqualTo(403)
        assertThat(outcome.body).contains("NOT_A_MEMBER")
        assertThat(outcome.reached).isFalse()
    }

    /** A stale page may still name the seed project: asking who one is answers all the same, as nobody. */
    @Test
    fun `a person in no organization asking who they are is answered as nobody, whatever project the page names`() {
        val outcome = call(stranger, path = "/api/auth/me", project = SeedTenancy.PROJECT_ID.toString())

        assertThat(outcome.status).isEqualTo(200)
        assertThat(outcome.tenant).isNull()
        assertThat(outcome.nobody).isTrue()
    }

    @Test
    fun `a member of the seed organization's request runs in the seed project and reads its data, as before`() {
        val outcome = call(cleo) { tasks.findByIssueKey(issueKey)?.issueKey }

        assertThat(outcome.status).isEqualTo(200)
        assertThat(outcome.tenant).isEqualTo(TestTenancy.SEED)
        assertThat(outcome.nobody).isFalse()
        assertThat(outcome.read).isEqualTo(issueKey)
    }

    /** No project stands in for a missing tenant: work nobody gave one reads none of the seed project's data, and inserts nothing. */
    @Test
    fun `work with no tenant set runs as no project, and an insert as nobody fails`() {
        assertThat(TenantContext.run(null) { tasks.findByIssueKey(issueKey) }).isNull()
        assertThat(TenantContext.run(null) { tenancy.current() }).isNull()

        assertThatThrownBy { TenantContext.runAsNobody { tasks.save(DeliveryTask(issueKey = "$issueKey-NOBODY")) } }
            .isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun `a person in no organization follows none of the seed project's topics, a member of the seed organization does`() {
        val topic = "/topic/project/${SeedTenancy.PROJECT_ID}/delivery/${UUID.randomUUID()}/log"

        assertThatThrownBy { subscribe(stranger, topic) }.isInstanceOf(MessageDeliveryException::class.java).hasMessage("Access denied")
        assertThat(subscribe(cleo, topic)).isNotNull()
    }

    @Test
    fun `an audited action of a person in no organization names no organization, a member of the seed organization's names the seed organization`() {
        auditedProfileSave(stranger) { TenantContext.runAsNobody(it) }
        auditedProfileSave(cleo) { TenantContext.run(TestTenancy.SEED, it) }

        assertThat(auditOrganizationOf(stranger)).containsExactly(null)
        assertThat(auditOrganizationOf(cleo)).containsExactly(SeedTenancy.ORG_ID)
    }

    /** [email] saves their own profile — an `@Audited` endpoint anyone signed in may call — as [runs] runs it. */
    private fun auditedProfileSave(
        email: String,
        runs: (() -> Unit) -> Unit,
    ) {
        val principal =
            org.springframework.security.core.userdetails
                .User(email, "", listOf(SimpleGrantedAuthority("ROLE_USER")))
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.authorities)
        try {
            runs { profiles.updateProfile(principal, UpdateProfileRequest(firstName = "Nora")) }
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    private fun auditOrganizationOf(email: String): List<UUID?> =
        jdbc.queryForList("SELECT org_id FROM audit_logs WHERE username = ? AND action = 'update own profile'", UUID::class.java, email)

    /** A SUBSCRIBE of [email]'s signed-in WebSocket session to [destination], as Spring's STOMP handler hands it over. */
    private fun subscribe(
        email: String,
        destination: String,
    ): Any {
        val accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE)
        accessor.destination = destination
        accessor.sessionId = "nobody-session"
        // As a CONNECT's access token leaves it: made at the account's credentials version.
        accessor.user =
            UsernamePasswordAuthenticationToken.authenticated(email, null, listOf(SimpleGrantedAuthority("ROLE_USER"))).apply {
                details = AccessTokenDetails(credentialsVersion = users.credentialsVersionOf(email))
            }
        accessor.setLeaveMutable(true)
        return stomp.preSend(MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders), ExecutorSubscribableChannel())
    }
}
