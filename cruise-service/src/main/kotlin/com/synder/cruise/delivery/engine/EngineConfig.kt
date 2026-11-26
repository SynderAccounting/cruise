package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import mu.KotlinLogging
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

private val logger = KotlinLogging.logger {}

/**
 * Engine beans. Each CLI binary path is read from settings at startup (change + restart to switch a
 * binary). Per-phase provider/model selection itself is fully dynamic — resolved per session by
 * [EngineSelector].
 */
@Configuration
class EngineConfig(
    private val settings: DeliverySettingsResolver,
    private val claudeEnvironment: ClaudeProcessEnvironment,
    private val creditWatch: ClaudeCreditWatch,
) {
    @Bean
    fun claudeEngine() =
        ClaudeEngine(claudeEnvironment::apply, creditWatch::watch) { settings.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude") }

    @Bean
    fun codexEngine() = CodexEngine { settings.getString(DeliverySettingKeys.CODEX_BINARY, "codex") }

    /** The quota patterns are read for each run: an administrator's edit counts from the next session on. */
    @Bean
    fun geminiEngine() =
        GeminiEngine(
            quota = { GeminiQuotaPatterns.compile(settings.getString(DeliverySettingKeys.GEMINI_QUOTA_PATTERNS, "")) { logger.warn { it } } },
        ) { settings.getString(DeliverySettingKeys.GEMINI_BINARY, "gemini") }
}
