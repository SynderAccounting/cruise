package com.synder.cruise.delivery.engine

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The engines' ids are the ones settings and records keep, so they stay as they are: each engine answers its own, and an id
 * read back finds its engine — none when it names no engine the portal knows.
 */
class EngineIdTest {
    @Test
    fun `the ids are the ones settings and records keep`() {
        assertThat(EngineId.entries.map { it.id }).containsExactly("anthropic", "openai", "google")
    }

    @Test
    fun `each engine answers its own id`() {
        assertThat(ClaudeEngine({}) { "claude" }.id).isEqualTo(EngineId.CLAUDE.id).isEqualTo(ClaudeEngine.ID)
        assertThat(CodexEngine { "codex" }.id).isEqualTo(EngineId.CODEX.id)
        assertThat(GeminiEngine { "gemini" }.id).isEqualTo(EngineId.GEMINI.id)
    }

    @Test
    fun `an id read back finds its engine, and one the portal does not know none`() {
        assertThat(EngineId.entries.map { EngineId.of(it.id) }).containsExactlyElementsOf(EngineId.entries)
        assertThat(EngineId.of(null)).isNull()
        assertThat(EngineId.of("Anthropic")).isNull()
        assertThat(EngineId.of("nope")).isNull()
    }
}
