package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.CodexEngine
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.engine.GeminiEngine
import com.synder.cruise.delivery.process.AgentRun
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.delivery.process.SandboxConfinement
import com.synder.cruise.delivery.process.SandboxLayout
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * A session that may only read — a QA hand-over — runs on the engine its phase names when that engine is Codex or Gemini.
 * It used to go to Claude whatever the project had connected, so a project on Gemini alone was asked for a Claude
 * subscription to hand a task over to QA. Their CLIs have no list of read tools to rely on, so the run is the session's own
 * command inside the session sandbox with the project's directory read-only — whether or not the sandbox is switched on for
 * sessions — and with no GitHub token in its environment: it has a shell, and a token is what a shell would write with.
 *
 * The CLIs here are stand-ins that answer in each CLI's own event format, and bwrap is a stand-in that notes how the run
 * was laid out and then runs the CLI as it is.
 */
class ReadOnlySessionBySandboxTest {
    @TempDir lateinit var root: File

    private val settings = mock(DeliverySettingsResolver::class.java)
    private val credentials = mock(CredentialResolver::class.java)
    private val localSessions = mock(LocalSessionPolicy::class.java)
    private val taskRepository = mock(DeliveryTaskRepository::class.java)

    /** Whether the sandbox can run on this (stand-in) server. The sessions' own switch is off throughout. */
    private var sandbox = true

    private val bwrapArguments get() = File(root, "bwrap-arguments").readLines()
    private val environment get() =
        File(root, "environment").readLines().filter { '=' in it }.associate {
            it.substringBefore('=') to
                it.substringAfter('=')
        }

    private lateinit var manager: AgentSessionManager

    /** A task with no snapshot: its sessions run on the project's engine. */
    private val task = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        `when`(settings.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(root.absolutePath)
        `when`(settings.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)).thenReturn(100)
        `when`(settings.getString(DeliverySettingKeys.ENGINE_AUTH, "{}")).thenReturn("{}")
        `when`(credentials.resolveOrNull(IntegrationKeys.GITHUB_TOKEN)).thenReturn("a-github-token")
        `when`(credentials.resolveOrNull(IntegrationKeys.GEMINI_API_KEY)).thenReturn("the-gemini-key")
        `when`(credentials.resolveOrNull(IntegrationKeys.OPENAI_API_KEY)).thenReturn("the-openai-key")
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

                override fun open(environment: MutableMap<String, String>): AgentRun =
                    error("a read-only run on Codex or Gemini opens a confined run")

