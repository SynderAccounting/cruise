package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.configuration.ProjectAddress
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.TaskSource
import com.synder.cruise.delivery.dto.ChatApproveRequest
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChatApproveTest {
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

    private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz)

    private fun anyString(): String = ArgumentMatchers.any(String::class.java) ?: ""

    private fun eqStr(v: String): String = ArgumentMatchers.eq(v) ?: v

    private fun eqUuid(v: UUID): UUID = ArgumentMatchers.eq(v) ?: v

    private fun anyOrNull(): String? = ArgumentMatchers.any()

    private fun <T : Any> withId(e: T): T {
        val f =
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
        if (f.get(e) == null) f.set(e, UUID.randomUUID())
        return e
    }

    private fun chat(
        taskId: UUID?,
        title: String = "T",
    ): Chat {
        val c = Chat(taskId = taskId, title = title, repoTargets = "backend", primaryRepo = "backend", createdBy = ME)
        withId(c)
        `when`(chatRepository.findById(c.id!!)).thenReturn(Optional.of(c))
        return c
    }

    private fun assistant(chatId: UUID) = ChatMessage(chatId = chatId, role = ChatMessageRole.ASSISTANT, content = "The brief.")

    @BeforeEach
    fun setUp() {
        // Standalone chats are private to their author, so approve() needs a logged-in principal.
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(ME, null, listOf(SimpleGrantedAuthority("ROLE_USER")))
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
        `when`(chatRepository.save(anyOfType(Chat::class.java))).thenAnswer { it.getArgument(0) }
        // A standalone chat is adopted by the task it spawned unless something adopted it first.
        `when`(chatRepository.adoptIntoTask(anyOfType(UUID::class.java), anyOfType(UUID::class.java), anyString(), anyOfType(Instant::class.java)))
            .thenReturn(1)
        `when`(messageRepository.save(anyOfType(ChatMessage::class.java))).thenAnswer { withId(it.getArgument(0)) }
        `when`(settings.jiraProjectKey()).thenReturn("AIS")
        `when`(jiraCreateFields.resolve(ArgumentMatchers.anyMap(), ArgumentMatchers.anyList())).thenReturn(emptyMap())
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        // approve() leaves an audit note for the aspect, which is not running here — take it, or it rides the
        // shared JUnit thread into the next class (AuditNoteTest asserts a clean thread).
        AuditNote.take()
    }

    @Test
    fun `START_PHASE injects the latest assistant brief into the task phase`() {
        val taskId = UUID.randomUUID()
        val c = chat(taskId)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))

        chatService.approve(c.id!!, ChatApproveRequest("START_PHASE"))

        verify(deliveryService).startPhaseWithContext(taskId, "The brief.")
        verify(messageRepository).save(anyOfType(ChatMessage::class.java)) // SYSTEM note
    }

    /** The start is answered at once and prepared afterwards: what the chat and the answer say is that it was accepted. */
    @Test
    fun `START_PHASE says the phase start was accepted, not that the phase started`() {
        val taskId = UUID.randomUUID()
        val c = chat(taskId)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))
        val notes = mutableListOf<String>()
        `when`(messageRepository.save(anyOfType(ChatMessage::class.java))).thenAnswer {
            notes += (it.getArgument(0) as ChatMessage).content
            withId(it.getArgument(0))
        }

        val resp = chatService.approve(c.id!!, ChatApproveRequest("START_PHASE"))

        assertEquals("The phase start was accepted with the chat's brief.", resp.message)
        assertEquals(listOf("🚀 The start of the current phase was accepted, with the brief"), notes)
    }

    @Test
    fun `START_PHASE is rejected for a standalone chat`() {
        val c = chat(null)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))
        assertThrows(IllegalStateException::class.java) { chatService.approve(c.id!!, ChatApproveRequest("START_PHASE")) }
        verify(deliveryService, never()).startPhaseWithContext(anyOfType(UUID::class.java), anyString())
    }

    /** The delivery task createFromJira would have written, findable by issue key. */
    private fun createdTask(issueKey: String): DeliveryTask {
        val t = withId(DeliveryTask(issueKey = issueKey))
        `when`(taskRepository.findByIssueKey(issueKey)).thenReturn(t)
        return t
    }

    @Test
    fun `CREATE_TASK creates a Jira issue then a delivery task`() {
        val c = chat(null)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))
        `when`(jiraClient.createIssue(anyString(), anyString(), anyString(), anyString(), ArgumentMatchers.anyMap()))
            .thenReturn("ACME-999")
        createdTask("ACME-999")

        val resp = chatService.approve(c.id!!, ChatApproveRequest("CREATE_TASK", title = "New idea"))

        verify(jiraClient).createIssue(anyString(), anyString(), anyString(), anyString(), ArgumentMatchers.anyMap())
        verify(deliveryService).createFromJira(eqStr("ACME-999"), anyOrNull(), anyOfType(TaskSource::class.java))
        assertTrue(resp.message.contains("ACME-999"))
    }

    @Test
    fun `CREATE_TASK adopts the standalone chat into the new task`() {
        val c = chat(null)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))
        `when`(jiraClient.createIssue(anyString(), anyString(), anyString(), anyString(), ArgumentMatchers.anyMap()))
            .thenReturn("ACME-500")
        val task = createdTask("ACME-500")

        val resp = chatService.approve(c.id!!, ChatApproveRequest("CREATE_TASK", title = "Idea"))

        // The chat is now the task's chat, its issue key prefixed so the global list shows it: those two columns alone, as
        // the chat read before Jira made the issue would write back its turn as it was then.
        verify(chatRepository).adoptIntoTask(eqUuid(c.id!!), eqUuid(task.id!!), eqStr("ACME-500: T"), anyOfType(Instant::class.java))
        verify(chatRepository, never()).save(anyOfType(Chat::class.java))
        assertEquals("/o/acme/p/web/delivery/ACME-500?tab=chat", resp.link, "the new task's page, under this project's address")
    }

    /** Adopted meanwhile by a task made from it at the same moment: the second task is created, and left without the chat. */
    @Test
    fun `CREATE_TASK leaves the new task without the chat when another task adopted it meanwhile`() {
        val c = chat(null)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))
        `when`(jiraClient.createIssue(anyString(), anyString(), anyString(), anyString(), ArgumentMatchers.anyMap()))
            .thenReturn("ACME-501")
        createdTask("ACME-501")
        `when`(chatRepository.adoptIntoTask(anyOfType(UUID::class.java), anyOfType(UUID::class.java), anyString(), anyOfType(Instant::class.java)))
            .thenReturn(0)

        val resp = chatService.approve(c.id!!, ChatApproveRequest("CREATE_TASK", title = "Idea"))

        assertEquals("Created ACME-501 from this chat.", resp.message)
        assertEquals("/o/acme/p/web/delivery/ACME-501", resp.link)
    }

    @Test
    fun `CREATE_TASK is refused for a chat that already belongs to a task`() {
        val originalTaskId = UUID.randomUUID()
        val c = chat(originalTaskId)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))

        // A chat belongs to one task, so the second task could never get the conversation: it used to be
        // created anyway and quietly left unlinked, which is a duplicate ticket and nothing else.
        val error =
            assertThrows(IllegalStateException::class.java) {
                chatService.approve(c.id!!, ChatApproveRequest("CREATE_TASK", title = "Spin-off"))
            }

        assertTrue(error.message!!.contains("already belongs to a task"), error.message!!)
        verify(jiraClient, never()).createIssue(anyString(), anyString(), anyString(), anyString(), ArgumentMatchers.anyMap())
        assertEquals(originalTaskId, c.taskId, "and the chat stays where it was")
    }

    @Test
    fun `CREATE_TASK falls back to the list when the delivery task could not be created`() {
        val c = chat(null)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))
        `when`(jiraClient.createIssue(anyString(), anyString(), anyString(), anyString(), ArgumentMatchers.anyMap()))
            .thenReturn("ACME-502")
        `when`(deliveryService.createFromJira(anyString(), anyOrNull(), anyOfType(TaskSource::class.java)))
            .thenThrow(IllegalStateException("Jira sync is down"))

        val resp = chatService.approve(c.id!!, ChatApproveRequest("CREATE_TASK", title = "Idea"))

        assertEquals(null, c.taskId)
        assertEquals("/o/acme/p/web/delivery", resp.link)
        assertTrue(resp.message.contains("ACME-502"), "the Jira issue still exists and must be reported")
    }

    // ── Exporting the brief ──────────────────────────────────────────────────────

    @Test
    fun `SAVE_DOC records the export and hands back no link to follow`() {
        val c = chat(UUID.randomUUID())
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))

        val resp = chatService.approve(c.id!!, ChatApproveRequest("SAVE_DOC"))

        // A link here meant window.open() from an async callback — blocked by pop-up blockers, and a rendered
        // markdown page when it was not. The download is the menu's own <a download> now.
        assertEquals(null, resp.link)
        verify(messageRepository).save(anyOfType(ChatMessage::class.java)) // "📄 Brief exported"
    }

    @Test
    fun `the brief downloads under a name that says which idea it was`() {
        val c = chat(UUID.randomUUID(), title = "ACME-77: Cache the invoice report")
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))

        val brief = chatService.briefDownload(c.id!!)

        assertEquals("acme-77-cache-the-invoice-report-brief.md", brief.fileName)
        assertTrue(brief.markdown.contains("The brief."), brief.markdown)
    }

    @Test
    fun `a title with nothing a file name can keep still produces one`() {
        val c = chat(null, title = "!!! ???")
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(emptyList())

        val brief = chatService.briefDownload(c.id!!)

        assertEquals("chat-brief.md", brief.fileName)
        assertTrue(brief.markdown.contains("No brief yet."), "an empty conversation downloads, it does not fail")
    }

    @Test
    fun `approve requires an assistant reply to use as the brief`() {
        val c = chat(UUID.randomUUID())
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(emptyList())
        assertThrows(IllegalStateException::class.java) { chatService.approve(c.id!!, ChatApproveRequest("SAVE_DOC")) }
    }

    private fun eqRepos(v: List<String>): List<String> = ArgumentMatchers.eq(v) ?: v

    @Test
    fun `CREATE_TASK passes the chat repos to resolve and attaches the summary when requested`() {
        val c = chat(null) // repoTargets = "backend"
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))
        `when`(jiraClient.createIssue(anyString(), anyString(), anyString(), anyString(), ArgumentMatchers.anyMap()))
            .thenReturn("ACME-1")

        chatService.approve(
            c.id!!,
            ChatApproveRequest("CREATE_TASK", title = "T", description = "Full summary", attachSummary = true),
        )

        verify(jiraCreateFields).resolve(ArgumentMatchers.anyMap(), eqRepos(listOf("backend")))
        verify(jiraClient).addAttachment(eqStr("ACME-1"), eqStr("chat-summary.md"), anyOfType(ByteArray::class.java))
    }

    @Test
    fun `CREATE_TASK does not attach the summary by default`() {
        val c = chat(null)
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(c.id!!)).thenReturn(listOf(assistant(c.id!!)))
        `when`(jiraClient.createIssue(anyString(), anyString(), anyString(), anyString(), ArgumentMatchers.anyMap()))
            .thenReturn("ACME-2")

        chatService.approve(c.id!!, ChatApproveRequest("CREATE_TASK", title = "T"))

        verify(jiraClient, never()).addAttachment(anyString(), anyString(), anyOfType(ByteArray::class.java))
    }

    companion object {
        private const val ME = "me@acme.example"
    }
}
