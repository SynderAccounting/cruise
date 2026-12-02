package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.mockito.Mockito

class EngineSelectorTest {
    private val claude = ClaudeEngine({}) { "claude" }
    private val codex = CodexEngine { "codex" }
    private val gemini = GeminiEngine { "gemini" }
    private val registry = AgentEngineRegistry(listOf(claude, codex, gemini))
    private val settings = Mockito.mock(DeliverySettingsResolver::class.java)
    private val selector = EngineSelector(registry, settings)

    /** A task with no snapshot: it runs on its project's engine. */
    private val task = UUID.randomUUID()

    private fun cfg(
        models: String,
        auth: String = "{}",
    ) {
        Mockito.`when`(settings.getString(DeliverySettingKeys.MODELS_BY_PHASE, "{}")).thenReturn(models)
        Mockito.`when`(settings.getString(DeliverySettingKeys.ENGINE_AUTH, "{}")).thenReturn(auth)
    }

    @Test
    fun `resolves the phase entry`() {
        cfg(
            """{"IMPLEMENT":{"provider":"openai","model":"gpt-5.3-codex"}}""",
            """{"openai":{"method":"apiKey"}}""",
        )
        val c = selector.resolveLive("IMPLEMENT")
        assertSame(codex, c.engine)
        assertEquals("gpt-5.3-codex", c.model)
        assertEquals(AuthMethod.API_KEY, c.authMethod)
    }

    /**
     * Codex and Gemini have no list of read tools: where the sandbox cannot hold them to reading, a run that must not write
     * goes to Claude rather than to a writer.
     */
    @Test
    fun `a read-only run on an engine nothing here holds to reading goes to Claude, on its default model`() {
        cfg("""{"REVIEW":{"provider":"openai","model":"gpt-5.3-codex"}}""")

        val c = selector.resolveReadOnly(task, "REVIEW", confinable = false)

        assertSame(claude, c.engine)
        assertNull(c.model)
        assertEquals(AuthMethod.SUBSCRIPTION, c.authMethod)
    }

    /** Where the sandbox can run, its read-only mount holds them: the run stays on the phase's own engine, model and method. */
    @Test
    fun `a read-only run stays on Codex or Gemini where the sandbox can hold it to reading`() {
        cfg("""{"REVIEW":{"provider":"openai","model":"gpt-5.3-codex"},"PLAN":{"provider":"google"}}""")

        val codex = selector.resolveReadOnly(task, "REVIEW", confinable = true)
        val gemini = selector.resolveReadOnly(task, "PLAN", confinable = true)

        assertEquals(EngineId.CODEX.id, codex.engine.id)
        assertEquals("gpt-5.3-codex", codex.model)
        assertEquals(AuthMethod.API_KEY, codex.authMethod)
        assertEquals(EngineId.GEMINI.id, gemini.engine.id)
        assertThat(claude.readOnlyBySandbox).describedAs("Claude reads only by its CLI's own list of tools").isFalse()
    }

    @Test
    fun `a read-only run keeps the phase's Claude model`() {
        cfg("""{"REVIEW":{"provider":"anthropic","model":"opus"}}""")

        val c = selector.resolveReadOnly(task, "REVIEW", confinable = false)

        assertSame(claude, c.engine)
        assertEquals("opus", c.model)
    }

    @Test
    fun `falls back to Default then Claude`() {
        cfg("""{"Default":{"provider":"anthropic","model":"sonnet"}}""")
        assertSame(claude, selector.resolveLive("RESEARCH").engine)
        assertEquals("sonnet", selector.resolveLive("RESEARCH").model)
    }

    @Test
    fun `unknown provider falls back to Claude`() {
        cfg("""{"PLAN":{"provider":"ibm","model":"watson"}}""")
        assertSame(claude, selector.resolveLive("PLAN").engine)
    }

    /**
     * Claude API key: Claude supports an API key as well as its subscription now, and a project whose engine-auth
     * names no method for it — the seed project among them — must stay on the subscription. The default is the
     * engine's own word, not a guess from what it supports; Codex and Gemini keep their API keys.
     */
    @Test
    fun `with no method named Claude runs by its subscription and Codex and Gemini by their API keys`() {
        assertThat(claude.supportedAuth).contains(AuthMethod.SUBSCRIPTION, AuthMethod.API_KEY)
        for (auth in listOf("{}", "", "not json", """{"openai":{"method":"subscription"}}""", """{"anthropic":"apikey"}""")) {
            cfg("""{"Default":{"provider":"anthropic"},"PLAN":{"provider":"openai"},"DESIGN":{"provider":"google"}}""", auth)

            assertThat(selector.resolveLive("RESEARCH").authMethod).describedAs(auth).isEqualTo(AuthMethod.SUBSCRIPTION)
            assertThat(selector.resolveReadOnly(task, "PLAN", confinable = false).authMethod).describedAs(auth).isEqualTo(AuthMethod.SUBSCRIPTION)
            assertThat(selector.resolveLive("DESIGN").authMethod).describedAs(auth).isEqualTo(AuthMethod.API_KEY)
        }
        cfg("""{"PLAN":{"provider":"openai"}}""", "{}")
        assertThat(selector.resolveLive("PLAN").authMethod).isEqualTo(AuthMethod.API_KEY)
    }

