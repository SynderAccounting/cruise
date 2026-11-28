package com.synder.cruise.delivery.engine

import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * A Claude token — and an Anthropic API key — is stored without the whitespace around it, on whatever level it is set — a
 * space or a line break pasted with it would make every Claude run that signs in with it fail. What the settings pages, the
 * rows API and the admin panel save passes here.
 */
@Component
class ClaudeTokenValidator : SettingValidator {
    override fun validate(
        key: String,
        value: String,
    ): String = if (key in TRIMMED) value.trim() else value

    private companion object {
        val TRIMMED = setOf(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, IntegrationKeys.ANTHROPIC_API_KEY)
    }
}
