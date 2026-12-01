package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.engine.ClaudeCreditWatch
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.shared.process.ProcessTree
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.dao.DataIntegrityViolationException

/**
 * A chat deleted while its turn runs has the turn stopped first: its CLI is killed with what it started, and the turn has
 * ended by the time [ChatSessionRunner.stopTurn] returns, as a killed turn ends — what it said so far kept, the chat settled
 * FAILED, its organization's place given back — so the rows the delete then removes are the last the turn wrote. A turn the
 * stop finds still starting, with no CLI yet, does not start at all; and one whose chat is gone by its end still ends as a
 * turn ends. The CLI here is a script that says half an answer, notes its process id and never ends by itself.
 */
class ChatTurnStopTest {
    @TempDir lateinit var repos: File

    private val chatRepository = mock(ChatRepository::class.java)
    private val messageRepository = mock(ChatMessageRepository::class.java)
    private val wsPublisher = mock(WebSocketEventPublisher::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)

    private lateinit var runner: ChatSessionRunner

    /** Where the CLI notes its process id once it has said what it says. */
    private lateinit var pidFile: File

    /** What the chats were told when their turn ended. */
    private val saved = CopyOnWriteArrayList<ChatMessage>()

    /** The chats whose turn's end was announced. */
    private val ended: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** An organization with a session limit of its own, and so a cap of its turns: one. */
    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")

    @BeforeEach
    fun setUp() {
        File(repos, "backend/.git").mkdirs()
        pidFile = File(repos, "cli.pid")
        val cli = File(repos, "claude")
        cli.writeText(
            "#!/bin/sh\n" +
                "echo '{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"half an answer\"}]}}'\n" +
                "echo \$\$ > '${pidFile.path}'\n" +
                "while true; do sleep 1; done\n",
        )
        cli.setExecutable(true)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude")).thenReturn(cli.absolutePath)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, 8)).thenReturn(8)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_MAX_TURNS, 30)).thenReturn(30)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_TURNS_PER_ORGANIZATION, 2)).thenReturn(1)
        doAnswer { (it.getArgument(0) as ChatMessage).also(saved::add) }
            .`when`(messageRepository)
            .save(ArgumentMatchers.any(ChatMessage::class.java))
        doAnswer {
            if (it.getArgument<String>(1) == ChatSessionRunner.DONE_MARKER) ended += it.getArgument<String>(0)
            null
        }.`when`(wsPublisher).publishChatUpdate(ArgumentMatchers.anyString(), ArgumentMatchers.anyString())
        runner =
            ChatSessionRunner(
                chatRepository,
                messageRepository,
                wsPublisher,
                settings,
                mock(DeliveryTaskRepository::class.java),
                mock(SessionWorkspaceManager::class.java),
                mock(ClaudeProcessEnvironment::class.java),
                mock(ClaudeCreditWatch::class.java),
                organizationLimits = { if (it == acme.orgId) 1 else null },
            )
    }

    /** No CLI outlives a test, whatever it asserted. */
    @AfterEach
    fun tearDown() {
        runner.runningChats().forEach(runner::stopTurn)
        pid()?.let { pid -> ProcessHandle.of(pid).ifPresent { ProcessTree.kill(it) } }
        runner.shutdown()
    }

    private fun chat(): Chat {
        val chat = Chat(taskId = null, title = "an idea", repoTargets = "backend", primaryRepo = "backend")
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(chat, UUID.randomUUID())
        return chat
    }

    private fun pid(): Long? =
        pidFile
            .takeIf { it.isFile }
            ?.readText()
            ?.trim()
            ?.toLongOrNull()

