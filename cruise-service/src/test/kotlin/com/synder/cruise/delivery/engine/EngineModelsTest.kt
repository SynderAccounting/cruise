package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * The model names offered for an engine are the platform's settings — a vendor's models are the vendor's to change —
 * and no engine carries a list of its own.
 */
class EngineModelsTest {
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val models = EngineModels(settings)
    private val claude = ClaudeEngine({}) { "claude" }
    private val codex = CodexEngine { "codex" }
    private val gemini = GeminiEngine { "gemini" }

    @Test
    fun `each engine reads the names of its own setting`() {
        `when`(settings.getList(DeliverySettingKeys.CLAUDE_MODELS, emptyList())).thenReturn(listOf("model-a", "model-b"))
        `when`(settings.getList(DeliverySettingKeys.CODEX_MODELS, emptyList())).thenReturn(listOf("model-c"))
        `when`(settings.getList(DeliverySettingKeys.GEMINI_MODELS, emptyList())).thenReturn(listOf("model-d"))

        assertThat(models.of(claude)).containsExactly("model-a", "model-b")
        assertThat(models.of(codex)).containsExactly("model-c")
        assertThat(models.of(gemini)).containsExactly("model-d")
    }

    @Test
    fun `an engine whose setting is empty offers no name - none is built in`() {
        `when`(settings.getList(DeliverySettingKeys.GEMINI_MODELS, emptyList())).thenReturn(emptyList())

        assertThat(models.of(gemini)).isEmpty()
    }

    @Test
    fun `a row written some other way is read tidied too`() {
        `when`(settings.getList(DeliverySettingKeys.CODEX_MODELS, emptyList())).thenReturn(listOf(" model-a ", "", "model-a", "model-b"))

        assertThat(models.of(codex)).containsExactly("model-a", "model-b")
    }

    @Test
    fun `a saved list is tidied - names trimmed, empty ones and repeats dropped, the order kept`() {
        assertThat(models.validate(DeliverySettingKeys.GEMINI_MODELS, """[" model-b ", "model-a", "", "model-b"]"""))
            .isEqualTo("""["model-b","model-a"]""")
        assertThat(models.validate(DeliverySettingKeys.CLAUDE_MODELS, "[]")).isEqualTo("[]")
        assertThat(models.validate(DeliverySettingKeys.CLAUDE_MODELS, "")).isEqualTo("")
    }

    @Test
    fun `a value that is no list of names is refused, saying what one looks like`() {
        for (value in listOf("model-a", """{"a":"b"}""", "[1, 2]", """["a", ["b"]]""", "[")) {
            assertThatThrownBy { models.validate(DeliverySettingKeys.CODEX_MODELS, value) }
                .describedAs(value)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessage("""delivery.codex-models is a JSON array of model names, such as ["model-a", "model-b"]""")
        }
    }

    @Test
    fun `another setting passes untouched`() {
        assertThat(models.validate("delivery.claude-binary", "not a list")).isEqualTo("not a list")
    }
}
