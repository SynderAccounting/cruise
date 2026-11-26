package com.synder.cruise.security

import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.service.ChatVisibility
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.AccessTokenAuthenticator
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.AppUserDetailsService
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.service.AccessDecision
import com.synder.cruise.tenancy.service.TenantAccessService
import com.synder.cruise.tenancy.service.TenantGrant
import com.synder.cruise.tenancy.service.TenantRefusal
import java.security.Principal
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mock
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.lenient
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.messaging.Message
import org.springframework.messaging.MessagingException
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ExecutorSubscribableChannel
import org.springframework.messaging.support.MessageBuilder
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.SimpleGrantedAuthority

private val TASK_LOG = "/topic/project/${SeedTenancy.PROJECT_ID}/delivery/0b7e4f0e-5d1c-4c2a-9a52-2f1f0c6d3b10/log"

/**
 * What a WebSocket session may do, frame by frame. A CONNECT (or STOMP, its other name) is held to the API's rule for an
 * access token, and its user becomes the session's; SUBSCRIBE needs a session whose user is still one the portal lets in,
 * read again for every SUBSCRIBE, and a topic under a project that user reaches ([TenantAccessService]); a chat's
 * topic is held to the chat's own rule as well, with the roles that user holds in the project now; no client may SEND at
 * all; the frames that end a session go through whoever sends them, or the broker would keep subscriptions nobody can drop.
 */
@ExtendWith(MockitoExtension::class)
class StompAuthenticationInterceptorTest {
    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var chatRepository: ChatRepository

    @Mock lateinit var tenantAccessService: TenantAccessService

    private val tokens = JwtTokenProvider("test-jwt-secret-must-be-at-least-256-bits-long-for-hs256-padding-padding", 900_000, 604_800_000)

    private val email = "kate@acme.example"

    private fun interceptor() =
        StompAuthenticationInterceptor(
            AccessTokenAuthenticator(tokens, AppUserDetailsService(userRepository)),
            ChatVisibility(chatRepository),
            tenantAccessService,
        )

    /**
     * Everyone reaches the seed project as a member of the seed organization with no role there — what a first sign-in gives — named by its
     * id, and no other project, as [TenantAccessService] answers them.
     */
    @BeforeEach
    fun everyoneReachesTheSeedProjectAlone() {
        lenient()
            .`when`(tenantAccessService.decide(anyString(), anyString()))
            .thenReturn(AccessDecision.Refused(TenantRefusal(TenantRefusal.NOT_A_MEMBER, "You are not a member of any organization")))
        lenient()
            .`when`(tenantAccessService.decide(anyString(), eq(SeedTenancy.PROJECT_ID.toString())))
            .thenReturn(AccessDecision.Granted(TenantGrant(TestTenancy.SEED, emptySet(), member = true)))
    }

    /** What [TenantAccessService] answers when [user] names the seed project: [grant]. */
    private fun inSeedProject(
        user: Authentication,
        grant: TenantGrant,
    ) {
        lenient()
            .`when`(tenantAccessService.decide(user.name, SeedTenancy.PROJECT_ID.toString()))
            .thenReturn(AccessDecision.Granted(grant))
    }

    private fun user(enabled: Boolean) {
        `when`(userRepository.findByEmail(email))
            .thenReturn(User(email = email, enabled = enabled, roles = mutableSetOf(Role(name = Roles.DEVELOPER))))
    }

