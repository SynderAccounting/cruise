package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.CodexEngine
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.engine.EngineModels
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.engine.GeminiEngine
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * What a new chat can be started on: the engines the project has connected that can run a chat's turn now, with the
 * models the platform offers for each — and nothing of an engine the project has not connected. Codex and Gemini answer
 * only inside the session sandbox, which holds them to reading.
 */
class ChatModelsTest {
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val localSessions = mock(LocalSessionPolicy::class.java)
    private val credentials = mock(CredentialResolver::class.java)
    private val registry = AgentEngineRegistry(listOf(ClaudeEngine({}) { "claude" }, CodexEngine { "codex" }, GeminiEngine { "gemini" }))
    private val selector = EngineSelector(registry, settings)
    private val runs = mock(AgentRuns::class.java)
    private val engines = ChatEngines(registry, selector, ConnectedEngines(registry, selector, localSessions, credentials), runs, credentials)
    private val chatModels = ChatModels(registry, engines, EngineModels(settings))

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.MODELS_BY_PHASE, "{}")).thenReturn("{}")
        `when`(settings.getString(DeliverySettingKeys.ENGINE_AUTH, "{}")).thenReturn("{}")
        `when`(settings.getList(DeliverySettingKeys.CLAUDE_MODELS, emptyList())).thenReturn(listOf("model-a", "model-b"))
        `when`(settings.getList(DeliverySettingKeys.CODEX_MODELS, emptyList())).thenReturn(listOf("model-c"))
        `when`(settings.getList(DeliverySettingKeys.GEMINI_MODELS, emptyList())).thenReturn(listOf("model-d"))
        // A server where the sandbox runs: nothing to refuse a confined run with.
        `when`(runs.confinedRefusal()).thenReturn(null)
    }

    private fun keys(vararg set: String) {
        set.forEach { `when`(credentials.resolveOrNull(it)).thenReturn("a-key") }
    }

    @Test
    fun `a project with Claude connected is offered Claude and the models set for it`() {
        val offer = chatModels.offered()

        assertThat(offer.refusal).isNull()
        assertThat(offer.engines.map { it.id to it.displayName }).containsExactly(EngineId.CLAUDE.id to "Claude")
        assertThat(offer.engines.single().models).containsExactly("model-a", "model-b")
    }

    @Test
    fun `every connected engine is offered, each with the models set for it`() {
        keys(IntegrationKeys.OPENAI_API_KEY, IntegrationKeys.GEMINI_API_KEY)

        val offer = chatModels.offered()

        assertThat(offer.engines.map { it.displayName to it.models })
            .containsExactly("Claude" to listOf("model-a", "model-b"), "Codex" to listOf("model-c"), "Gemini" to listOf("model-d"))
    }

    /** What the list is for: a project on Gemini and Codex alone picks among theirs, and sees nothing of Claude's. */
    @Test
    fun `a project with Gemini and Codex and no Claude is offered their models and none of Claude's`() {
        `when`(
            localSessions.agentRefusal(claude = true),
        ).thenReturn("Set the Claude subscription in Organization settings → Connections → AI Engine API")
        keys(IntegrationKeys.OPENAI_API_KEY, IntegrationKeys.GEMINI_API_KEY)

        val offer = chatModels.offered()

        assertThat(offer.refusal).isNull()
        assertThat(offer.engines.map { it.id }).containsExactly(EngineId.CODEX.id, EngineId.GEMINI.id)
        assertThat(offer.engines.flatMap { it.models }).containsExactly("model-c", "model-d")
        assertThat(chatModels.chosen(EngineId.GEMINI.id, "model-d")).isEqualTo(ChatModel(EngineId.GEMINI.id, "model-d"))
        assertThat(
            chatModels.chosen(null, "model-c"),
        ).describedAs("a model alone is the first offered engine's").isEqualTo(ChatModel(EngineId.CODEX.id, "model-c"))
    }

    @Test
    fun `an engine with no key is not offered`() {
        keys(IntegrationKeys.GEMINI_API_KEY)

        assertThat(chatModels.offered().engines.map { it.id }).containsExactly(EngineId.CLAUDE.id, EngineId.GEMINI.id)
    }

    /**
     * Codex and Gemini are held to reading by the sandbox — whether or not its switch is on for sessions: on a server where
     * it cannot run at all they answer no chat, and only Claude is offered.
     */
    @Test
    fun `where the sandbox cannot run, Codex and Gemini are not offered and Claude still is`() {
        keys(IntegrationKeys.OPENAI_API_KEY, IntegrationKeys.GEMINI_API_KEY)
        `when`(runs.confinedRefusal()).thenReturn("the session sandbox cannot run on this server: bwrap is not installed")

        assertThat(chatModels.offered().engines.map { it.id }).containsExactly(EngineId.CLAUDE.id)
        assertThat(engines.refusal(registry.byId(EngineId.GEMINI.id)!!)).isEqualTo(
            "Gemini answers a chat only inside the session sandbox, which holds it to reading the repositories — and the session sandbox " +
                "cannot run on this server: bwrap is not installed. Platform admin → Platform settings → Execution & paths → Session sandbox " +
                "says what the server lacks.",
        )
        assertThat(engines.refusal(registry.byId(EngineId.CLAUDE.id)!!)).isNull()
    }

    /** The switch is for sessions: a chat's turn on Gemini is confined either way, so it is offered with the switch off. */
    @Test
    fun `Codex and Gemini are offered with the sessions' switch off, where the sandbox can run`() {
        keys(IntegrationKeys.GEMINI_API_KEY)
        `when`(runs.sandboxed()).thenReturn(false)

        assertThat(chatModels.offered().engines.map { it.id }).containsExactly(EngineId.CLAUDE.id, EngineId.GEMINI.id)
    }

    @Test
    fun `with no engine able to answer, each says what it lacks`() {
        `when`(
            localSessions.agentRefusal(claude = true),
        ).thenReturn("Set the Claude subscription in Organization settings → Connections → AI Engine API")

        val offer = chatModels.offered()

        assertThat(offer.engines).isEmpty()
        assertThat(offer.refusal).isEqualTo(
            "No engine of this project can answer a chat now. " +
                "Claude: Set the Claude subscription in Organization settings → Connections → AI Engine API · " +
                "Codex: Codex is not connected: set an OpenAI API key in Organization settings → Connections → AI Engine API · " +
                "Gemini: Gemini is not connected: set a Gemini API key in Organization settings → Connections → AI Engine API",
        )
    }

    /** A reason that is everybody's — the project runs nothing on this server — is said once. */
    @Test
    fun `a reason all the engines share is said once`() {
        `when`(localSessions.agentRefusal(claude = true)).thenReturn("Sessions of Acme do not run on this server")
        `when`(localSessions.agentRefusal(claude = false)).thenReturn("Sessions of Acme do not run on this server")

        assertThat(
            chatModels.offered().refusal,
        ).isEqualTo("No engine of this project can answer a chat now. Sessions of Acme do not run on this server")
    }

    @Test
    fun `a chat that names nothing keeps nothing - Claude, on the model its CLI takes`() {
        assertThat(chatModels.chosen(null, null)).isEqualTo(ChatModel(null, null))
        assertThat(chatModels.chosen(" ", "")).isEqualTo(ChatModel(null, null))
    }

    @Test
    fun `a chat is started on an offered engine and one of its offered models`() {
        assertThat(chatModels.chosen(EngineId.CLAUDE.id, "model-b")).isEqualTo(ChatModel(EngineId.CLAUDE.id, "model-b"))
        assertThat(chatModels.chosen(EngineId.CLAUDE.id, null)).isEqualTo(ChatModel(EngineId.CLAUDE.id, null))
        assertThat(
            chatModels.chosen(null, " model-a "),
        ).describedAs("a model alone is the first engine's").isEqualTo(ChatModel(EngineId.CLAUDE.id, "model-a"))
    }

    @Test
    fun `a model that is not offered for the engine is refused with the names that are and where they are set`() {
        assertThatThrownBy { chatModels.chosen(EngineId.CLAUDE.id, "model-d") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage(
                "\"model-d\" is not a model offered for Claude: model-a, model-b. " +
                    "A platform administrator sets the names in Platform settings → Execution & paths → Models offered",
            )
    }

    @Test
    fun `an engine that is not connected is refused with what can be picked`() {
        assertThatThrownBy { chatModels.chosen(EngineId.GEMINI.id, "model-d") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("A chat cannot start on \"google\": pick one of Claude")

        `when`(localSessions.agentRefusal(claude = true)).thenReturn("No Claude subscription is set")
        assertThatThrownBy { chatModels.chosen(EngineId.CLAUDE.id, "model-a") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageStartingWith("No engine of this project can answer a chat now. Claude: No Claude subscription is set")
    }

    /** Writing is Claude's, by its Edit and Write tools: a chat on another engine says why it cannot edit. */
    @Test
    fun `edit mode is refused in a chat on Codex or Gemini, with why, and not in Claude's or an older chat`() {
        fun chat(engine: String?) =
            com.synder.cruise.delivery.domain
                .Chat(taskId = null, title = "t", repoTargets = "web", primaryRepo = "web", engine = engine)

        assertThat(engines.editRefusal(chat(EngineId.GEMINI.id)))
            .isEqualTo(
                "Edit mode works in a chat on Claude only: this one answers on Gemini, which reads the repositories and cannot change them. " +
                    "Start a chat on Claude to edit.",
            )
        assertThat(engines.editRefusal(chat(EngineId.CLAUDE.id))).isNull()
        assertThat(engines.editRefusal(chat(null))).describedAs("a chat started before an engine could be picked is Claude's").isNull()
        assertThat(engines.of(chat("gone")).id).describedAs("an engine no longer here: Claude").isEqualTo(EngineId.CLAUDE.id)
    }

    @Test
    fun `the page names a chat's engine as the engines name themselves`() {
        assertThat(chatModels.nameOf(EngineId.CLAUDE.id)).isEqualTo("Claude")
        assertThat(chatModels.nameOf(null)).isNull()
        assertThat(chatModels.nameOf("gone")).isNull()
    }
}
