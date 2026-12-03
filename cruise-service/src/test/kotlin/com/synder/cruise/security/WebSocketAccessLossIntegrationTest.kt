package com.synder.cruise.security

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.configuration.ProjectTopics
import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.ProjectAccessChange
import com.synder.cruise.security.dto.UpdateMemberRequest
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.AdminPeopleService
import com.synder.cruise.security.service.MemberService
import com.synder.cruise.security.service.MembershipRemovalService
import com.synder.cruise.security.service.OrganizationAdministrationService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantTaskDecoratorConfig
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.core.task.TaskRejectedException
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles

/**
 * A live WebSocket session ends when its person loses access, end to end. A SUBSCRIBE is judged when
 * it is made, so a subscription made before a manager took a project away would go on streaming; the session is closed
 * once the change commits, and the browser's client, connecting again, is judged as things are now.
 *
 * WebSocketTenancyIntegrationTest's application context: a real port.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class WebSocketAccessLossIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var events: WebSocketEventPublisher

    @Autowired lateinit var memberService: MemberService

    @Autowired lateinit var organizationAdministrationService: OrganizationAdministrationService

    @Autowired lateinit var membershipRemovalService: MembershipRemovalService

    @Autowired lateinit var adminPeopleService: AdminPeopleService

    @Autowired lateinit var tenantTaskDecoratorConfig: TenantTaskDecoratorConfig

    private val boss = "websocket-loss-boss@acme.example"
    private val dev = "websocket-loss-dev@acme.example"

    private lateinit var fixture: TenancyFixture

    private val web get() = fixture.acmeWeb.projectId!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "websocket-loss")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(account(boss), fixture.acme.id!!, manager = true)
        join.join(account(dev), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.DEVELOPER), fixture.acmeApi.projectId!! to setOf(Roles.QA)))
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        listOf(boss, dev).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `a member whose project is taken away loses their live session, and a new one is refused that project`() {
        val client = devClient()
        followWebLog(client)

        bossChangesDev(UpdateMemberRequest(projects = listOf(ProjectAccessChange(web, access = false))))

        assertThat(client.refusal()).isEqualTo(CLOSED_WITHOUT_ERROR_FRAME)
        val again = devClient()
        again.follow(ProjectTopics.taskLog(web, UUID.randomUUID().toString()))
        assertThat(again.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
    }

    @Test
    fun `a disabled account loses its live session and cannot connect again`() {
        val client = devClient()
        followWebLog(client)

        bossChangesDev(UpdateMemberRequest(enabled = false))

        assertThat(client.refusal()).isEqualTo(CLOSED_WITHOUT_ERROR_FRAME)
        assertThat(devClient().session).describedAs("a disabled user's CONNECT is refused").isNull()
    }

    /** Remove from organization: the person's open pages stop streaming once it commits. */
    @Test
    fun `a member removed from the organization loses their live session and cannot follow its projects again`() {
        val client = devClient()
        followWebLog(client)

        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(boss, null, listOf(SimpleGrantedAuthority("ROLE_${Roles.MANAGER}")))
        TenantContext.run(Tenant(fixture.acme.id!!, projectId = null)) { membershipRemovalService.remove(users.findByEmail(dev)!!.id!!) }

        assertThat(client.refusal()).isEqualTo(CLOSED_WITHOUT_ERROR_FRAME)
        val again = devClient()
        again.follow(ProjectTopics.taskLog(web, UUID.randomUUID().toString()))
        assertThat(again.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
    }

    /** A platform admin suspending the organization: its people's open pages stop streaming at once. */
    @Test
    fun `a member of an organization a platform admin suspends loses their live session`() {
        val client = devClient()
        followWebLog(client)

        organizationAdministrationService.suspend(fixture.acme.id!!, "Unpaid invoice", boss)

        assertThat(client.refusal()).isEqualTo(CLOSED_WITHOUT_ERROR_FRAME)
    }

    /** A platform admin disabling the account on the People page: its open pages stop streaming once it commits. */
    @Test
    fun `an account a platform admin disables on People loses its live session`() {
        val client = devClient()
        followWebLog(client)

        asPlatformAdmin { adminPeopleService.setEnabled(users.findByEmail(dev)!!.id!!, enabled = false) }

        assertThat(client.refusal()).isEqualTo(CLOSED_WITHOUT_ERROR_FRAME)
    }

    /** A platform admin deleting the account on the People page: its open pages stop streaming once it commits. */
    @Test
    fun `an account a platform admin deletes on People loses its live session`() {
        val client = devClient()
        followWebLog(client)

        asPlatformAdmin { adminPeopleService.deleteAccount(users.findByEmail(dev)!!.id!!, dev) }

        assertThat(client.refusal()).isEqualTo(CLOSED_WITHOUT_ERROR_FRAME)
    }

    /**
     * The shared async pool full — every thread busy and every place in its queue taken, as a flood of one organization's
     * Slack events can leave it: a member who loses access still loses their live session, on the pool of its own that
     * access-loss work runs on.
     */
    @Test
    fun `a member who loses access while the shared async pool is full still loses their live session`() {
        val client = devClient()
        followWebLog(client)
        val shared = tenantTaskDecoratorConfig.asyncExecutor as ThreadPoolTaskExecutor
        val release = CountDownLatch(1)
        try {
            fill(shared, release)
            assertThatThrownBy { shared.execute {} }.describedAs("the shared pool takes nothing more").isInstanceOf(TaskRejectedException::class.java)

            bossChangesDev(UpdateMemberRequest(enabled = false))

            assertThat(client.refusal()).isEqualTo(CLOSED_WITHOUT_ERROR_FRAME)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a change that takes nothing away leaves the live session streaming`() {
        val client = devClient()
        val (taskId, log) = followWebLog(client)

        bossChangesDev(UpdateMemberRequest(firstName = "Dana"))

        val before = log.size
        await().atMost(Duration.ofSeconds(5)).until {
            publish(taskId)
            log.size > before
        }
        assertThat(requireNotNull(client.session).isConnected).isTrue()
        requireNotNull(client.session).disconnect()
    }

    /** Every thread of [pool] busy until [release], then every place in its queue taken. */
    private fun fill(
        pool: ThreadPoolTaskExecutor,
        release: CountDownLatch,
    ) {
        val busy = CountDownLatch(pool.maxPoolSize)
        repeat(pool.maxPoolSize) {
            pool.execute {
                busy.countDown()
                release.await(30, TimeUnit.SECONDS)
            }
        }
        assertThat(busy.await(5, TimeUnit.SECONDS)).describedAs("every thread of the shared pool is busy").isTrue()
        repeat(pool.threadPoolExecutor.queue.remainingCapacity()) { pool.execute {} }
    }

    /** [block] as a platform admin's request on the admin panel: as nobody, as the panel runs. */
    private fun asPlatformAdmin(block: () -> Unit) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(
                "websocket-loss-admin@platform.example",
                null,
                listOf(SimpleGrantedAuthority("ROLE_${Roles.USER}"), SimpleGrantedAuthority("ROLE_${Roles.ADMIN}")),
            )
        try {
            TenantContext.runAsNobody(block)
        } finally {
            AuditNote.take()
            AuditNote.takeTarget()
        }
    }

    private fun account(email: String): User =
        users.save(User(email = email, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER)))))

    private fun devClient() =
        StompTestClient(
            URI("ws://localhost:${environment.getRequiredProperty("local.server.port")}/ws"),
            "Bearer ${tokens.accessTokenOf(dev, users)}",
        )

    /** Bea, Acme's manager, changes Dana as [change] says — as her request would, committed before this returns. */
    private fun bossChangesDev(change: UpdateMemberRequest) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(boss, null, listOf(SimpleGrantedAuthority("ROLE_${Roles.MANAGER}")))
        TenantContext.run(Tenant(fixture.acme.id!!, projectId = null)) { memberService.update(users.findByEmail(dev)!!.id!!, change) }
    }

    /** A task log of web's that [client] follows, live: the task's id, and what has reached the client so far. */
    private fun followWebLog(client: StompTestClient): Pair<String, List<Any?>> {
        val taskId = UUID.randomUUID().toString()
        val log = client.follow(ProjectTopics.taskLog(web, taskId))
        untilLive(log) { publish(taskId) }
        return taskId to log
    }

    private fun publish(taskId: String) = TenantContext.run(fixture.acmeWeb) { events.publishDeliveryUpdate(taskId, "a line of web's log") }
}