    /**
     * A frame as Spring's STOMP handler hands it to the inbound channel: with the session's user so far (before a
     * CONNECT, whoever the HTTP handshake was signed in as) and its headers still open to the interceptors.
     */
    private fun frame(
        command: StompCommand,
        authorization: String? = null,
        sessionUser: Principal? = null,
        destination: String? = null,
    ): Message<ByteArray> {
        val accessor = StompHeaderAccessor.create(command)
        authorization?.let { accessor.setNativeHeader("Authorization", it) }
        destination?.let { accessor.destination = it }
        accessor.sessionId = "session-1"
        accessor.user = sessionUser
        accessor.setLeaveMutable(true)
        return MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders)
    }

    private fun send(frame: Message<ByteArray>): Message<*> = interceptor().preSend(frame, ExecutorSubscribableChannel())

    private fun accepted(frame: Message<ByteArray>) = assertSame(frame, send(frame))

    /** Asserts [frame] is refused, and that the client's ERROR frame says [because]. */
    private fun refused(
        frame: Message<ByteArray>,
        because: String = "Authentication required",
    ) {
        val refusal = assertThrows(MessagingException::class.java) { send(frame) }
        assertEquals(because, refusal.message)
    }

    private fun signedIn(
        name: String = email,
        role: String = Roles.DEVELOPER,
    ): Authentication = UsernamePasswordAuthenticationToken.authenticated(name, null, listOf(SimpleGrantedAuthority("ROLE_$role")))

    /** The seed organization's manager: MANAGER comes with the organization's membership ([TenantAccessService]), never from the account. */
    private fun manager(): Authentication =
        signedIn("boss@acme.example", Roles.MANAGER).also { inSeedProject(it, TenantGrant(TestTenancy.SEED, setOf(Roles.MANAGER), member = true)) }

    private fun colleague() = signedIn("colleague@acme.example")

    /** A chat on record, started by [author], or a task's chat when [taskId] is given; its topic. */
    private fun chat(
        author: String?,
        taskId: UUID? = null,
    ): String {
        val id = UUID.randomUUID()
        val chat = Chat(taskId = taskId, title = "T", repoTargets = "core", primaryRepo = "core", createdBy = author)
        `when`(chatRepository.findById(id)).thenReturn(Optional.of(chat))
        return "/topic/project/${SeedTenancy.PROJECT_ID}/chat/$id"
    }

    /** [user] as the portal has them now: a user on record, [enabled] or not, with the roles [user] carries. */
    private fun onRecord(
        user: Authentication,
        enabled: Boolean = true,
        roles: List<String> = user.authorities.mapNotNull { it.authority?.removePrefix("ROLE_") },
    ) {
        `when`(userRepository.findByEmail(user.name))
            .thenReturn(User(email = user.name, enabled = enabled, roles = roles.map { Role(name = it) }.toMutableSet()))
    }

    /** A SUBSCRIBE from a session [user] connected as, and who is on record as they connected, unless the test says otherwise. */
    private fun subscribe(
        user: Authentication,
        destination: String?,
        recordedAsConnected: Boolean = true,
    ): Message<ByteArray> {
        if (recordedAsConnected) onRecord(user)
        return frame(StompCommand.SUBSCRIBE, sessionUser = user, destination = destination)
    }

    @Test
    fun `a CONNECT with an enabled user's access token makes them the session's user`() {
        user(enabled = true)

        val sent = send(frame(StompCommand.CONNECT, "Bearer ${tokens.generateAccessToken(email)}"))

        val sessionUser = SimpMessageHeaderAccessor.getUser(sent.headers) as Authentication
        assertEquals(email, sessionUser.name)
        assertTrue(sessionUser.isAuthenticated)
        assertEquals(listOf("ROLE_DEVELOPER"), sessionUser.authorities.map { it.authority })
    }

    @Test
    fun `a CONNECT without a token is refused`() {
        refused(frame(StompCommand.CONNECT))
    }

    @Test
    fun `a CONNECT with a refresh token is refused`() {
        refused(frame(StompCommand.CONNECT, "Bearer ${tokens.generateRefreshToken(email)}"))
    }

    @Test
    fun `a CONNECT with a disabled user's access token is refused`() {
        user(enabled = false)

        refused(frame(StompCommand.CONNECT, "Bearer ${tokens.generateAccessToken(email)}"))
    }

    @Test
    fun `a STOMP frame, CONNECT's other name, is held to the same rule`() {
        user(enabled = true)

        refused(frame(StompCommand.STOMP))
        val sent = send(frame(StompCommand.STOMP, "Bearer ${tokens.generateAccessToken(email)}"))
        assertEquals(email, SimpMessageHeaderAccessor.getUser(sent.headers)?.name)
    }

    /** The browser sends its session cookie with the handshake, so the session may start out as that sign-in's user. */
    @Test
    fun `whoever the handshake was signed in as does not stand in for a token`() {
        refused(frame(StompCommand.CONNECT, sessionUser = signedIn()))
    }

    @Test
    fun `a CONNECT whose user cannot be read is refused`() {
        doThrow(DataAccessResourceFailureException("database unavailable")).`when`(userRepository).findByEmail(email)

        refused(frame(StompCommand.CONNECT, "Bearer ${tokens.generateAccessToken(email)}"))
    }

    @Test
    fun `a SUBSCRIBE from a session without an authenticated user is refused`() {
        refused(frame(StompCommand.SUBSCRIBE, destination = TASK_LOG))
        refused(frame(StompCommand.SUBSCRIBE, sessionUser = UsernamePasswordAuthenticationToken.unauthenticated(email, null), destination = TASK_LOG))
    }

    /**
     * A CONNECT is checked once, and a WebSocket stays open as long as the browser keeps it: a user disabled since follows
     * nothing new on it, as their access token no longer opens the API.
     */
    @Test
    fun `a user disabled since the CONNECT follows nothing new`() {
        val kate = signedIn()
        onRecord(kate, enabled = false)

        refused(subscribe(kate, TASK_LOG, recordedAsConnected = false))
    }

    /** A password reset ends the sessions made before it: one open on a page follows nothing new. */
    @Test
    fun `nor does a session whose token was made before the user's credentials changed`() {
        user(enabled = true)
        val sent = send(frame(StompCommand.CONNECT, "Bearer ${tokens.generateAccessToken(email)}"))
        val connected = SimpMessageHeaderAccessor.getUser(sent.headers) as Authentication
        `when`(userRepository.findByEmail(email)).thenReturn(
            User(email = email, roles = mutableSetOf(Role(name = Roles.DEVELOPER)), credentialsVersion = 1),
        )

        refused(frame(StompCommand.SUBSCRIBE, sessionUser = connected, destination = TASK_LOG))
    }

    @Test
    fun `nor does one deleted since`() {
        `when`(userRepository.findByEmail(email)).thenReturn(null)

        refused(subscribe(signedIn(), TASK_LOG, recordedAsConnected = false))
    }

    /** As with a CONNECT: failing to check the user (the database failing during the lookup, say) lets nobody follow. */
    @Test
    fun `a SUBSCRIBE whose user cannot be read is refused`() {
        doThrow(DataAccessResourceFailureException("database unavailable")).`when`(userRepository).findByEmail(email)

        refused(subscribe(signedIn(), TASK_LOG, recordedAsConnected = false))
    }

    /** A manager who is not one any more since the CONNECT follows only what anyone signed in may. */
    @Test
    fun `a SUBSCRIBE is judged with the roles its user has now`() {
        val topic = chat(author = email)
        val wasManager = manager()
        onRecord(wasManager, roles = listOf(Roles.DEVELOPER))
        inSeedProject(wasManager, TenantGrant(TestTenancy.SEED, setOf(Roles.DEVELOPER), member = true))

        refused(subscribe(wasManager, topic, recordedAsConnected = false), because = "Access denied")
    }

    /** MANAGER comes with the organization's membership alone: an account naming it among its own roles is no manager. */
    @Test
    fun `an account's own MANAGER role makes nobody a manager`() {
        refused(subscribe(signedIn("boss@acme.example", Roles.MANAGER), chat(author = email)), because = "Access denied")
    }

    /** What these stream is any signed-in user's to read over HTTP too. */
    @Test
    fun `a signed-in session follows a task's live log and repository initialisation`() {
        accepted(subscribe(signedIn(), TASK_LOG))
        accepted(subscribe(signedIn(), "/topic/project/${SeedTenancy.PROJECT_ID}/delivery/repo-init"))
    }

    @Test
    fun `a standalone chat streams to its author and to a manager, and to nobody else`() {
        val topic = chat(author = email)

        accepted(subscribe(signedIn(), topic))
        accepted(subscribe(manager(), topic))
        refused(subscribe(colleague(), topic), because = "Access denied")
    }

    @Test
    fun `a task's chat streams to anyone signed in`() {
        accepted(subscribe(colleague(), chat(author = email, taskId = UUID.randomUUID())))
    }

    @Test
    fun `a chat nobody started streams to a manager alone`() {
        val topic = chat(author = null)

        refused(subscribe(signedIn(), topic), because = "Access denied")
        accepted(subscribe(manager(), topic))
    }

    @Test
    fun `a chat that does not exist streams to nobody, not even a manager`() {
        refused(subscribe(manager(), "/topic/project/${SeedTenancy.PROJECT_ID}/chat/${UUID.randomUUID()}"), because = "Access denied")
    }

    @Test
    fun `a chat whose rule cannot be checked streams to nobody`() {
        val id = UUID.randomUUID()
        doThrow(DataAccessResourceFailureException("database unavailable")).`when`(chatRepository).findById(id)

        refused(subscribe(signedIn(), "/topic/project/${SeedTenancy.PROJECT_ID}/chat/$id"), because = "Access denied")
    }

    /** The server writes a chat's topic one way; spelled any other way, it is no chat's. */
    @Test
    fun `a chat topic that names no chat the way the server does is refused`() {
        val id = UUID.randomUUID()
        for (topic in listOf(
            "/topic/project/${SeedTenancy.PROJECT_ID}/chat/",
            "/topic/project/${SeedTenancy.PROJECT_ID}/chat/not-a-chat",
            "/topic/project/${SeedTenancy.PROJECT_ID}/chat/${id.toString().uppercase()}",
            "/topic/project/${SeedTenancy.PROJECT_ID}/chat/$id/more",
        )) {
            refused(subscribe(manager(), topic), because = "Access denied")
        }
    }

    /** The broker matches a pattern against every topic it publishes to, so one would follow every chat at once. */
    @Test
    fun `a pattern of topics is followed by nobody, not even a manager`() {
        for (pattern in listOf(
            "/topic/project/${SeedTenancy.PROJECT_ID}/chat/*",
            "/topic/project/**",
            "/topic/project/${SeedTenancy.PROJECT_ID}/chat/{chat}",
            "/topic/project/${SeedTenancy.PROJECT_ID}/chat/????????-*",
        )) {
            refused(subscribe(manager(), pattern), because = "Access denied")
        }
    }

    /**
     * Before topics lived under a project, a signed-in session followed any destination but a chat's. Now it
     * follows the server's own topics alone: the topics as they were spelled before projects, a user destination and an
     * application destination are none of them.
     */
    @Test
    fun `a destination that is no topic of the server's is refused, the topics from before projects among them`() {
        for (destination in listOf(
            "/topic/delivery/0b7e4f0e-5d1c-4c2a-9a52-2f1f0c6d3b10/log",
            "/topic/delivery/repo-init",
            "/topic/chat/${UUID.randomUUID()}",
            "/user/queue/errors",
            "/user/$email/queue/errors",
            "/app/delivery/repo-init",
        )) {
            refused(subscribe(signedIn(), destination), because = "Access denied")
        }
    }

    /** As with the user: failing to check their access to the topic's project (the database failing, say) lets nobody follow. */
    @Test
    fun `a SUBSCRIBE whose access to the project cannot be checked is refused`() {
        doThrow(
            DataAccessResourceFailureException("database unavailable"),
        ).`when`(tenantAccessService).decide(email, SeedTenancy.PROJECT_ID.toString())

        refused(subscribe(signedIn(), TASK_LOG), because = "Access denied")
    }

    @Test
    fun `a SUBSCRIBE to a project the user cannot reach is refused`() {
        val other = UUID.randomUUID()
        `when`(tenantAccessService.decide(email, other.toString()))
            .thenReturn(AccessDecision.Refused(TenantRefusal(TenantRefusal.NO_PROJECT_ACCESS, "no")))

        refused(subscribe(signedIn(), "/topic/project/$other/delivery/repo-init"), because = "Access denied")
    }

    /** A topic names its project by id, which a project's key may spell too: access to that other project is none to this one. */
    @Test
    fun `a SUBSCRIBE is let into the very project its topic names, and no other`() {
        val other = UUID.randomUUID()
        `when`(tenantAccessService.decide(email, other.toString()))
            .thenReturn(AccessDecision.Granted(TenantGrant(TestTenancy.SEED, emptySet(), member = true)))

        refused(subscribe(signedIn(), "/topic/project/$other/delivery/repo-init"), because = "Access denied")
    }

    /** The chat is looked up as the project its topic names, and the thread then runs as it did before, for its next frame. */
    @Test
    fun `a chat is read as the topic's project, and the thread is left as it was`() {
        val web = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        `when`(tenantAccessService.decide(email, web.projectId.toString()))
            .thenReturn(AccessDecision.Granted(TenantGrant(web, setOf(Roles.DEVELOPER), member = true)))
        val id = UUID.randomUUID()
        val readAs = mutableListOf<Tenant?>()
        `when`(chatRepository.findById(id)).thenAnswer {
            readAs.add(TenantContext.get())
            Optional.of(Chat(title = "T", repoTargets = "core", primaryRepo = "core", createdBy = email))
        }
        val previous = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-api")

        val leftAs =
            TenantContext.run(previous) {
                accepted(subscribe(signedIn(), "/topic/project/${web.projectId}/chat/$id"))
                TenantContext.get()
            }

        assertEquals(listOf(web), readAs)
        assertEquals(previous, leftAs)
    }

    @Test
    fun `a SUBSCRIBE without a destination is refused`() {
        refused(subscribe(signedIn(), null), because = "Access denied")
    }

    /** Nothing in the portal takes a message from a client, and the broker would relay one to every subscriber. */
    @Test
    fun `no client may SEND, signed in or not`() {
        refused(frame(StompCommand.SEND, sessionUser = signedIn(), destination = TASK_LOG), because = "Access denied")
        refused(frame(StompCommand.SEND, destination = TASK_LOG), because = "Access denied")
    }

    @Test
    fun `the frames that end a session go through without a user`() {
        val unsubscribe = frame(StompCommand.UNSUBSCRIBE)
        val disconnect = frame(StompCommand.DISCONNECT)

        assertSame(unsubscribe, send(unsubscribe))
        assertSame(disconnect, send(disconnect))
    }
}