                override fun confinedRefusal(): String? =
                    if (sandbox) null else "the session sandbox cannot run on this server: bwrap is not installed"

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
        val writer = taskWriter(taskRepository)
        val taskLog = taskLogSpy(taskRepository)
        manager =
            AgentSessionManager(
                writer,
                mock(WebSocketEventPublisher::class.java),
                credentials,
                settings,
                EngineSelector(registry, settings),
                PhaseTimeline(writer, taskLog),
                mock(AgentBuildEnvironment::class.java),
                taskLog,
                localSessions,
                runs = runs,
            )
    }

    private fun script(
        name: String,
        body: String,
    ): File =
        File(root, name).apply {
            writeText("#!/bin/sh\n$body\n")
            setExecutable(true)
        }

    private fun phaseOn(provider: String) {
        `when`(settings.getString(DeliverySettingKeys.MODELS_BY_PHASE, "{}")).thenReturn("""{"REVIEW":{"provider":"$provider"}}""")
    }

    /** Starts a read-only REVIEW session and waits for its end: what its sink was handed as the answer, and what it logged. */
    private fun readOnlySession(): Pair<List<String>, List<String>> {
        val answers = Collections.synchronizedList(mutableListOf<String>())
        val logged = Collections.synchronizedList(mutableListOf<String>())
        val ended = CountDownLatch(1)
        val sink =
            object : SessionSink {
                override val key: UUID = UUID.randomUUID()
                override val workingDir: String? = null
                override val wsChannelId: String? = null

                override fun onStart() {}

                override fun onStartFailure() {}

                override fun appendLog(text: String) {
                    logged += text
                }

                override fun onFinish(success: Boolean) {}

                override fun onResultText(text: String) {
                    answers += text
                }
            }

        assertThat(manager.startReadOnlySessionWithSink(sink, "hand over", "REVIEW", emptyList(), cleanup = { ended.countDown() }))
            .describedAs(logged.toString())
            .isTrue()
        assertThat(ended.await(20, TimeUnit.SECONDS)).describedAs(logged.toString()).isTrue()
        return answers.toList() to logged.toList()
    }

    @Test
    fun `a read-only session on Gemini is its own command in a read-only project, with its key and no GitHub token`() {
        phaseOn(EngineId.GEMINI.id)
        script(
            "gemini",
            """env > '${root.path}/environment'
            |echo '{"type":"init","model":"gemini-x"}'
            |echo '{"type":"message","role":"assistant","content":"I will read the change first.","delta":true}'
            |echo '{"type":"tool_use","tool_name":"run_shell_command","parameters":{"command":"cat web.diff"}}'
            |echo '{"type":"message","role":"assistant","content":"{\"whatToTestOnTopOfTheTicket\":","delta":true}'
            |echo '{"type":"message","role":"assistant","content":"[\"the refund form\"]}","delta":true}'
            |echo '{"type":"result","status":"success"}'
            """.trimMargin(),
        )

        val (answers, logged) = readOnlySession()

        assertThat(
            answers,
        ).describedAs(
            "what it said before its last tool call is not its answer",
        ).containsExactly("""{"whatToTestOnTopOfTheTicket":["the refund form"]}""")
        assertThat(logged.joinToString("")).contains("--- Gemini session started ---", "--- in the session sandbox, its project read-only ---")
        assertThat(
            bwrapArguments.windowed(3),
        ).describedAs("the project's directory is shown read-only").contains(listOf("--ro-bind", root.path, root.path))
        assertThat(bwrapArguments).contains("--yolo", "hand over").doesNotContain("--allowedTools")
        assertThat(environment).containsEntry("GEMINI_API_KEY", "the-gemini-key").doesNotContainKeys("GH_TOKEN", "GIT_ASKPASS")
        assertThat(environment.values).doesNotContain("a-github-token")
    }

    @Test
    fun `a read-only session on Codex hands over its last message`() {
        phaseOn(EngineId.CODEX.id)
        script(
            "codex",
            """env > '${root.path}/environment'
            |echo '{"type":"thread.started","thread_id":"t"}'
            |echo '{"type":"item.completed","item":{"type":"agent_message","text":"Reading the change."}}'
            |echo '{"type":"item.completed","item":{"type":"command_execution","command":"cat web.diff","exit_code":0}}'
            |echo '{"type":"item.completed","item":{"type":"agent_message","text":"{\"whatElseCouldBeAffected\":[\"reports\"]}"}}'
            |echo '{"type":"turn.completed"}'
            """.trimMargin(),
        )

        val (answers, _) = readOnlySession()

        assertThat(answers.last()).isEqualTo("""{"whatElseCouldBeAffected":["reports"]}""")
        assertThat(bwrapArguments.windowed(3)).contains(listOf("--ro-bind", root.path, root.path))
        assertThat(environment).containsEntry("CODEX_API_KEY", "the-openai-key").doesNotContainKey("GH_TOKEN")
    }

    /** No sandbox, no way to hold Gemini to reading: Claude runs it, as before — and a refusal says both reasons. */
    @Test
    fun `where the sandbox cannot run a read-only session goes to Claude, and a refusal starts with what the server lacks`() {
        phaseOn(EngineId.GEMINI.id)
        sandbox = false

        assertThat(manager.readOnlyChoice(task, "REVIEW").engine.id).isEqualTo(ClaudeEngine.ID)
        assertThat(manager.launchRefusal(task, "REVIEW", readOnly = true)).describedAs("Claude is connected").isNull()

        `when`(localSessions.agentRefusal(true)).thenReturn("Set the Claude subscription in Organization settings → Connections → AI Engine API")

        assertThat(manager.launchRefusal(task, "REVIEW", readOnly = true))
            .isEqualTo(
                "A session on Gemini that may only read needs the session sandbox, and the session sandbox cannot run on this server: " +
                    "bwrap is not installed. Claude would run it instead, but: " +
                    "Set the Claude subscription in Organization settings → Connections → AI Engine API",
            )

        sandbox = true

        assertThat(manager.readOnlyChoice(task, "REVIEW").engine.id).isEqualTo(EngineId.GEMINI.id)
        assertThat(manager.launchRefusal(task, "REVIEW", readOnly = true)).describedAs("Gemini needs no Claude credential").isNull()
    }
}