    @Test
    fun `a project that names the API key for Claude runs Claude by it, and the subscription when it names that`() {
        cfg("{}", """{"anthropic":{"method":"apiKey"}}""")
        assertThat(selector.resolveLive("IMPLEMENT").authMethod).isEqualTo(AuthMethod.API_KEY)
        assertThat(selector.resolveReadOnly(task, "REVIEW", confinable = false).authMethod).isEqualTo(AuthMethod.API_KEY)

        cfg("{}", """{"anthropic":{"method":"apikey"},"openai":{"method":"subscription"}}""")
        assertThat(selector.resolveLive("IMPLEMENT").authMethod).describedAs("as the seeded setting spells it").isEqualTo(AuthMethod.API_KEY)

        cfg("{}", """{"anthropic":{"method":"subscription"}}""")
        assertThat(selector.resolveLive("IMPLEMENT").authMethod).isEqualTo(AuthMethod.SUBSCRIPTION)
    }

    @Test
    fun `methodIn reads one engine's method, and the default for anything it cannot read`() {
        val raw = """{"anthropic":{"method":"apiKey"},"openai":{"method":"subscription"},"google":{"method":42}}"""
        assertThat(EngineSelector.methodIn(raw, EngineId.CLAUDE.id, AuthMethod.SUBSCRIPTION)).isEqualTo(AuthMethod.API_KEY)
        assertThat(EngineSelector.methodIn(raw, EngineId.CODEX.id, AuthMethod.API_KEY)).isEqualTo(AuthMethod.SUBSCRIPTION)
        assertThat(EngineSelector.methodIn(raw, EngineId.GEMINI.id, AuthMethod.API_KEY)).isEqualTo(AuthMethod.API_KEY)
        assertThat(EngineSelector.methodIn("[1, 2]", EngineId.CLAUDE.id, AuthMethod.SUBSCRIPTION)).isEqualTo(AuthMethod.SUBSCRIPTION)
        assertThat(EngineSelector.methodIn("{", EngineId.CLAUDE.id, AuthMethod.SUBSCRIPTION)).isEqualTo(AuthMethod.SUBSCRIPTION)
    }

    @Test
    fun `withMethod names one engine's method and keeps every other entry as it was`() {
        val raw = """{"anthropic":{"method":"apikey","note":"kept"},"openai":{"method":"subscription"}}"""

        val changed = EngineSelector.withMethod(raw, EngineId.CLAUDE.id, AuthMethod.SUBSCRIPTION)

        assertThat(EngineSelector.methodIn(changed, EngineId.CLAUDE.id, AuthMethod.API_KEY)).isEqualTo(AuthMethod.SUBSCRIPTION)
        assertThat(EngineSelector.methodIn(changed, EngineId.CODEX.id, AuthMethod.API_KEY)).isEqualTo(AuthMethod.SUBSCRIPTION)
        assertThat(changed).contains(""""note":"kept"""")
        assertThat(EngineSelector.withMethod("", EngineId.CLAUDE.id, AuthMethod.API_KEY)).isEqualTo("""{"anthropic":{"method":"apiKey"}}""")
        assertThat(EngineSelector.withMethod("{", EngineId.CLAUDE.id, AuthMethod.API_KEY)).isEqualTo("""{"anthropic":{"method":"apiKey"}}""")
    }

    @Test
    fun `empty config is Claude default with null model`() {
        cfg("{}")
        val c = selector.resolveLive("REVIEW")
        assertSame(claude, c.engine)
        assertNull(c.model)
    }

    /** A task keeps its Model per phase — a change to the project's reaches the tasks that start afterwards. */
    @Test
    fun `a task with a snapshot runs on the Model per phase it keeps, not the project's now`() {
        val snapshots = Mockito.mock(TaskSettingsSnapshotsService::class.java)
        val keeping = EngineSelector(registry, settings, snapshots)
        val kept = UUID.randomUUID()
        val fresh = UUID.randomUUID()
        cfg("""{"IMPLEMENT":{"provider":"openai","model":"gpt-5.5"}}""")
        Mockito.`when`(snapshots.keptModelsByPhase(kept)).thenReturn("""{"IMPLEMENT":{"provider":"anthropic","model":"opus"}}""")

        val choice = keeping.resolve(kept, "IMPLEMENT")

        assertSame(claude, choice.engine)
        assertEquals("opus", choice.model)
        assertSame(codex, keeping.resolve(fresh, "IMPLEMENT").engine, "a task with no snapshot runs on the project's")
        assertSame(codex, keeping.resolveLive("IMPLEMENT").engine, "the project's own, whatever a task keeps")
        assertSame(claude, keeping.resolveReadOnly(kept, "IMPLEMENT", confinable = false).engine)
        assertEquals("opus", keeping.resolveReadOnly(kept, "IMPLEMENT", confinable = false).model)
    }

    @Test
    fun `a task that kept no Model per phase runs every phase on Claude's default, whatever the project names now`() {
        val snapshots = Mockito.mock(TaskSettingsSnapshotsService::class.java)
        val keeping = EngineSelector(registry, settings, snapshots)
        val task = UUID.randomUUID()
        cfg("""{"Default":{"provider":"google","model":"gemini-3"}}""")
        Mockito.`when`(snapshots.keptModelsByPhase(task)).thenReturn("{}")

        val choice = keeping.resolve(task, "REVIEW")

        assertSame(claude, choice.engine)
        assertNull(choice.model)
    }

    @Test
    fun `an unknown provider in what a task keeps falls back to Claude`() {
        val snapshots = Mockito.mock(TaskSettingsSnapshotsService::class.java)
        val keeping = EngineSelector(registry, settings, snapshots)
        val task = UUID.randomUUID()
        cfg("{}")
        Mockito.`when`(snapshots.keptModelsByPhase(task)).thenReturn("""{"PLAN":{"provider":"ibm","model":"watson"}}""")

        assertSame(claude, keeping.resolve(task, "PLAN").engine)
    }
}
