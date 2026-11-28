package com.synder.cruise.settings.domain

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.sources.SourceSettingKeys
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SettingScopesTest {
    private fun levelOf(
        key: String,
        category: SettingsCategory = SettingsCategory.DELIVERY_SETTING,
    ) = SettingScopes.levelOf(key, category)

    @Test
    fun `the server's own keys belong to the platform`() {
        assertThat(levelOf(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS)).isEqualTo(SettingLevel.PLATFORM)
        assertThat(levelOf(DeliverySettingKeys.REPOS_BASE_PATH)).isEqualTo(SettingLevel.PLATFORM)
        assertThat(levelOf(DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS)).isEqualTo(SettingLevel.PLATFORM)
        assertThat(levelOf(SourceSettingKeys.COLLECTOR)).isEqualTo(SettingLevel.PLATFORM)
        assertThat(levelOf(DeliverySettingKeys.CHAT_TURN_TIMEOUT_MINUTES)).isEqualTo(SettingLevel.PLATFORM)
        assertThat(levelOf(DeliverySettingKeys.CHAT_TURNS_PER_ORGANIZATION)).isEqualTo(SettingLevel.PLATFORM)
    }

    @Test
    fun `connections belong to the organization`() {
        assertThat(levelOf("JIRA_TOKEN", SettingsCategory.INTEGRATION_TOKEN)).isEqualTo(SettingLevel.ORG)
        assertThat(levelOf(DeliverySettingKeys.GITHUB_ORG)).isEqualTo(SettingLevel.ORG)
        assertThat(levelOf(DeliverySettingKeys.S3_BUCKET)).isEqualTo(SettingLevel.ORG)
        assertThat(levelOf(SourceSettingKeys.JIRA)).isEqualTo(SettingLevel.ORG)
    }

    @Test
    fun `everything else belongs to the project`() {
        assertThat(levelOf(DeliverySettingKeys.JIRA_PROJECT_KEY)).isEqualTo(SettingLevel.PROJECT)
        assertThat(levelOf(DeliverySettingKeys.TARGET_REPOS)).isEqualTo(SettingLevel.PROJECT)
        assertThat(levelOf(SourceSettingKeys.PHASES)).isEqualTo(SettingLevel.PROJECT)
        assertThat(levelOf("delivery.a-key-added-later", SettingsCategory.SYSTEM_SETTING)).isEqualTo(SettingLevel.PROJECT)
    }

    @Test
    fun `no key is both a platform and an organization key`() {
        assertThat(SettingScopes.PLATFORM_KEYS intersect SettingScopes.ORG_KEYS).isEmpty()
    }
}
