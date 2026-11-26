package com.synder.cruise.delivery.engine

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The model a run's CLI says it runs on: Claude's and Gemini's opening event names it; Codex says nothing of it. */
class ReportedModelTest {
    private val claude = ClaudeEngine({}) { "claude" }
    private val gemini = GeminiEngine { "gemini" }
    private val codex = CodexEngine { "codex" }

    @Test
    fun `Claude's init event names the model, and no other line does`() {
        val init = """{"type":"system","subtype":"init","session_id":"s-1","model":"claude-opus-4-1","tools":["Read"]}"""

        assertThat(claude.reportedModel(init)).isEqualTo("claude-opus-4-1")
        assertThat(claude.reportedModel("""{"type":"system","subtype":"compact","model":"claude-opus-4-1"}""")).isNull()
        assertThat(claude.reportedModel("""{"type":"assistant","message":{"model":"claude-opus-4-1","content":[]}}""")).isNull()
        assertThat(claude.reportedModel("""{"type":"system","subtype":"init","session_id":"s-1"}""")).isNull()
        assertThat(claude.reportedModel("not json, but it says \"init\"")).isNull()
        assertThat(claude.reportedModel("")).isNull()
    }

    @Test
    fun `Gemini's init event names the model, and no other line does`() {
        assertThat(gemini.reportedModel("""{"type":"init","session_id":"s","model":"gemini-2.5-pro"}""")).isEqualTo("gemini-2.5-pro")
        assertThat(gemini.reportedModel("""  {"type":"init","model":"gemini-x"}  """)).isEqualTo("gemini-x")
        assertThat(gemini.reportedModel("""{"type":"message","role":"assistant","content":"init"}""")).isNull()
        assertThat(gemini.reportedModel("""{"type":"init","session_id":"s"}""")).isNull()
        assertThat(gemini.reportedModel("Loaded cached credentials.")).isNull()
    }

    @Test
    fun `Codex reports no model`() {
        assertThat(codex.reportedModel("""{"type":"thread.started","thread_id":"t"}""")).isNull()
        assertThat(codex.reportedModel("""{"type":"init","model":"gpt-x"}""")).isNull()
    }
}