    /** The CLI's process id, once it has said its half answer and noted it. */
    private fun awaitPid(): Long {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            pid()?.let { return it }
            Thread.sleep(20)
        }
        throw AssertionError("the chat's CLI never started")
    }

    @Test
    fun `a stopped turn's CLI is gone, and the turn has ended as a killed one does, by the time the stop returns`() {
        val chat = chat()
        val chatId = checkNotNull(chat.id)
        assertThat(TenantContext.run(acme) { runner.startTurn(chat, "hello", null) }).isTrue()
        val pid = awaitPid()

        runner.stopTurn(chatId)

        assertThat(ProcessHandle.of(pid).map { it.isAlive }.orElse(false)).describedAs("the turn's CLI is alive").isFalse()
        assertThat(runner.runningChats()).isEmpty()
        assertThat(ended).contains(chatId.toString())
        verify(chatRepository).failTurn(ArgumentMatchers.eq(chatId) ?: chatId, ArgumentMatchers.any(Instant::class.java) ?: Instant.EPOCH)
        assertThat(saved.map { it.role to it.content }).containsExactly(ChatMessageRole.ASSISTANT to "half an answer")
        // Its organization's place is free again: with a cap of one, the organization's next turn is let in.
        TenantContext.run(acme) { runner.checkTurnCap() }
    }

    @Test
    fun `stopping a chat with no turn running does nothing`() {
        runner.stopTurn(UUID.randomUUID())

        assertThat(saved).isEmpty()
        assertThat(ended).isEmpty()
    }

    /** Until the end of [chatId]'s turn is announced. */
    private fun awaitEnd(chatId: UUID) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            if (chatId.toString() in ended) return
            Thread.sleep(20)
        }
        throw AssertionError("the end of the turn of chat $chatId was never announced")
    }

    /**
     * A chat deleted in the first seconds of its turn — its message's Jira read still under way, before the runner has the
     * turn — has no CLI yet to kill: the stop is kept, and the turn does not start once it gets that far. No CLI runs for the
     * deleted chat, and the organization's place the turn took is given back.
     */
    @Test
    fun `a turn stopped before it reaches the runner does not start, and its place is given back`() {
        val chat = chat()
        runner.stopTurn(checkNotNull(chat.id))

        assertThatThrownBy { TenantContext.run(acme) { runner.startTurn(chat, "hello", null) } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("The answer was stopped before it started: the chat was deleted.")
        assertThat(runner.runningChats()).isEmpty()
        assertThat(pidFile).describedAs("what the turn's CLI notes once it runs").doesNotExist()
        TenantContext.run(acme) { runner.checkTurnCap() }
    }

    /** The same stop while the runner prepares the turn — its worktree, its session — before the CLI starts. */
    @Test
    fun `a turn stopped while the runner prepares it does not start either`() {
        val chat = chat()
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenAnswer {
            runner.stopTurn(checkNotNull(chat.id))
            repos.absolutePath
        }

        assertThatThrownBy { TenantContext.run(acme) { runner.startTurn(chat, "hello", null) } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("The answer was stopped before it started: the chat was deleted.")
        assertThat(runner.runningChats()).isEmpty()
        assertThat(pidFile).describedAs("what the turn's CLI notes once it runs").doesNotExist()
        TenantContext.run(acme) { runner.checkTurnCap() }
    }

    /**
     * A turn whose chat went while it ran — its reply has no chat row to go under any more — still ends as a turn ends: no
     * longer counted as running, its organization's place given back, its end announced. The reply's insert used to throw
     * past all three.
     */
    @Test
    fun `a turn whose chat is gone by its end still ends, and gives back what it held`() {
        File(repos, "claude").writeText(
            "#!/bin/sh\necho '{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"an answer\"}]}}'\n",
        )
        doThrow(DataIntegrityViolationException("insert on table \"chat_messages\" violates foreign key constraint \"fk_chat_messages_chat\""))
            .`when`(messageRepository)
            .save(ArgumentMatchers.any(ChatMessage::class.java))
        val chat = chat()
        val chatId = checkNotNull(chat.id)

        assertThat(TenantContext.run(acme) { runner.startTurn(chat, "hello", null) }).isTrue()
        awaitEnd(chatId)

        assertThat(runner.runningChats()).isEmpty()
        TenantContext.run(acme) { runner.checkTurnCap() }
        // With no reply kept, the turn ends as one with no answer: FAILED, of a chat that no longer has a row to fail.
        verify(chatRepository).failTurn(ArgumentMatchers.eq(chatId) ?: chatId, ArgumentMatchers.any(Instant::class.java) ?: Instant.EPOCH)
    }
}
