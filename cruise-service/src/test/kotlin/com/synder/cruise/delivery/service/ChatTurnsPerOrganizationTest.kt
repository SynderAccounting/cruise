package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.engine.ClaudeCreditWatch
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/**
 * Session limits: how many Chat turns one organization with a session limit of its own may have running at
 * once (`delivery.chat-turns-per-organization`); one with none — the seed organization — is not capped. A turn is a Claude CLI
 * of its own, outside the session slots: here a script that waits until the test lets it answer, so the turns it starts
 * stay running while the cap is asked. Every one of them has ended before the test does.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChatTurnsPerOrganizationTest {
    @Mock lateinit var chatRepository: ChatRepository

    @Mock lateinit var messageRepository: ChatMessageRepository

    @Mock lateinit var wsPublisher: WebSocketEventPublisher

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var claudeEnvironment: ClaudeProcessEnvironment

    @Mock lateinit var creditWatch: ClaudeCreditWatch

    @TempDir lateinit var repos: File

    private lateinit var runner: ChatSessionRunner

    /** Once it exists, every turn's CLI answers and ends. */
    private lateinit var release: File

    /** The chats whose turn has ended. */
    private val ended: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
    private val globex = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex")

    /** An organization with no session limit of its own, as the seed organization has none. */
    private val unlimited = Tenant(UUID.randomUUID(), UUID.randomUUID(), "unlimited")

    /** Each organization's own session limit; [unlimited] has none. */
    private val limits = mapOf(acme.orgId to 1, globex.orgId to 3)

    @BeforeEach
    fun setUp() {
        File(repos, "backend/.git").mkdirs()
        release = File(repos, "release")
        val cli = File(repos, "claude")
        cli.writeText(
            "#!/bin/sh\nwhile [ ! -e '${release.path}' ]; do sleep 1; done\n" +
                "echo '{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"an answer\"}]}}'\n",
        )
        cli.setExecutable(true)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude")).thenReturn(cli.absolutePath)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, 8)).thenReturn(8)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_MAX_TURNS, 30)).thenReturn(30)
        cap(2)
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
                taskRepository,
                workspaceManager,
                claudeEnvironment,
                creditWatch,
                organizationLimits = { limits[it] },
            )
    }

    /**
     * No CLI outlives a test: they all answer once [release] exists, and the test waits for each to end — before its
     * temporary directory, and the file the scripts wait for with it, is deleted.
     */
    @AfterEach
    fun tearDown() {
        release.createNewFile()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (runner.runningChats().isNotEmpty() && System.nanoTime() < deadline) Thread.sleep(50)
        runner.shutdown()
        assertThat(runner.runningChats()).describedAs("a turn's CLI still running after the test").isEmpty()
    }

    private fun cap(turns: Int) {
        `when`(settings.getInt(DeliverySettingKeys.CHAT_TURNS_PER_ORGANIZATION, 2)).thenReturn(turns)
    }

    private fun chat(primaryRepo: String = "backend"): Chat {
        val chat = Chat(taskId = null, title = "an idea", repoTargets = primaryRepo, primaryRepo = primaryRepo)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(chat, UUID.randomUUID())
        return chat
    }

    private fun start(
        tenant: Tenant?,
        chat: Chat,
    ): Boolean = TenantContext.run(tenant) { runner.startTurn(chat, "hello", null) }

    private fun awaitEnded(vararg chats: Chat) {
        val ids = chats.map { it.id.toString() }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!ended.containsAll(ids) && System.nanoTime() < deadline) Thread.sleep(20)
        assertThat(ended).containsAll(ids)
    }

    @Test
    fun `an organization's turns past the cap are refused while another organization's start, and an ended turn frees its place`() {
        val first = chat()
        val second = chat()
        val third = chat()
        val globexChat = chat()

        assertThat(start(acme, first)).isTrue()
        assertThat(start(acme, second)).isTrue()

        assertThatThrownBy { TenantContext.run(acme) { runner.checkTurnCap() } }
            .isInstanceOf(ChatTurnsBusy::class.java)
            .hasMessage("2 chat replies are already running in your organization — send again when one finishes")
        assertThatThrownBy { start(acme, third) }.isInstanceOf(ChatTurnsBusy::class.java)
        TenantContext.run(globex) { runner.checkTurnCap() }
        assertThat(start(globex, globexChat)).isTrue()

        release.createNewFile()
        awaitEnded(first, second, globexChat)

        TenantContext.run(acme) { runner.checkTurnCap() }
        assertThat(start(acme, third)).isTrue()
        awaitEnded(third)
    }

    @Test
    fun `a turn that does not start gives its place back`() {
        cap(1)

        assertThat(start(acme, chat(primaryRepo = "never-cloned"))).describedAs("its repository is not initialized").isFalse()

        TenantContext.run(acme) { runner.checkTurnCap() }
        assertThat(start(acme, chat())).isTrue()
        assertThatThrownBy { start(acme, chat()) }
            .isInstanceOf(ChatTurnsBusy::class.java)
            .hasMessage("1 chat reply is already running in your organization — send again when it finishes")
    }

    /**
     * An organization with no session limit of its own — the seed organization — runs its turns as it always did, and so does work
     * of no organization's; a cap below 1 reads as the default, 2.
     */
    @Test
    fun `an organization with no limit of its own is not capped, nor is work of none, and a cap below 1 reads as 2`() {
        cap(0)

        repeat(3) {
            TenantContext.run(unlimited) { runner.checkTurnCap() }
            assertThat(start(unlimited, chat())).isTrue()
        }
        repeat(3) { assertThat(start(null, chat())).isTrue() }
        assertThat(start(acme, chat())).isTrue()
        assertThat(start(acme, chat())).isTrue()
        assertThatThrownBy { start(acme, chat()) }.isInstanceOf(ChatTurnsBusy::class.java)
    }
}
