package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.configuration.ProjectAddress
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.domain.ChatTurnStatus
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

// Kotlin rejects the null that bare Mockito matchers return for non-null params (no mockito-kotlin
// here), so coalesce back to a non-null placeholder — the matcher itself is already registered by
// the ArgumentMatchers call. Mirrors the helpers in QaCommentReworkServiceTest.
@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

private fun anyString(): String = ArgumentMatchers.any(String::class.java) ?: ""

private fun anyInstant(): Instant = ArgumentMatchers.any(Instant::class.java) ?: Instant.EPOCH

private fun eqUuid(id: UUID): UUID = ArgumentMatchers.eq(id) ?: id

// contextPreamble is nullable (String?), so a bare any() matcher is fine — no coalesce needed.
private fun anyPreambleOrNull(): String? = ArgumentMatchers.any()

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChatServiceTest {
    @Mock lateinit var chatRepository: ChatRepository

    @Mock lateinit var messageRepository: ChatMessageRepository

    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var runner: ChatSessionRunner

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var deliveryService: DeliveryService

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var jiraCreateFields: JiraCreateFields

    @Mock lateinit var jiraPhaseContextReader: JiraPhaseContextReader

    private lateinit var chatService: ChatService

    private fun <T : Any> withId(entity: T): T {
        val f =
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
        if (f.get(entity) == null) f.set(entity, UUID.randomUUID())
        return entity
    }

    private fun task(): DeliveryTask {
        val t =
            DeliveryTask(
                issueKey = "ACME-7",
                summary = "Do a thing",
                phases = "PLAN,IMPLEMENT",
                phase = DeliveryPhase.PLAN,
                phaseStatus = PhaseStatus.WAITING_APPROVAL,
            )
        withId(t)
        t.repoTargets.add(DeliveryRepoTarget(taskId = t.id!!, repo = "backend", branch = "b"))
        return t
    }

    @org.junit.jupiter.api.AfterEach
    fun clearAuth() {
        SecurityContextHolder.clearContext()
    }

    @BeforeEach
    fun setUp() {
        chatService =
            ChatService(
                chatRepository,
                messageRepository,
                taskRepository,
                runner,
                settings,
                deliveryService,
                jiraClient,
                jiraCreateFields,
                jiraPhaseContextReader,
                ChatVisibility(chatRepository),
                PortalLinks("") { ProjectAddress("acme", "web") },
                org.mockito.Mockito.mock(com.synder.cruise.delivery.service.LocalSessionPolicy::class.java),
            )
        `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        // Every message's turn is free to claim unless a test says otherwise.
        `when`(chatRepository.claimTurn(anyUuid(), anyInstant())).thenReturn(1)
        `when`(chatRepository.save(anyOfType(Chat::class.java))).thenAnswer { withId(it.getArgument<Chat>(0)) }
        `when`(messageRepository.save(anyOfType(ChatMessage::class.java))).thenAnswer { withId(it.getArgument<ChatMessage>(0)) }
    }

    @Test
    fun `getOrCreateForTask creates a chat snapshotting the task repos when none exists`() {
        val t = task()
        `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t))
        `when`(chatRepository.findByTaskId(t.id!!)).thenReturn(null)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(anyUuid())).thenReturn(emptyList())

        val resp = chatService.getOrCreateForTask(t.id!!)

        assertEquals(t.id.toString(), resp.taskId)
        assertEquals(listOf("backend"), resp.repoTargets)
        verify(chatRepository).save(anyOfType(Chat::class.java))
    }

    @Test
    fun `getOrCreateForTask returns the existing chat without creating another`() {
        val t = task()
        val chat = Chat(taskId = t.id, title = "ACME-7", repoTargets = "backend", primaryRepo = "backend")
        withId(chat)
        `when`(chatRepository.findByTaskId(t.id!!)).thenReturn(chat)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!)).thenReturn(emptyList())

        chatService.getOrCreateForTask(t.id!!)

        verify(chatRepository, never()).save(anyOfType(Chat::class.java))
    }

    @Test
    fun `postMessage persists the user message, sets RUNNING, and starts a turn`() {
        val chat = Chat(taskId = UUID.randomUUID(), title = "ACME-7", repoTargets = "backend", primaryRepo = "backend")
        withId(chat)
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!)).thenReturn(emptyList())
        `when`(runner.startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())).thenReturn(true)

        chatService.postMessage(chat.id!!, "hi")

        verify(chatRepository).claimTurn(eqUuid(chat.id!!), anyInstant())
        verify(messageRepository).save(anyOfType(ChatMessage::class.java))
        verify(runner).startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())
        verify(chatRepository, never()).failTurn(anyUuid(), anyInstant())
        // The claim is the turn's only write: the chat read before it is never saved whole.
        verify(chatRepository, never()).save(anyOfType(Chat::class.java))
    }

    /**
     * Two messages sent at once both find the chat free, read before either claims the turn: the claim is one statement, so
     * only one of them gets the turn, and the other is refused as a message sent while a turn runs — with nothing stored, and
     * the turn that runs left alone.
     */
    @Test
    fun `a message whose turn another message claimed first is refused, with nothing stored`() {
        val chat = quietChat()
        `when`(chatRepository.claimTurn(anyUuid(), anyInstant())).thenReturn(0)

        val refused = assertThrows(IllegalStateException::class.java) { chatService.postMessage(chat.id!!, "hi") }

        assertEquals("A response is already being generated for this chat", refused.message)
        verify(messageRepository, never()).save(anyOfType(ChatMessage::class.java))
        verify(runner, never()).startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())
        verify(chatRepository, never()).failTurn(anyUuid(), anyInstant())
        verify(chatRepository, never()).save(anyOfType(Chat::class.java))
    }

    /**
     * Read per turn, not once at creation: a comment added halfway through the conversation is exactly the
     * thing the chat needs to hear about.
     */
    @Test
    fun `a turn on a task chat is given the ticket, read fresh`() {
        val t = task()
        val chat = Chat(taskId = t.id, title = "ACME-7", repoTargets = "backend", primaryRepo = "backend")
        withId(chat)
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))
        `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t))
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!)).thenReturn(emptyList())
        `when`(runner.startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())).thenReturn(true)
        `when`(jiraPhaseContextReader.readForChat("ACME-7"))
            .thenReturn(
                JiraContext(
                    description = "Refunds must appear in the Amazon report",
                    acceptanceCriteria = null,
                    issueType = "Task",
                    affectedProducts = null,
                    priority = null,
                    sourceNotes = listOf("Comments: 2 read, complete."),
                ),
            )

        chatService.postMessage(chat.id!!, "how would you do this?")

        val preamble = ArgumentCaptor.forClass(String::class.java)
        verify(runner).startTurn(anyOfType(Chat::class.java), anyString(), preamble.capture(), anyPreambleOrNull())
        assertTrue(
            preamble.value.contains("Refunds must appear in the Amazon report"),
            "the turn's preamble carries the ticket: ${preamble.value}",
        )
        verify(jiraPhaseContextReader).readForChat("ACME-7")
    }

    /** A standalone chat has no ticket — asking Jira about nothing would be a wasted request per message. */
    @Test
    fun `a standalone chat reads no Jira at all`() {
        // A standalone chat is private to its author, so the turn has to come from them (see isVisible).
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("kate@acme.example", "x", emptyList())
        val chat =
            Chat(taskId = null, title = "My idea", repoTargets = "backend", primaryRepo = "backend", createdBy = "kate@acme.example")
        withId(chat)
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!)).thenReturn(emptyList())
        `when`(runner.startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())).thenReturn(true)

        chatService.postMessage(chat.id!!, "hi")

        verify(jiraPhaseContextReader, never()).readForChat(anyString())
    }

    @Test
    fun `postMessage is rejected while a turn is already running`() {
        val chat =
            Chat(
                taskId = UUID.randomUUID(),
                title = "ACME-7",
                repoTargets = "backend",
                primaryRepo = "backend",
                turnStatus = ChatTurnStatus.RUNNING,
            )
        withId(chat)
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))

        assertThrows(IllegalStateException::class.java) {
            chatService.postMessage(chat.id!!, "hi")
        }
        verify(runner, never()).startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())
    }

    /** Session limits: an organization at its cap of Chat turns is refused before the message is stored. */
    @Test
    fun `a turn past the organization's cap is refused and leaves the chat as it was`() {
        val chat = Chat(taskId = UUID.randomUUID(), title = "ACME-7", repoTargets = "backend", primaryRepo = "backend")
        withId(chat)
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))
        org.mockito.Mockito
            .doThrow(ChatTurnsBusy(2))
            .`when`(runner)
            .checkTurnCap()

        val refused = assertThrows(ChatTurnsBusy::class.java) { chatService.postMessage(chat.id!!, "hi") }

        assertEquals("2 chat replies are already running in your organization — send again when one finishes", refused.message)
        assertEquals(ChatTurnStatus.IDLE, chat.turnStatus)
        verify(messageRepository, never()).save(anyOfType(ChatMessage::class.java))
        verify(runner, never()).startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())
    }

    /** Two messages at once with one place left: the turn that finds it taken is refused as any start is, with the cap's sentence. */
    @Test
    fun `a turn that finds the last place taken at its start is refused with the cap's sentence`() {
        val chat = Chat(taskId = UUID.randomUUID(), title = "ACME-7", repoTargets = "backend", primaryRepo = "backend")
        withId(chat)
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!)).thenReturn(emptyList())
        `when`(runner.startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull()))
            .thenThrow(ChatTurnsBusy(1))
        `when`(chatRepository.failTurn(anyUuid(), anyInstant())).thenReturn(1)

        val refused = assertThrows(ChatTurnsBusy::class.java) { chatService.postMessage(chat.id!!, "hi") }

        assertEquals("1 chat reply is already running in your organization — send again when it finishes", refused.message)
        verify(chatRepository).failTurn(eqUuid(chat.id!!), anyInstant())
        // The chat says why there is no answer to the message it keeps, for everyone who reads it later.
        assertEquals(listOf(refused.message), systemNotes())
    }

    /** A task's chat with no messages yet, open to anyone: a message to it gets as far as starting its turn. */
    private fun quietChat(): Chat {
        val chat = withId(Chat(taskId = UUID.randomUUID(), title = "ACME-7", repoTargets = "backend", primaryRepo = "backend"))
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!)).thenReturn(emptyList())
        return chat
    }

    /** What the portal itself told the chats, in order. */
    private fun systemNotes(): List<String> {
        val saved = ArgumentCaptor.forClass(ChatMessage::class.java)
        verify(messageRepository, atLeastOnce()).save(saved.capture())
        return saved.allValues.filter { it.role == ChatMessageRole.SYSTEM }.map { it.content }
    }

    /** Whatever keeps a claimed turn from starting fails it: a chat left RUNNING would refuse every message after it. */
    @Test
    fun `a turn whose start fails on an error fails with a plain reason, and the error reaches the caller as it was`() {
        val chat = quietChat()
        val error = RuntimeException("the worktree could not be prepared")
        `when`(runner.startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())).thenThrow(error)
        `when`(chatRepository.failTurn(anyUuid(), anyInstant())).thenReturn(1)

        val thrown = assertThrows(RuntimeException::class.java) { chatService.postMessage(chat.id!!, "hi") }

        assertSame(error, thrown)
        verify(chatRepository).failTurn(eqUuid(chat.id!!), anyInstant())
        // What went wrong is the log's, as the answer to the request keeps it from the page: the chat says what to do.
        assertEquals(listOf("The answer could not be started: send the message again."), systemNotes())
    }

    @Test
    fun `a turn whose ticket cannot be read fails as well, and no runner is asked`() {
        val t = task()
        val chat = withId(Chat(taskId = t.id, title = "ACME-7", repoTargets = "backend", primaryRepo = "backend"))
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))
        `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t))
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!)).thenReturn(emptyList())
        val error = RuntimeException("the ticket's description could not be read")
        `when`(jiraPhaseContextReader.readForChat("ACME-7")).thenThrow(error)
        `when`(chatRepository.failTurn(anyUuid(), anyInstant())).thenReturn(1)

        val thrown = assertThrows(RuntimeException::class.java) { chatService.postMessage(chat.id!!, "hi") }

        assertSame(error, thrown)
        verify(chatRepository).failTurn(eqUuid(chat.id!!), anyInstant())
        assertEquals(listOf("The answer could not be started: send the message again."), systemNotes())
        verify(runner, never()).startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())
    }

    @Test
    fun `a turn the runner does not start fails, with why in the chat and the answer it always had`() {
        val chat = quietChat()
        `when`(runner.startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())).thenReturn(false)
        `when`(chatRepository.failTurn(anyUuid(), anyInstant())).thenReturn(1)

        val refused = assertThrows(IllegalStateException::class.java) { chatService.postMessage(chat.id!!, "hi") }

        assertEquals(
            "Could not start the chat's agent — the primary repo may not be initialized, or a turn is already running.",
            refused.message,
        )
        verify(chatRepository).failTurn(eqUuid(chat.id!!), anyInstant())
        assertEquals(listOf(refused.message), systemNotes())
    }

    @Test
    fun `an error while failing the turn is logged, and the caller still hears why the turn did not start`() {
        val chat = quietChat()
        val error = RuntimeException("the worktree could not be prepared")
        `when`(runner.startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())).thenThrow(error)
        `when`(chatRepository.failTurn(anyUuid(), anyInstant())).thenThrow(IllegalStateException("the connection was lost"))

        val thrown = assertThrows(RuntimeException::class.java) { chatService.postMessage(chat.id!!, "hi") }

        assertSame(error, thrown)
    }

    @Test
    fun `createStandalone builds a task-less chat from the given repos`() {
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(listOf("backend", "web", "docs"))

        val resp = chatService.createStandalone("My idea", listOf("backend", " web ", "backend"))

        assertEquals(null, resp.taskId)
        assertEquals(listOf("backend", "web"), resp.repoTargets)
    }

    /** A chat's repositories become the agent's working directory and what it may read: only the project's own, by name. */
    @Test
    fun `createStandalone refuses a repository that is not the project's, and a path in the place of one`() {
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(listOf("backend", "web", "../other-project/core"))

        for (asked in listOf(listOf("mobile"), listOf("backend", "../other-project/core"), listOf(".."), listOf(".projects/acme-web/core"))) {
            val refused = assertThrows(IllegalArgumentException::class.java) { chatService.createStandalone("x", asked) }
            assertEquals("Not a repository of this project: ${asked.filter { it != "backend" }.joinToString(", ")}", refused.message)
        }
        org.mockito.Mockito
            .verify(chatRepository, org.mockito.Mockito.never())
            .save(anyOfType(Chat::class.java))
    }

    /** The service with what a chat can be started on: the choice of a new chat's engine and model is that component's. */
    private fun serviceWith(
        chatModels: ChatModels,
        chatEngines: ChatEngines? = null,
    ) = ChatService(
        chatRepository,
        messageRepository,
        taskRepository,
        runner,
        settings,
        deliveryService,
        jiraClient,
        jiraCreateFields,
        jiraPhaseContextReader,
        ChatVisibility(chatRepository),
        PortalLinks("") { ProjectAddress("acme", "web") },
        org.mockito.Mockito.mock(LocalSessionPolicy::class.java),
        chatModels = chatModels,
        chatEngines = chatEngines,
    )

    /** A task's chat on Gemini — open to the task's people — and the engines as a project with [refusal] for it, or none, has them. */
    private fun geminiChat(refusal: String?): Pair<Chat, ChatEngines> {
        val chat =
            Chat(
                taskId = UUID.randomUUID(),
                title = "An idea",
                repoTargets = "backend",
                primaryRepo = "backend",
                engine = EngineId.GEMINI.id,
                model = "model-d",
            )
        withId(chat)
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!)).thenReturn(emptyList())
        val gemini =
            com.synder.cruise.delivery.engine
                .GeminiEngine { "gemini" }
        val engines = org.mockito.Mockito.mock(ChatEngines::class.java)
        `when`(engines.of(chat)).thenReturn(gemini)
        `when`(engines.refusal(gemini)).thenReturn(refusal)
        `when`(engines.editRefusal(chat)).thenReturn("Edit mode works in a chat on Claude only")
        return chat to engines
    }

    /** A message's gate is its chat's engine's: a project with Gemini and no Claude is not asked for a Claude subscription. */
    @Test
    fun `a message in a chat on Gemini is let in by Gemini's own gate`() {
        val (chat, engines) = geminiChat(refusal = null)
        `when`(runner.startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())).thenReturn(true)

        serviceWith(org.mockito.Mockito.mock(ChatModels::class.java), engines).postMessage(chat.id!!, "hi")

        verify(chatRepository).claimTurn(eqUuid(chat.id!!), anyInstant())
        verify(runner).startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())
    }

    @Test
    fun `a message in a chat whose engine cannot answer now is refused with why, and nothing is stored`() {
        val (chat, engines) = geminiChat(refusal = "Gemini is not connected: set a Gemini API key")

        val refused =
            assertThrows(LocalSessionRefused::class.java) {
                serviceWith(org.mockito.Mockito.mock(ChatModels::class.java), engines).postMessage(chat.id!!, "hi")
            }

        assertEquals("Gemini is not connected: set a Gemini API key", refused.message)
        verify(messageRepository, never()).save(anyOfType(ChatMessage::class.java))
        verify(runner, never()).startTurn(anyOfType(Chat::class.java), anyString(), anyPreambleOrNull(), anyPreambleOrNull())
    }

    @Test
    fun `edit mode is refused in a chat on Gemini with why, and the chat says so beforehand`() {
        val (chat, engines) = geminiChat(refusal = null)
        val service = serviceWith(org.mockito.Mockito.mock(ChatModels::class.java), engines)

        val refused = assertThrows(IllegalStateException::class.java) { service.setEditMode(chat.id!!, true) }

        assertEquals("Edit mode works in a chat on Claude only", refused.message)
        verify(chatRepository, never()).switchEditMode(anyUuid(), ArgumentMatchers.eq(true), anyInstant())
        assertEquals("Edit mode works in a chat on Claude only", service.getChat(chat.id!!).editModeRefusal)
        // Switching it off is never refused.
        assertEquals(false, service.setEditMode(chat.id!!, false).editMode)
    }

    @Test
    fun `a chat keeps the engine and the model it was started on, and says them`() {
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(listOf("backend"))
        val chatModels = org.mockito.Mockito.mock(ChatModels::class.java)
        `when`(chatModels.chosen(EngineId.CLAUDE.id, "model-a")).thenReturn(ChatModel(EngineId.CLAUDE.id, "model-a"))
        `when`(chatModels.nameOf(EngineId.CLAUDE.id)).thenReturn("Claude")
        val saved = ArgumentCaptor.forClass(Chat::class.java)

        val resp = serviceWith(chatModels).createStandalone("My idea", listOf("backend"), EngineId.CLAUDE.id, "model-a")

        verify(chatRepository).save(saved.capture())
        assertEquals(EngineId.CLAUDE.id, saved.value.engine)
        assertEquals("model-a", saved.value.model)
        assertEquals("Claude", resp.engineName)
        assertEquals("model-a", resp.model)
    }

    @Test
    fun `a choice that is refused makes no chat, and the reason is the refusal's`() {
        `when`(settings.getList(DeliverySettingKeys.TARGET_REPOS, emptyList())).thenReturn(listOf("backend"))
        val chatModels = org.mockito.Mockito.mock(ChatModels::class.java)
        `when`(chatModels.chosen(EngineId.CLAUDE.id, "model-z")).thenThrow(IllegalArgumentException("\"model-z\" is not a model offered for Claude"))

        val refused =
            assertThrows(
                IllegalArgumentException::class.java,
            ) { serviceWith(chatModels).createStandalone("x", listOf("backend"), EngineId.CLAUDE.id, "model-z") }

        assertEquals("\"model-z\" is not a model offered for Claude", refused.message)
        verify(chatRepository, never()).save(anyOfType(Chat::class.java))
    }

    @Test
    fun `a task's first message starts its chat on the model picked with it`() {
        val t = task()
        `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t))
        `when`(chatRepository.findByTaskId(t.id!!)).thenReturn(null)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(anyUuid())).thenReturn(emptyList())
        val chatModels = org.mockito.Mockito.mock(ChatModels::class.java)
        `when`(chatModels.chosen(EngineId.CLAUDE.id, "model-a")).thenReturn(ChatModel(EngineId.CLAUDE.id, "model-a"))
        val saved = ArgumentCaptor.forClass(Chat::class.java)

        serviceWith(chatModels).getOrCreateForTask(t.id!!, EngineId.CLAUDE.id, "model-a")

        verify(chatRepository).save(saved.capture())
        assertEquals("model-a", saved.value.model)
    }

    /** A chat goes on as it was started: what a later message names is not even looked at. */
    @Test
    fun `a chat that exists keeps its model whatever a later message names`() {
        val t = task()
        val chat = Chat(taskId = t.id, title = "ACME-7", repoTargets = "backend", primaryRepo = "backend", model = "model-a")
        withId(chat)
        `when`(chatRepository.findByTaskId(t.id!!)).thenReturn(chat)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!)).thenReturn(emptyList())
        val chatModels = org.mockito.Mockito.mock(ChatModels::class.java)

        val resp = serviceWith(chatModels).getOrCreateForTask(t.id!!, EngineId.CLAUDE.id, "model-b")

        assertEquals("model-a", resp.model)
        verify(chatModels, never()).chosen(anyString(), anyString())
        verify(chatRepository, never()).save(anyOfType(Chat::class.java))
    }

    @Test
    fun `createStandalone rejects empty repos`() {
        assertThrows(IllegalArgumentException::class.java) { chatService.createStandalone("x", emptyList()) }
    }

    @Test
    fun `findForTask returns null when no chat exists`() {
        val id = UUID.randomUUID()
        `when`(chatRepository.findByTaskId(id)).thenReturn(null)
        assertNull(chatService.findForTask(id))
    }

    @Test
    fun `listChats names the issue behind a task chat, and no issue for an idea`() {
        // The standalone chat is private to its author, so the listing has to run as them.
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("kate@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_USER")))
        val t = task()
        val taskChat = withId(Chat(taskId = t.id, title = "ACME-7: Do a thing", repoTargets = "backend", primaryRepo = "backend"))
        val idea =
            withId(
                Chat(taskId = null, title = "Idea", repoTargets = "backend", primaryRepo = "backend", createdBy = "kate@acme.example"),
            )
        `when`(chatRepository.findAllByOrderByUpdatedAtDesc()).thenReturn(listOf(taskChat, idea))
        `when`(taskRepository.findAllById(listOf(t.id!!))).thenReturn(listOf(t))
        `when`(messageRepository.countByChatId(anyUuid())).thenReturn(0L)

        val chats = chatService.listChats()

        assertEquals("ACME-7", chats.first { it.taskId != null }.issueKey)
        assertNull(chats.first { it.taskId == null }.issueKey)
    }

    @Test
    fun `a task chat's response names its issue key`() {
        val t = task()
        val chat = withId(Chat(taskId = t.id, title = "ACME-7: Do a thing", repoTargets = "backend", primaryRepo = "backend"))
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))
        `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t))
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!)).thenReturn(emptyList())

        val resp = chatService.getChat(chat.id!!)

        assertEquals("ACME-7", resp.issueKey)
    }

    @Test
    fun `deleteChat removes the messages then the chat`() {
        // A standalone chat is private to its author, so delete needs that author logged in.
        val chat =
            Chat(taskId = null, title = "idea", repoTargets = "backend", primaryRepo = "backend", createdBy = "me@acme.example")
        withId(chat)
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("me@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_USER")))

        chatService.deleteChat(chat.id!!)

        verify(messageRepository).deleteByChatId(chat.id!!)
        verify(chatRepository).delete(chat)
    }

    /**
     * A turn of a chat being deleted is stopped first, and has ended before the rows go: no CLI is left running for a chat
     * that is gone, and nothing the turn writes as it ends comes after the delete.
     */
    @Test
    fun `deleting a chat stops its turn first, then removes the messages and the chat`() {
        val chat = withId(Chat(taskId = null, title = "idea", repoTargets = "backend", primaryRepo = "backend", createdBy = "me@acme.example"))
        `when`(chatRepository.findById(chat.id!!)).thenReturn(Optional.of(chat))
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("me@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_USER")))

        chatService.deleteChat(chat.id!!)

        val order = inOrder(runner, messageRepository, chatRepository)
        order.verify(runner).stopTurn(chat.id!!)
        order.verify(messageRepository).deleteByChatId(chat.id!!)
        order.verify(chatRepository).delete(chat)
    }

    /**
     * The switch is one statement on the mode and the session ([ChatRepository.switchEditMode]); the chat read before it is
     * never saved whole, and the answer is the chat read again, as the statement left it.
     */
    @Test
    fun `setEditMode flips the flag and resets the CLI session in one statement, and answers the chat as it left it`() {
        val taskId = UUID.randomUUID()
        val before =
            withId(Chat(taskId = taskId, title = "t", repoTargets = "backend", primaryRepo = "backend", cliSessionId = UUID.randomUUID()))
        val after = Chat(taskId = taskId, title = "t", repoTargets = "backend", primaryRepo = "backend", editMode = true)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(after, before.id)
        `when`(chatRepository.findById(before.id!!)).thenReturn(Optional.of(before), Optional.of(after))
        `when`(chatRepository.switchEditMode(eqUuid(before.id!!), ArgumentMatchers.eq(true), anyInstant())).thenReturn(1)

        val resp = chatService.setEditMode(before.id!!, true)

        verify(chatRepository).switchEditMode(eqUuid(before.id!!), ArgumentMatchers.eq(true), anyInstant())
        verify(chatRepository, never()).save(anyOfType(Chat::class.java))
        assertEquals(true, resp.editMode)
    }
}
