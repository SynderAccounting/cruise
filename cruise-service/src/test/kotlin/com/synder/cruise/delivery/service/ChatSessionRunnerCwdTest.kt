package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.domain.ClaudePauseKind
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.engine.ClaudeCredentials
import com.synder.cruise.delivery.engine.ClaudeCreditPauses
import com.synder.cruise.delivery.engine.ClaudeCreditWatch
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.delivery.engine.RunWatch
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.jpa.BaseEntity
import java.io.File
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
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

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

// Mockito forbids mixing raw values with matchers in one stub, so the plain strings need eq() too.
private fun eq(value: String): String = ArgumentMatchers.eq(value) ?: value

/**
 * Where a chat's turn runs. A chat on a task used to read the primary repo's MAIN CLONE, which sits on the
 * base branch — so it could see neither the phase documents in docs/{KEY}/ (committed on the task branch)
 * nor the code the agent had already written, while its own preamble told it to go read them there.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChatSessionRunnerCwdTest {
    @Mock lateinit var chatRepository: ChatRepository

    @Mock lateinit var messageRepository: ChatMessageRepository

    @Mock lateinit var wsPublisher: WebSocketEventPublisher

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var claudeEnvironment: ClaudeProcessEnvironment

    @Mock lateinit var creditWatch: ClaudeCreditWatch

    private lateinit var runner: ChatSessionRunner

    @BeforeEach
    fun setUp() {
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
            )
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
    }

    private fun task(): DeliveryTask {
        val t = DeliveryTask(issueKey = "ACME-7", summary = "Do a thing", phases = "PLAN,IMPLEMENT", phase = DeliveryPhase.PLAN)
        val id = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, id)
        t.repoTargets.add(DeliveryRepoTarget(taskId = id, repo = "backend", branch = "ACME-7-AI-do-a-thing"))
        `when`(taskRepository.findById(id)).thenReturn(Optional.of(t))
        return t
    }

    private fun chat(
        taskId: UUID?,
        editMode: Boolean = false,
    ) = Chat(taskId = taskId, title = "ACME-7", repoTargets = "backend", primaryRepo = "backend", editMode = editMode)

    @Test
    fun `a read-only chat on a task runs in the task branch's worktree`() {
        val t = task()
        `when`(workspaceManager.prepare(eq("backend"), eq("ACME-7-AI-do-a-thing"), anyOfType(WorkspaceSpec::class.java)))
            .thenReturn(".worktrees/ACME-7-AI-do-a-thing/backend")

        val cwd = runner.resolveCwd(chat(t.id), "/opt/repos")

        assertEquals(File("/opt/repos/.worktrees/ACME-7-AI-do-a-thing/backend"), cwd)
    }

    @Test
    fun `an edit-mode chat on a task still runs in the worktree`() {
        val t = task()
        `when`(workspaceManager.prepare(eq("backend"), eq("ACME-7-AI-do-a-thing"), anyOfType(WorkspaceSpec::class.java)))
            .thenReturn(".worktrees/ACME-7-AI-do-a-thing/backend")

        val cwd = runner.resolveCwd(chat(t.id, editMode = true), "/opt/repos")

        assertEquals(File("/opt/repos/.worktrees/ACME-7-AI-do-a-thing/backend"), cwd)
    }

    @Test
    fun `a standalone chat keeps reading the primary repo's main clone`() {
        val cwd = runner.resolveCwd(chat(taskId = null), "/opt/repos")

        assertEquals(File("/opt/repos/backend"), cwd)
    }

    /** A chat saved with a path in the place of a repository — before names were checked — runs nowhere. */
    @Test
    fun `a chat whose repository is a path has no working directory`() {
        for (path in listOf("../other-project/core", "..", ".projects/acme-web/core")) {
            val saved = Chat(taskId = null, title = "x", repoTargets = path, primaryRepo = path)

            val refused = assertThrows(IllegalArgumentException::class.java) { runner.resolveCwd(saved, "/opt/repos") }
            assertTrue(refused.message!!.contains("is not a repository's name"), refused.message)
        }
    }

    /** Reading the base branch is worse than reading the task branch, but far better than no answer at all. */
    @Test
    fun `a read-only chat falls back to the main clone when the worktree cannot be prepared`() {
        val t = task()
        `when`(workspaceManager.prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyOfType(WorkspaceSpec::class.java)))
            .thenThrow(IllegalStateException("git worktree add failed"))

        val cwd = runner.resolveCwd(chat(t.id), "/opt/repos")

        assertEquals(File("/opt/repos/backend"), cwd)
    }

    /** Edit mode must never degrade to the shared clone: its writes would land on everyone's base branch. */
    @Test
    fun `an edit-mode chat refuses to fall back to the main clone`() {
        val t = task()
        `when`(workspaceManager.prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyOfType(WorkspaceSpec::class.java)))
            .thenThrow(IllegalStateException("git worktree add failed"))

        assertThrows(IllegalStateException::class.java) { runner.resolveCwd(chat(t.id, editMode = true), "/opt/repos") }
    }

    /** A turn's CLI runs with what the chat's project's Claude environment puts in — the place `--resume` finds it too. */
    @Test
    fun `a turn's CLI signs in with its project's Claude environment`(
        @TempDir repos: File,
    ) {
        File(repos, "backend/.git").mkdirs()
        val noted = File(repos, "token")
        val cli = File(repos, "claude").apply { writeText("#!/bin/sh\nprintf '%s' \"\$CLAUDE_CODE_OAUTH_TOKEN\" > '${noted.path}'\n") }
        cli.setExecutable(true)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude")).thenReturn(cli.absolutePath)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, 8)).thenReturn(8)
        doAnswer {
            @Suppress("UNCHECKED_CAST")
            (it.getArgument(0) as MutableMap<String, String>)["CLAUDE_CODE_OAUTH_TOKEN"] = "project-token"
            null
        }.`when`(claudeEnvironment).apply(ArgumentMatchers.anyMap())
        val chat = chat(taskId = null)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(chat, UUID.randomUUID())

        assertTrue(runner.startTurn(chat, "hello", null))

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (noted.length() == 0L && System.nanoTime() < deadline) Thread.sleep(20)
        assertEquals("project-token", noted.readText())
        runner.shutdown()
    }

    /**
     * Claude API key: a credential removed — or the method switched — since the gate let the turn in refuses the
     * turn with the gate's own sentence, which the chat shows, and starts no CLI.
     */
    @Test
    fun `a turn whose Claude credential went since the gate is refused with why, and starts nothing`(
        @TempDir repos: File,
    ) {
        File(repos, "backend/.git").mkdirs()
        val started = File(repos, "started")
        val cli = File(repos, "claude").apply { writeText("#!/bin/sh\ntouch '${started.path}'\n") }
        cli.setExecutable(true)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude")).thenReturn(cli.absolutePath)
        doAnswer { throw IllegalStateException(ClaudeCredentials.API_KEY_REQUIRED) }.`when`(claudeEnvironment).apply(ArgumentMatchers.anyMap())
        val chat = chat(taskId = null)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(chat, UUID.randomUUID())

        val refused = runCatching { runner.startTurn(chat, "hello", null) }.exceptionOrNull()

        assertTrue(refused is LocalSessionRefused && refused.message == ClaudeCredentials.API_KEY_REQUIRED, "$refused")
        assertFalse(started.exists())
        runner.shutdown()
    }

    /** A turn's output is watched for its subscription's credit running out, as a session's is: each line, then the end. */
    @Test
    fun `a turn's output is watched with the environment it signed in with`(
        @TempDir repos: File,
    ) {
        File(repos, "backend/.git").mkdirs()
        val cli = File(repos, "claude").apply { writeText("#!/bin/sh\necho 'Credit balance is too low'\nexit 1\n") }
        cli.setExecutable(true)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude")).thenReturn(cli.absolutePath)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, 8)).thenReturn(8)
        doAnswer {
            @Suppress("UNCHECKED_CAST")
            (it.getArgument(0) as MutableMap<String, String>)["CLAUDE_CODE_OAUTH_TOKEN"] = "project-token"
            null
        }.`when`(claudeEnvironment).apply(ArgumentMatchers.anyMap())
        val heard = CopyOnWriteArrayList<String>()
        val ended = CompletableFuture<Boolean>()
        val signedInWith = CompletableFuture<String?>()
        doAnswer {
            @Suppress("UNCHECKED_CAST")
            signedInWith.complete((it.getArgument(0) as Map<String, String>)["CLAUDE_CODE_OAUTH_TOKEN"])
            object : RunWatch {
                override fun line(rawLine: String): String? = null.also { heard += rawLine }

                override fun ended(failed: Boolean) {
                    ended.complete(failed)
                }
            }
        }.`when`(creditWatch).watch(ArgumentMatchers.anyMap(), ArgumentMatchers.isNull())
        val chat = chat(taskId = null)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(chat, UUID.randomUUID())

        assertTrue(runner.startTurn(chat, "hello", null))

        assertTrue(ended.get(10, TimeUnit.SECONDS))
        assertEquals("project-token", signedInWith.get(1, TimeUnit.SECONDS))
        assertEquals(listOf("Credit balance is too low"), heard.toList())
        runner.shutdown()
    }

    /**
     * A turn that Claude's limit ended says so in the chat, in the portal's words, instead of failing with
     * nothing to show — and the CLI's line about the limit is not taken for the agent's reply.
     */
    @Test
    fun `a turn that Claude's limit ends says so in the chat, and the CLI's line is no reply`(
        @TempDir repos: File,
    ) {
        assertEquals(listOf(ChatMessageRole.SYSTEM to ClaudeCreditPauses.LIMIT_REACHED), turnEndedByLimit(repos, kind = null))
    }

    /** Claude API key: a turn that a pause of its API key ended says it waits for the key, not for a subscription. */
    @Test
    fun `a turn that an API key's pause ends says it waits for the key`(
        @TempDir repos: File,
    ) {
        assertEquals(
            listOf(ChatMessageRole.SYSTEM to ClaudeCreditPauses.API_KEY_LIMIT_REACHED),
            turnEndedByLimit(repos, ClaudePauseKind.CREDIT),
        )
    }

    /** A turn whose CLI says the usage limit was reached, watched by a watch that pauses for [kind]: what the chat was told. */
    private fun turnEndedByLimit(
        repos: File,
        kind: ClaudePauseKind?,
    ): List<Pair<ChatMessageRole, String>> {
        File(repos, "backend/.git").mkdirs()
        val said = "Claude AI usage limit reached|1761451200"
        val limit = """{"type":"assistant","message":{"content":[{"type":"text","text":"$said"}]},"error":"rate_limit"}"""
        val cli = File(repos, "claude").apply { writeText("#!/bin/sh\necho '$limit'\nexit 1\n") }
        cli.setExecutable(true)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude")).thenReturn(cli.absolutePath)
        `when`(settings.getInt(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, 8)).thenReturn(8)
        doAnswer {
            object : RunWatch {
                private var paused = false

                override val pausedKind: ClaudePauseKind? get() = kind.takeIf { paused }

                override fun line(rawLine: String): String? = "PAUSED".takeIf { "usage limit reached" in rawLine }?.also { paused = true }

                override fun ended(failed: Boolean) {}
            }
        }.`when`(creditWatch).watch(ArgumentMatchers.anyMap(), ArgumentMatchers.isNull())
        val saved = CopyOnWriteArrayList<ChatMessage>()
        doAnswer { invocation ->
            val message = invocation.getArgument<ChatMessage>(0)
            saved += message
            message
        }.`when`(messageRepository).save(anyOfType(ChatMessage::class.java))
        val done = CompletableFuture<Boolean>()
        doAnswer {
            if (it.getArgument<String>(1) == ChatSessionRunner.DONE_MARKER) done.complete(true)
            null
        }.`when`(wsPublisher).publishChatUpdate(ArgumentMatchers.anyString(), ArgumentMatchers.anyString())
        val chat = chat(taskId = null)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(chat, UUID.randomUUID())

        assertTrue(runner.startTurn(chat, "hello", null))

        assertTrue(done.get(10, TimeUnit.SECONDS))
        runner.shutdown()
        return saved.map { it.role to it.content }
    }
}
