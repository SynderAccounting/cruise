package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatMessage
import com.synder.cruise.delivery.domain.ChatMessageRole
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.ClaudeCreditWatch
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.delivery.engine.CodexEngine
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.engine.GeminiEngine
import com.synder.cruise.delivery.process.AgentRun
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.delivery.process.SandboxConfinement
import com.synder.cruise.delivery.process.SandboxLayout
import com.synder.cruise.delivery.repository.ChatMessageRepository
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.shared.jpa.BaseEntity
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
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
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

@Suppress("UNCHECKED_CAST")
private fun <T> anyOf(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/**
 * A chat's turn on Codex and on Gemini, start to end, with a script in the place of each CLI and one in the place of
 * bwrap that notes its arguments and runs what follows them: the CLI is started in a project the sandbox shows read-only,
 * signed in as the project signs that engine in, handed the whole conversation — and its reply is what the chat keeps.
 */
class ChatSandboxedTurnTest {
    @TempDir lateinit var root: File

    private val chatRepository = mock(ChatRepository::class.java)
    private val messageRepository = mock(ChatMessageRepository::class.java)
    private val wsPublisher = mock(WebSocketEventPublisher::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val credentials = mock(CredentialResolver::class.java)
    private val connected = mock(ConnectedEngines::class.java)

    /** What the chat was told when its turn ended, and what was shown while it ran. */
    private val saved = CopyOnWriteArrayList<ChatMessage>()
    private val shown = CopyOnWriteArrayList<String>()
    private val done = CompletableFuture<Boolean>()

    private lateinit var runner: ChatSessionRunner
    private lateinit var engines: ChatEngines

    /** Whether the sandbox can run on this (stand-in) server. The sessions' own switch is off throughout. */
    private var sandboxed = true

    private val bwrapArguments get() = File(root, "bwrap-arguments").readLines()

    @BeforeEach
    fun setUp() {
        File(root, "web/.git").mkdirs()
        File(root, "api").mkdirs()
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(root.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.ENGINE_AUTH, "{}")).thenReturn("{}")
        `when`(settings.getString(DeliverySettingKeys.MODELS_BY_PHASE, "{}")).thenReturn("{}")
        `when`(settings.getInt(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES, 8)).thenReturn(8)
        `when`(credentials.resolveOrNull(IntegrationKeys.OPENAI_API_KEY)).thenReturn("the-openai-key")
        `when`(credentials.resolveOrNull(IntegrationKeys.GEMINI_API_KEY)).thenReturn("the-gemini-key")
        doAnswer { (it.getArgument(0) as ChatMessage).also(saved::add) }.`when`(messageRepository).save(anyOf(ChatMessage::class.java))
        doAnswer {
            val piece = it.getArgument<String>(1)
            if (piece == ChatSessionRunner.DONE_MARKER) done.complete(true) else shown += piece
            null
        }.`when`(wsPublisher).publishChatUpdate(ArgumentMatchers.anyString(), ArgumentMatchers.anyString())

        // In the place of bwrap: notes how the run was laid out, then runs the CLI as it is.
        val bwrap =
            script(
                "bwrap",
                """printf '%s\n' "${'$'}@" > '${root.path}/bwrap-arguments'
                |while [ "${'$'}#" -gt 0 ] && [ "${'$'}1" != "--" ]; do shift; done
                |shift
                |exec "${'$'}@"
                """.trimMargin(),
            )
        val runs =
            object : AgentRuns {
                override fun refusal(): String? = null

                override fun sandboxed(): Boolean = false

                override fun open(environment: MutableMap<String, String>): AgentRun = error("a chat's turn on Codex or Gemini opens a confined run")

                override fun confinedRefusal(): String? =
                    if (sandboxed) null else "the session sandbox cannot run on this server: bwrap is not installed"

                override fun openConfined(environment: MutableMap<String, String>): AgentRun {
                    confinedRefusal()?.let { throw LocalSessionRefused(it) }
                    val home = File(root, ".home").apply { mkdirs() }
                    val temp = File(root, ".tmp/run-1").apply { mkdirs() }
                    environment["HOME"] = home.path
                    val layout =
                        SandboxLayout(
                            emptyList(),
                            emptyList(),
                            reposBase = root,
                            projectRoot = root,
                            rootProject = false,
                            temp = temp,
                            workDir = root,
                        )
                    return AgentRun(temp, root, SandboxConfinement(bwrap.path, layout))
                }
            }
        val registry =
            AgentEngineRegistry(
                listOf(ClaudeEngine({}) { "claude" }, CodexEngine { File(root, "codex").path }, GeminiEngine { File(root, "gemini").path }),
            )
        engines = ChatEngines(registry, EngineSelector(registry, settings), connected, runs, credentials)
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
                runs,
                engines = engines,
            )
    }

    @AfterEach
    fun tearDown() {
        runner.shutdown()
    }

    private fun script(
        name: String,
        body: String,
    ): File =
        File(root, name).apply {
            writeText("#!/bin/sh\n$body\n")
            setExecutable(true)
        }

    private fun chat(
        engine: String,
        model: String? = null,
        editMode: Boolean = false,
    ): Chat {
        val chat =
            Chat(
                taskId = null,
                title = "An idea",
                repoTargets = "web, api",
                primaryRepo = "web",
                editMode = editMode,
                engine = engine,
                model = model,
            )
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(chat, UUID.randomUUID())
        return chat
    }

    private fun said(vararg messages: Pair<ChatMessageRole, String>): List<ChatMessage> =
        messages.map { (role, content) -> ChatMessage(chatId = UUID.randomUUID(), role = role, content = content) }

    /** The last argument a CLI was started with — its prompt — as its stand-in noted it. */
    private val prompt get() = File(root, "prompt").readText()

    @Test
    fun `a turn on Codex runs in a read-only project, is handed the conversation, and its reply is the file the CLI left`() {
        script(
            "codex",
            """for a in "${'$'}@"; do last="${'$'}a"; done
            |printf '%s' "${'$'}last" > '${root.path}/prompt'
            |printf '%s\n' "${'$'}@" > '${root.path}/codex-arguments'
            |printf '%s' "${'$'}OPENAI_API_KEY" > '${root.path}/signed-in-with'
            |answer=""; prev=""
            |for a in "${'$'}@"; do if [ "${'$'}prev" = "--output-last-message" ]; then answer="${'$'}a"; fi; prev="${'$'}a"; done
            |echo '{"type":"thread.started","thread_id":"t-1"}'
            |echo '{"type":"item.started","item":{"id":"i1","type":"command_execution","command":"rg refund"}}'
            |echo '{"type":"item.completed","item":{"id":"i2","type":"agent_message","text":"Partial ones too."}}'
            |printf 'Partial ones too — netted per line.' > "${'$'}answer"
            """.trimMargin(),
        )
        val chat = chat(EngineId.CODEX.id, model = "model-c")
        `when`(messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!)).thenReturn(
            said(
                ChatMessageRole.USER to "Where are refunds netted?",
                ChatMessageRole.ASSISTANT to "In SettlementReport.",
                ChatMessageRole.SYSTEM to "📄 Brief exported",
                ChatMessageRole.USER to "And partial ones?",
            ),
        )

        assertThat(runner.startTurn(chat, "And partial ones?", "PREAMBLE")).isTrue()
        assertThat(done.get(15, TimeUnit.SECONDS)).isTrue()

        // The reply is the CLI's last message, whole — not the pieces its events carried.
        assertThat(saved.map { it.role to it.content }).containsExactly(ChatMessageRole.ASSISTANT to "Partial ones too — netted per line.")
        assertThat(shown).contains("🔧 shell(rg refund)\n", "Partial ones too.\n\n")
        // Handed the whole conversation: what was said before, without the portal's own notes, then the new message once.
        assertThat(prompt)
            .startsWith("PREAMBLE\n\nYou read and search by running commands")
            .contains("[USER]\nWhere are refunds netted?\n\n[YOU]\nIn SettlementReport.\n\nTHE NEW MESSAGE:\nAnd partial ones?")
            .doesNotContain("Brief exported")
        assertThat(Regex("And partial ones\\?").findAll(prompt).count()).isEqualTo(1)
        // Signed in as the project signs Codex in, on the chat's model, with every permission of the CLI —
        assertThat(File(root, "signed-in-with")).hasContent("the-openai-key")
        assertThat(File(root, "codex-arguments").readLines().take(7))
            .containsExactly(
                "exec",
                "--model",
                "model-c",
                "--json",
                "--dangerously-bypass-approvals-and-sandbox",
                "--ephemeral",
                "--output-last-message",
            )
        // — in a project the sandbox shows read-only, with the CLI's home and the run's directory alone writable.
        val project = root.absoluteFile.normalize().path
        assertThat(bwrapArguments.windowed(3)).contains(
            listOf("--ro-bind", project, project),
            listOf("--bind", "$project/.home", "$project/.home"),
            listOf("--bind", "$project/.tmp/run-1", "$project/.tmp/run-1"),
        )
        assertThat(bwrapArguments.windowed(3)).doesNotContain(listOf("--bind", project, project))
        verify(chatRepository, never()).save(anyOf(Chat::class.java))
    }

    @Test
    fun `a turn on Gemini is a session's command, and its reply is the assistant's pieces put together`() {
        script(
            "gemini",
            """for a in "${'$'}@"; do last="${'$'}a"; done
            |printf '%s' "${'$'}last" > '${root.path}/prompt'
            |printf '%s\n' "${'$'}@" > '${root.path}/gemini-arguments'
            |printf '%s' "${'$'}GEMINI_API_KEY" > '${root.path}/signed-in-with'
            |echo '{"type":"init","session_id":"s","model":"model-d"}'
            |echo '{"type":"message","role":"user","content":"the prompt"}'
            |echo '{"type":"tool_use","tool_name":"read_file","tool_id":"t1","parameters":{"file_path":"src/Report.kt"}}'
            |echo '{"type":"message","role":"assistant","content":"Refunds are ","delta":true}'
            |echo '{"type":"message","role":"assistant","content":"netted per line.","delta":true}'
            |echo '{"type":"result","status":"success","stats":{}}'
            """.trimMargin(),
        )
        val chat = chat(EngineId.GEMINI.id, model = "model-d")
        `when`(
            messageRepository.findByChatIdOrderByCreatedAtAsc(chat.id!!),
        ).thenReturn(said(ChatMessageRole.USER to "Where are refunds netted?"))

        assertThat(runner.startTurn(chat, "Where are refunds netted?", "PREAMBLE")).isTrue()
        assertThat(done.get(15, TimeUnit.SECONDS)).isTrue()

        assertThat(saved.map { it.role to it.content }).containsExactly(ChatMessageRole.ASSISTANT to "Refunds are netted per line.")
        assertThat(shown).containsExactly("🔧 read_file(src/Report.kt)\n", "Refunds are ", "netted per line.")
        assertThat(prompt).endsWith("THE MESSAGE TO ANSWER:\nWhere are refunds netted?").doesNotContain("THE CONVERSATION SO FAR")
        assertThat(File(root, "signed-in-with")).hasContent("the-gemini-key")
        // A session's own flags, the chat's model, and the other repository it reads beside its own.
        assertThat(File(root, "gemini-arguments").readLines().take(9))
            .containsExactly(
                "--model",
                "model-d",
                "--include-directories",
                File(root, "api").absolutePath,
                "--skip-trust",
                "--yolo",
                "--output-format",
                "stream-json",
                "-p",
            )
        assertThat(bwrapArguments.windowed(3)).contains(listOf("--ro-bind", root.absoluteFile.normalize().path, root.absoluteFile.normalize().path))
    }

    /** A turn with no reply tells the chat what the CLI reported — a quota, a refused key — instead of failing bare. */
    @Test
    fun `a turn that ends with no reply says how it ended and what its CLI reported`() {
        script(
            "gemini",
            """echo 'Attempt 1 failed: You exceeded your current quota. Retrying after 24997ms...'
            |echo '{"type":"result","status":"error","error":{"type":"FatalAuthenticationError","message":"API key not valid"}}'
            |exit 41
            """.trimMargin(),
        )
        val chat = chat(EngineId.GEMINI.id)

        assertThat(runner.startTurn(chat, "hello", null)).isTrue()
        assertThat(done.get(15, TimeUnit.SECONDS)).isTrue()

        assertThat(saved.map { it.role to it.content }).containsExactly(
            ChatMessageRole.SYSTEM to
                "⚠ Gemini gave no reply: its CLI ended with code 41. It reported:\n" +
                "Attempt 1 failed: You exceeded your current quota. Retrying after 24997ms...\nFatalAuthenticationError: API key not valid",
        )
    }

    /** Nothing but the sandbox holds such a turn to reading: where none can run, no CLI is started, and the chat is told why. */
    @Test
    fun `where the sandbox cannot run the turn is refused with why, and no CLI starts`() {
        val started = File(root, "started")
        script("gemini", "touch '${started.path}'")
        sandboxed = false

        assertThatThrownBy { runner.startTurn(chat(EngineId.GEMINI.id), "hello", null) }
            .isInstanceOf(LocalSessionRefused::class.java)
            .hasMessageStartingWith("Gemini answers a chat only inside the session sandbox")
        assertThat(started).doesNotExist()
        assertThat(saved).isEmpty()
    }

    @Test
    fun `an engine the project no longer has connected refuses the turn with its own reason`() {
        val started = File(root, "started")
        script("codex", "touch '${started.path}'")
        val chat = chat(EngineId.CODEX.id)
        `when`(
            connected.refusal(anyOf(com.synder.cruise.delivery.engine.EngineChoice::class.java)),
        ).thenReturn("Codex is not connected: set an OpenAI API key")

        assertThatThrownBy {
            runner.startTurn(chat, "hello", null)
        }.isInstanceOf(LocalSessionRefused::class.java).hasMessage("Codex is not connected: set an OpenAI API key")
        assertThat(started).doesNotExist()
    }

    /** A chat deleted before its turn's CLI is there: the turn does not start once it gets that far, and no CLI runs. */
    @Test
    fun `a turn on Codex stopped before its CLI starts does not start`() {
        val started = File(root, "started")
        script("codex", "touch '${started.path}'")
        val chat = chat(EngineId.CODEX.id)
        runner.stopTurn(chat.id!!)

        assertThatThrownBy { runner.startTurn(chat, "hello", null) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("The answer was stopped before it started: the chat was deleted.")
        assertThat(runner.runningChats()).isEmpty()
        assertThat(started).doesNotExist()
    }

    /** Should a chat on Gemini ever be marked for editing, its turn is refused: there is no writing in a read-only project. */
    @Test
    fun `a turn of an edit-mode chat on Gemini is refused`() {
        script("gemini", "exit 0")

        assertThatThrownBy { runner.startTurn(chat(EngineId.GEMINI.id, editMode = true), "hello", null) }
            .isInstanceOf(LocalSessionRefused::class.java)
            .hasMessageStartingWith("Edit mode works in a chat on Claude only")
    }

    /** The summary for Create task comes from the chat's own engine, the same way. */
    @Test
    fun `a chat on Codex is summarized by Codex, read-only`() {
        script(
            "codex",
            """for a in "${'$'}@"; do last="${'$'}a"; done
            |printf '%s' "${'$'}last" > '${root.path}/prompt'
            |answer=""; prev=""
            |for a in "${'$'}@"; do if [ "${'$'}prev" = "--output-last-message" ]; then answer="${'$'}a"; fi; prev="${'$'}a"; done
            |printf '{"title": "Net partial refunds", "description": "Refunds are netted per line."}' > "${'$'}answer"
            """.trimMargin(),
        )
        val chat = chat(EngineId.CODEX.id)

        val summary =
            runner.generateSummary(
                chat,
                said(
                    ChatMessageRole.USER to "Where are refunds netted?",
                    ChatMessageRole.ASSISTANT to "Per line.",
                ),
            )

        assertThat(summary.title).isEqualTo("Net partial refunds")
        assertThat(summary.description).isEqualTo("Refunds are netted per line.")
        assertThat(prompt).startsWith(ChatSessionRunner.SUMMARY_PROMPT).contains("USER: Where are refunds netted?")
        assertThat(bwrapArguments.windowed(3)).contains(listOf("--ro-bind", root.absoluteFile.normalize().path, root.absoluteFile.normalize().path))
    }
}
