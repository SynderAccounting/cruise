package com.synder.cruise.security

import com.synder.cruise.configuration.ProjectTopics
import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.AsSeedProject
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import java.net.URI
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.test.context.ActiveProfiles
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.client.standard.StandardWebSocketClient
import org.springframework.web.socket.handler.TextWebSocketHandler

/**
 * The browser follows a task's live log, a chat and repository initialisation over STOMP on `/ws`. A browser's
 * WebSocket cannot send an Authorization header with its handshake, so the handshake is open to anyone and the CONNECT
 * frame carries the access token instead, held to the API's own rule: a valid access token of a user who exists and is
 * enabled. Every topic lives under a project, and a session follows only the topics of a project its user reaches — a
 * person in no organization reaches none, so the people here are members
 * of the seed organization with access to the seed project. There a signed-in session follows a task's log and repository initialisation,
 * as anyone signed in reads them over HTTP, while a chat streams only to those the chat's own rule lets read
 * it, the organization's manager among them. Only the server publishes; a
 * client SEND is refused. A refused frame gets an ERROR frame and a closed socket, though the close can drop the frame
 * (see [StompTestClient.refusal]). Only a real server says what a WebSocket session may do, so these talk to one.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class WebSocketAuthenticationIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var userRepository: UserRepository

    @Autowired lateinit var roleRepository: RoleRepository

    @Autowired lateinit var jwtTokenProvider: JwtTokenProvider

    @Autowired lateinit var events: WebSocketEventPublisher

    @Autowired lateinit var chatRepository: ChatRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    private val email = "websocket-authentication-test@acme.example"
    private val colleague = "websocket-authentication-colleague@acme.example"
    private val manager = "websocket-authentication-manager@acme.example"
    private val chats = mutableListOf<UUID>()

    @AfterEach
    fun cleanUp() {
        chats.forEach(chatRepository::deleteById)
        // Their memberships go with them.
        listOf(email, colleague, manager).forEach { userRepository.findByEmail(it)?.let(userRepository::delete) }
    }

    private fun url() = URI("ws://localhost:${environment.getRequiredProperty("local.server.port")}/ws")

    /** A STOMP client of this server, its CONNECT carrying [authorization]. */
    private fun client(authorization: String?) = StompTestClient(url(), authorization)

    private fun account(
        enabled: Boolean = true,
        who: String = email,
        role: String = Roles.DEVELOPER,
    ): User {
        val held = requireNotNull(roleRepository.findByName(role))
        return userRepository.save(User(email = who, authProvider = AuthProvider.LOCAL, enabled = enabled, roles = mutableSetOf(held)))
    }

    /**
     * [who]'s account, a member of the seed organization with access to the seed project and no role there. A person in no organization follows
     * nothing.
     */
    private fun user(
        enabled: Boolean = true,
        who: String = email,
        role: String = Roles.DEVELOPER,
    ): User =
        account(enabled, who, role).also {
            TenancyMembers(
                members,
                projectMembers,
                roleRepository,
            ).join(it, SeedTenancy.ORG_ID, projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()))
        }

    /** [manager] runs the seed organization: MANAGER is held on the organization's membership, never on the account. */
    private fun seedManager() {
        TenancyMembers(members, projectMembers, roleRepository).join(account(who = manager), SeedTenancy.ORG_ID, manager = true)
    }

    private fun accessToken(of: String = email) = "Bearer ${jwtTokenProvider.accessTokenOf(of, userRepository)}"

    /** A standalone chat [author] started; its id. */
    private fun chat(author: String): String {
        val chat = chatRepository.save(Chat(title = "WebSocket test", repoTargets = "core", primaryRepo = "core", createdBy = author))
        chats.add(requireNotNull(chat.id))
        return chat.id.toString()
    }

    /** Whatever the server answers [frames] with, written straight onto a WebSocket of its own, and whether it hung up. */
    private data class Exchange(
        val answers: List<String>,
        val closedByServer: Boolean,
    )

    /** Sends [frames] as they are, without a STOMP client to put a CONNECT in front of them or to word them its way. */
    private fun exchange(frames: String): Exchange {
        val answers = CopyOnWriteArrayList<String>()
        val closed = CompletableFuture<CloseStatus>()
        val handler =
            object : TextWebSocketHandler() {
                override fun handleTextMessage(
                    session: WebSocketSession,
                    message: TextMessage,
                ) {
                    answers.add(message.payload)
                }

                override fun afterConnectionClosed(
                    session: WebSocketSession,
                    status: CloseStatus,
                ) {
                    closed.complete(status)
                }
            }
        val socket = StandardWebSocketClient().execute(handler, null, url()).get(5, TimeUnit.SECONDS)
        socket.sendMessage(TextMessage(frames))
        val closedByServer =
            try {
                closed.get(3, TimeUnit.SECONDS)
                true
            } catch (e: TimeoutException) {
                socket.close()
                false
            }
        return Exchange(answers.toList(), closedByServer)
    }

    @Test
    fun `an enabled user's access token connects, and the session follows a task's live log`() {
        user()
        val client = client(accessToken())
        val taskId = UUID.randomUUID().toString()

        val log = client.follow("/topic/project/${SeedTenancy.PROJECT_ID}/delivery/$taskId/log")
        untilLive(log) { events.publishDeliveryUpdate(taskId, "a line of the log") }

        assertThat(log).first().isEqualTo("a line of the log")
        requireNotNull(client.session).disconnect()
    }

    /**
     * A CONNECT is checked once, and a browser keeps its WebSocket open for as long as the page is: a user disabled after
     * connecting follows nothing new on it, as their access token no longer opens the API.
     */
    @Test
    fun `a user disabled after connecting can subscribe to nothing`() {
        user()
        val client = client(accessToken())
        requireNotNull(client.session)
        val disabled = requireNotNull(userRepository.findByEmail(email)).apply { enabled = false }
        userRepository.save(disabled)

        client.follow("/topic/project/${SeedTenancy.PROJECT_ID}/delivery/${UUID.randomUUID()}/log")

        assertThat(client.refusal()).isIn("Authentication required", CLOSED_WITHOUT_ERROR_FRAME)
    }

    @Test
    fun `a CONNECT without a token is refused`() {
        val client = client(null)

        assertThat(client.session).isNull()
        assertThat(client.refusal()).isEqualTo("Authentication required")
    }

    @Test
    fun `a refresh token connects nothing`() {
        user()
        val client = client("Bearer ${jwtTokenProvider.refreshTokenOf(email, userRepository)}")

        assertThat(client.session).isNull()
        assertThat(client.refusal()).isEqualTo("Authentication required")
    }

    @Test
    fun `a disabled user's access token connects nothing`() {
        user(enabled = false)
        val client = client(accessToken())

        assertThat(client.session).isNull()
        assertThat(client.refusal()).isEqualTo("Authentication required")
    }

    /** STOMP 1.2 names CONNECT twice; a client may open its session with either frame. */
    @Test
    fun `a STOMP frame without a token is refused like a CONNECT`() {
        val exchange = exchange("STOMP\naccept-version:1.2\nhost:localhost\n\n\u0000")

        assertThat(exchange.answers).singleElement().asString().startsWith("ERROR")
        assertThat(exchange.closedByServer).isTrue()
    }

    @Test
    fun `a SUBSCRIBE without a CONNECT follows no log`() {
        val exchange = exchange("SUBSCRIBE\nid:0\ndestination:/topic/project/${SeedTenancy.PROJECT_ID}/delivery/${UUID.randomUUID()}/log\n\n\u0000")

        assertThat(exchange.answers).singleElement().asString().startsWith("ERROR")
        assertThat(exchange.closedByServer).isTrue()
    }

    /**
     * The broker relays a SEND to every subscriber of its destination, so a client that could send would put words in a
     * task's log, a chat or repository initialisation, on everybody's screen. Only the server publishes there.
     */
    @Test
    fun `a client's SEND is refused and reaches no subscriber, while the server's own publishing still does`() {
        user()
        val token = accessToken()
        val taskId = UUID.randomUUID().toString()
        val watcher = client(token)
        val log = watcher.follow("/topic/project/${SeedTenancy.PROJECT_ID}/delivery/$taskId/log")
        untilLive(log) { events.publishDeliveryUpdate(taskId, "the log so far") }

        val forger = client(token)
        requireNotNull(forger.session).send("/topic/project/${SeedTenancy.PROJECT_ID}/delivery/$taskId/log", "a forged line")

        assertThat(forger.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
        events.publishDeliveryUpdate(taskId, "the next line")
        await().atMost(Duration.ofSeconds(5)).until { "the next line" in log }
        assertThat(log).doesNotContain("a forged line")
        requireNotNull(watcher.session).disconnect()
    }

    @Test
    fun `a signed-in session follows repository initialisation`() {
        user()
        val client = client(accessToken())

        val progress = client.follow("/topic/project/${SeedTenancy.PROJECT_ID}/delivery/repo-init")
        untilLive(progress) { events.publishRepoInitProgress("core: cloning") }

        assertThat(progress).first().isEqualTo("core: cloning")
        requireNotNull(client.session).disconnect()
    }

    @Test
    fun `a standalone chat streams to its author`() {
        user()
        val chatId = chat(author = email)
        val client = client(accessToken())

        val reply = client.follow("/topic/project/${SeedTenancy.PROJECT_ID}/chat/$chatId")
        untilLive(reply) { events.publishChatUpdate(chatId, "a line of the reply") }

        assertThat(reply).first().isEqualTo("a line of the reply")
        requireNotNull(client.session).disconnect()
    }

    @Test
    fun `a standalone chat streams to a manager`() {
        user()
        seedManager()
        val chatId = chat(author = email)
        val client = client(accessToken(of = manager))

        val reply = client.follow("/topic/project/${SeedTenancy.PROJECT_ID}/chat/$chatId")
        untilLive(reply) { events.publishChatUpdate(chatId, "a line of the reply") }

        assertThat(reply).first().isEqualTo("a line of the reply")
        requireNotNull(client.session).disconnect()
    }

    @Test
    fun `another user's SUBSCRIBE to a standalone chat is refused`() {
        user()
        user(who = colleague)
        val chatId = chat(author = email)
        val client = client(accessToken(of = colleague))

        client.follow("/topic/project/${SeedTenancy.PROJECT_ID}/chat/$chatId")

        assertThat(client.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
    }

    @Test
    fun `a SUBSCRIBE to a chat that does not exist is refused`() {
        seedManager()
        val client = client(accessToken(of = manager))

        client.follow("/topic/project/${SeedTenancy.PROJECT_ID}/chat/${UUID.randomUUID()}")

        assertThat(client.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
    }

    /** Another project's topic is followed only by whom reaches that project: someone in no organization reaches the seed project alone. */
    @Test
    fun `a SUBSCRIBE to a project the user does not reach is refused`() {
        user()
        val client = client(accessToken())

        client.follow(ProjectTopics.repoInit(UUID.randomUUID()))

        assertThat(client.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
    }

    /** The broker matches a pattern against every topic it publishes to: one would follow every chat at once. */
    @Test
    fun `a SUBSCRIBE to a pattern of topics is refused`() {
        user()
        val client = client(accessToken())

        client.follow("/topic/project/${SeedTenancy.PROJECT_ID}/chat/*")

        assertThat(client.refusal()).isIn("Access denied", CLOSED_WITHOUT_ERROR_FRAME)
    }
}
