package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.AgentEngineRegistry
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.CodexEngine
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.engine.GeminiEngine
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * The engine a piece of the project's own work runs on — its AGENTS.md: whichever is connected, Default's when several
 * are, and a refusal that says what to set when none is.
 */
class ConnectedEnginesTest {
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val localSessions = mock(LocalSessionPolicy::class.java)
    private val credentials = mock(CredentialResolver::class.java)
    private val registry = AgentEngineRegistry(listOf(ClaudeEngine({}) { "claude" }, CodexEngine { "codex" }, GeminiEngine { "gemini" }))
    private val engines = ConnectedEngines(registry, EngineSelector(registry, settings), localSessions, credentials)

    @BeforeEach
    fun setUp() {
        modelsByPhase("{}")
        `when`(settings.getString(DeliverySettingKeys.ENGINE_AUTH, "{}")).thenReturn("{}")
    }

    private fun modelsByPhase(json: String) {
        `when`(settings.getString(DeliverySettingKeys.MODELS_BY_PHASE, "{}")).thenReturn(json)
    }

    private fun claudeRefused(why: String?) {
        `when`(localSessions.agentRefusal(claude = true)).thenReturn(why)
    }

    private fun keys(vararg set: String) {
        set.forEach { `when`(credentials.resolveOrNull(it)).thenReturn("a-key") }
    }

    @Test
    fun `with nothing chosen it is Claude, on its own default model`() {
        val choice = engines.pick()

        assertThat(choice.engine.id).isEqualTo(EngineId.CLAUDE.id)
        assertThat(choice.model).isNull()
        assertThat(choice.authMethod).isEqualTo(AuthMethod.SUBSCRIPTION)
    }

    @Test
    fun `with several connected it is Default's engine and Default's model`() {
        modelsByPhase("""{"Default":{"provider":"google","model":"model-a"},"IMPLEMENT":{"provider":"openai","model":"model-b"}}""")
        keys(IntegrationKeys.GEMINI_API_KEY, IntegrationKeys.OPENAI_API_KEY)

        val choice = engines.pick()

        assertThat(choice.engine.id).isEqualTo(EngineId.GEMINI.id)
        assertThat(choice.model).isEqualTo("model-a")
        assertThat(choice.authMethod).isEqualTo(AuthMethod.API_KEY)
    }

    @Test
    fun `when Default's engine is not connected, the first connected one runs on its own default model`() {
        claudeRefused("No Claude subscription is set")
        keys(IntegrationKeys.GEMINI_API_KEY)

        val choice = engines.pick()

        assertThat(choice.engine.id).describedAs("Codex has no key either").isEqualTo(EngineId.GEMINI.id)
        assertThat(choice.model).isNull()
    }

    @Test
    fun `a Default on an engine with no key gives way to Claude`() {
        modelsByPhase("""{"Default":{"provider":"openai","model":"model-b"}}""")

        val choice = engines.pick()

        assertThat(choice.engine.id).isEqualTo(EngineId.CLAUDE.id)
        assertThat(choice.model).describedAs("Default's model is Codex's, not Claude's").isNull()
    }

    @Test
    fun `with none connected the refusal is Default's own reason`() {
        claudeRefused("No Claude subscription is set")

        assertThatThrownBy { engines.pick() }.isInstanceOf(LocalSessionRefused::class.java).hasMessage("No Claude subscription is set")
    }

    @Test
    fun `an engine by API key with no key set says what to set and where`() {
        val codex = EngineChoice(registry.byId(EngineId.CODEX.id)!!, model = null, authMethod = AuthMethod.API_KEY)

        assertThat(engines.refusal(codex))
            .isEqualTo("Codex is not connected: set an OpenAI API key in Organization settings → Connections → AI Engine API")
        keys(IntegrationKeys.OPENAI_API_KEY)
        assertThat(engines.refusal(codex)).isNull()
    }

    /** The banner's question (no Claude credential): has the project something else to run on? */
    @Test
    fun `a project with Gemini's key has an engine besides Claude, and one with no key has none`() {
        claudeRefused("No Claude subscription is set")
        assertThat(engines.anyBesides(ClaudeEngine.ID)).describedAs("neither Codex nor Gemini has a key").isFalse()

        keys(IntegrationKeys.GEMINI_API_KEY)

        assertThat(engines.anyBesides(ClaudeEngine.ID)).isTrue()
        assertThat(engines.anyBesides(EngineId.GEMINI.id)).describedAs("Claude is refused and Codex has no key").isFalse()
    }

    @Test
    fun `a key counts for nothing in a project whose sessions do not run on this server`() {
        keys(IntegrationKeys.GEMINI_API_KEY, IntegrationKeys.OPENAI_API_KEY)
        `when`(localSessions.agentRefusal(claude = false)).thenReturn("Sessions of Acme do not run on this server")

        assertThat(engines.anyBesides(ClaudeEngine.ID)).isFalse()
    }

    /** A subscription the platform does not allow the organization, or a project that runs nothing here: the gate's own words. */
    @Test
    fun `what the local session gate refuses is refused here in its words`() {
        val gemini = EngineChoice(registry.byId(EngineId.GEMINI.id)!!, model = null, authMethod = AuthMethod.SUBSCRIPTION)
        `when`(localSessions.engineRefusal(gemini)).thenReturn("Gemini by subscription runs only in organizations the platform allows")

        assertThat(engines.refusal(gemini)).isEqualTo("Gemini by subscription runs only in organizations the platform allows")

        `when`(localSessions.agentRefusal(claude = false)).thenReturn("Sessions of Acme do not run on this server")
        assertThat(engines.refusal(gemini)).isEqualTo("Sessions of Acme do not run on this server")
    }
}
