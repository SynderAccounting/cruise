package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.configuration.ProjectAddress
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

/**
 * Standalone chat sessions are private to their author; MANAGER sees all. Chats attached to a
 * delivery task are shared team work and stay visible to everyone.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChatPermissionsTest {
    @Mock lateinit var chatRepository: ChatRepository

    @Mock lateinit var messageRepository: ChatMessageRepository

    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var runner: ChatSessionRunner

    @Mock lateinit var settings: com.synder.cruise.delivery.config.DeliverySettingsResolver

    @Mock lateinit var deliveryService: DeliveryService

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var jiraCreateFields: JiraCreateFields

    @Mock lateinit var jiraPhaseContextReader: JiraPhaseContextReader

    private lateinit var chatService: ChatService

    private fun <T : Any> withId(e: T): T {
        val f =
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
        if (f.get(e) == null) f.set(e, UUID.randomUUID())
        return e
    }

    private fun authAs(
        email: String,
        role: String = "ROLE_USER",
    ) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(email, null, listOf(SimpleGrantedAuthority(role)))
    }

    private fun chat(
        owner: String?,
        taskId: UUID? = null,
        title: String = "T",
    ): Chat {
        val c = withId(Chat(taskId = taskId, title = title, repoTargets = "backend", primaryRepo = "backend", createdBy = owner))
        `when`(chatRepository.findById(c.id!!)).thenReturn(Optional.of(c))
        return c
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
        `when`(messageRepository.countByChatId(ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0))).thenReturn(0)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)))
            .thenReturn(listOf(withId(ChatMessage(chatId = UUID.randomUUID(), role = ChatMessageRole.ASSISTANT, content = "brief"))))
        authAs("me@acme.example")
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
    }

    @Test
    fun `the list hides other users' standalone sessions`() {
        val mine = chat("me@acme.example", title = "mine")
        val theirs = chat("colleague@acme.example", title = "theirs")
        val taskChat = chat("colleague@acme.example", taskId = UUID.randomUUID(), title = "task chat")
        `when`(chatRepository.findAllByOrderByUpdatedAtDesc()).thenReturn(listOf(mine, theirs, taskChat))

        val titles = chatService.listChats().map { it.title }

        assertEquals(listOf("mine", "task chat"), titles, "a colleague's standalone session must not appear")
    }

    @Test
    fun `an admin sees every session`() {
        authAs("boss@acme.example", "ROLE_MANAGER")
        val mine = chat("me@acme.example", title = "mine")
        val theirs = chat("colleague@acme.example", title = "theirs")
        `when`(chatRepository.findAllByOrderByUpdatedAtDesc()).thenReturn(listOf(mine, theirs))

        assertEquals(listOf("mine", "theirs"), chatService.listChats().map { it.title })
    }

    /** Chats are per project, and a project manager of the project sees every session of it. */
    @Test
    fun `a project manager sees every session of their project`() {
        authAs("pia@acme.example", "ROLE_PROJECT_MANAGER")
        val theirs = chat("colleague@acme.example", title = "theirs")
        val orphan = chat(null, title = "orphan")
        `when`(chatRepository.findAllByOrderByUpdatedAtDesc()).thenReturn(listOf(theirs, orphan))

        assertEquals(listOf("theirs", "orphan"), chatService.listChats().map { it.title })
        assertEquals("theirs", chatService.getChat(theirs.id!!).title)
    }

    @Test
    fun `a session with no recorded author is admin-only`() {
        val orphan = chat(null, title = "orphan")
        `when`(chatRepository.findAllByOrderByUpdatedAtDesc()).thenReturn(listOf(orphan))

        assertEquals(emptyList<String>(), chatService.listChats().map { it.title })
        assertThrows(AccessDeniedException::class.java) { chatService.getChat(orphan.id!!) }

        authAs("boss@acme.example", "ROLE_MANAGER")
        assertEquals(listOf("orphan"), chatService.listChats().map { it.title })
    }

    @Test
    fun `reading a colleague's standalone session by id is refused`() {
        val theirs = chat("colleague@acme.example")

        assertThrows(AccessDeniedException::class.java) { chatService.getChat(theirs.id!!) }
        assertThrows(AccessDeniedException::class.java) { chatService.briefDownload(theirs.id!!) }
        assertThrows(AccessDeniedException::class.java) { chatService.generateSummary(theirs.id!!) }
    }

    @Test
    fun `writing to a colleague's standalone session by id is refused`() {
        val theirs = chat("colleague@acme.example")

        assertThrows(AccessDeniedException::class.java) { chatService.postMessage(theirs.id!!, "hi") }
        assertThrows(AccessDeniedException::class.java) { chatService.deleteChat(theirs.id!!) }
        assertThrows(AccessDeniedException::class.java) { chatService.setEditMode(theirs.id!!, true) }
        // A delete refused stops no turn of the colleague's either.
        verify(runner, never()).stopTurn(theirs.id!!)
    }

    @Test
    fun `an admin can open a colleague's standalone session`() {
        authAs("boss@acme.example", "ROLE_MANAGER")
        val theirs = chat("colleague@acme.example")

        assertEquals(theirs.id!!.toString(), chatService.getChat(theirs.id!!).id)
    }

    @Test
    fun `my own standalone session stays open to me`() {
        val mine = chat("me@acme.example")

        assertEquals(mine.id!!.toString(), chatService.getChat(mine.id!!).id)
    }

    @Test
    fun `a task's session is readable by anyone who can see the task`() {
        val taskChat = chat("colleague@acme.example", taskId = UUID.randomUUID())

        assertEquals(taskChat.id!!.toString(), chatService.getChat(taskChat.id!!).id)
    }

    @Test
    fun `the owner is reported so admins can tell whose session it is`() {
        val mine = chat("me@acme.example")
        `when`(chatRepository.findAllByOrderByUpdatedAtDesc()).thenReturn(listOf(mine))

        assertEquals("me@acme.example", chatService.listChats().single().createdBy)
        assertEquals("me@acme.example", chatService.getChat(mine.id!!).createdBy)
    }
}
