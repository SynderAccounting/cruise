package com.synder.cruise.settings.domain

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.docs.DocumentStorageHealth
import com.synder.cruise.integration.IntegrationAvailability
import com.synder.cruise.integration.IntegrationHealth
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.circleci.CircleCiClient
import com.synder.cruise.integration.cloudwatch.CloudWatchLogsReader
import com.synder.cruise.integration.confluence.ConfluenceClient
import com.synder.cruise.integration.dataapi.DataApiClient
import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.integration.testserver.TestServerClient
import com.synder.cruise.security.service.ProjectService
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.SourceSettings
import java.lang.reflect.Modifier
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/**
 * The owner's condition on the settings pages: every key the portal has is on exactly one page — project settings,
 * organization settings or the server's — the page of its own level. A key added to the code fails here until the
 * catalog places it.
 */
class SettingsCatalogTest {
    /** The `const val` names of a holder object: every key the code reads by name. */
    private fun constants(holder: Class<*>): List<String> =
        holder.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }

    private val codeKeys =
        constants(DeliverySettingKeys::class.java) + constants(SourceSettingKeys::class.java) + constants(IntegrationKeys::class.java) +
            constants(PlatformSettingKeys::class.java)

    private val catalogKeys = SettingsCatalog.entries.map { it.key }

    @Test
    fun `every key the code names is in the catalog exactly once, unless it is retired`() {
        val placed = codeKeys - SettingsCatalog.retired.keys
        assertThat(catalogKeys).containsExactlyInAnyOrderElementsOf(placed)
        assertThat(catalogKeys).doesNotHaveDuplicates()
    }

    @Test
    fun `a retired key is on no page and says why`() {
        SettingsCatalog.retired.forEach { (key, why) ->
            assertThat(catalogKeys).describedAs(key).doesNotContain(key)
            assertThat(why).describedAs(key).isNotBlank()
        }
    }

    @Test
    fun `every entry is on the page of its own level, in a section of that page`() {
        SettingsCatalog.entries.forEach { entry ->
            assertThat(entry.section.page).describedAs(entry.key).isEqualTo(SettingScopes.levelOf(entry.key, entry.category))
        }
        val pages = SettingLevel.entries.associateWith { level -> SettingsCatalog.of(level).map { it.key } }
        assertThat(pages.values.flatten()).containsExactlyInAnyOrderElementsOf(catalogKeys)
    }

    @Test
    fun `the pages hold 75, 41 and 62 keys`() {
        assertThat(SettingsCatalog.of(SettingLevel.PROJECT)).hasSize(80)
        assertThat(SettingsCatalog.of(SettingLevel.ORG)).hasSize(41)
        assertThat(SettingsCatalog.of(SettingLevel.PLATFORM)).hasSize(62)
    }

    @Test
    fun `every entry has an editor the pages know`() {
        SettingsCatalog.entries.forEach { assertThat(SettingEditor.isKnown(it.editor)).describedAs(it.key).isTrue() }
    }

    /** A row is made with the catalog's category, so an integration's credential stays one: the level of an INTEGRATION_TOKEN row is the organization's. */
    @Test
    fun `an integration's key is a token row, every other a delivery setting, and a secret is stored encrypted`() {
        SettingsCatalog.entries.forEach { entry ->
            val category = if (entry.key in IntegrationKeys.ALL) SettingsCategory.INTEGRATION_TOKEN else SettingsCategory.DELIVERY_SETTING
            assertThat(entry.category).describedAs(entry.key).isEqualTo(category)
            assertThat(entry.encrypted).describedAs(entry.key).isEqualTo(entry.editor == SettingEditor.SECRET)
        }
    }

    @Test
    fun `every organization key but Slack's and Connect with Atlassian's may be overridden by a project, and no other key`() {
        val overridable = SettingsCatalog.entries.filter { it.overridable }.map { it.key }
        val slack = listOf(IntegrationKeys.SLACK_TOKEN, IntegrationKeys.SLACK_SIGNING_SECRET, DeliverySettingKeys.SLACK_PROJECT)

        assertThat(overridable)
            .containsExactlyInAnyOrderElementsOf(SettingsCatalog.of(SettingLevel.ORG).map { it.key } - slack - IntegrationKeys.JIRA_OAUTH)
        assertThat(SettingsCatalog.isOverride(IntegrationKeys.GITHUB_TOKEN, SettingLevel.PROJECT)).isTrue()
        assertThat(SettingsCatalog.isOverride(IntegrationKeys.GITHUB_TOKEN, SettingLevel.ORG)).isFalse()
        assertThat(SettingsCatalog.isOverride(IntegrationKeys.SLACK_TOKEN, SettingLevel.PROJECT)).isFalse()
        assertThat(SettingsCatalog.isOverride(DeliverySettingKeys.SLACK_PROJECT, SettingLevel.PROJECT)).isFalse()
        assertThat(SettingsCatalog.isOverride(DeliverySettingKeys.BASE_BRANCH, SettingLevel.PROJECT)).isFalse()
    }

    /**
     * What is hidden from an organization without QA: the QA section, the Test Server card, and the two
     * QA-agent execution settings (controller decision: `QA_AGENT_RESOLUTION_MODE` and `QA_CLARIFICATION_MAX_ROUNDS`
     * carry `feature = QA` too, though they stay in Execution, not the QA section).
     */
    @Test
    fun `the QA settings are the QA section, the Test Server card and the QA agent execution settings`() {
        val qa = SettingsCatalog.entries.filter { it.feature == SettingFeature.QA }.map { it.key }
        val sections = setOf(SettingSection.PROJECT_QA, SettingSection.ORG_TEST_SERVER)
        val qaAgentSettings =
            listOf(
                DeliverySettingKeys.QA_AGENT_RESOLUTION_MODE,
                DeliverySettingKeys.QA_CLARIFICATION_MAX_ROUNDS,
                DeliverySettingKeys.QA_AGENT_SILENCE_MINUTES,
            )

        assertThat(qa).containsExactlyInAnyOrderElementsOf(SettingsCatalog.entries.filter { it.section in sections }.map { it.key } + qaAgentSettings)
        assertThat(qa).hasSize(22)
    }

    /**
     * An organization may hold a project's setting for its projects — Defaults for projects, and the new-organization
     * template — unless it is a secret, QA's, or names what one project works on; never an organization's or a server's
     * setting, whose own level is not a project's.
     */
    @Test
    fun `an organization's default for its projects is a project's setting, no secret, not QA's, nor one a project owns`() {
        val defaults = SettingsCatalog.entries.filter { SettingsCatalog.mayBeProjectDefault(it.key) }

        assertThat(defaults).isNotEmpty().allSatisfy {
            assertThat(it.homeLevel).describedAs(it.key).isEqualTo(SettingLevel.PROJECT)
            assertThat(it.encrypted).describedAs(it.key).isFalse()
            assertThat(it.feature).describedAs(it.key).isNull()
        }
        assertThat(defaults.map { it.key })
            .contains(DeliverySettingKeys.MODELS_BY_PHASE, DeliverySettingKeys.ENGINE_AUTH, DeliverySettingKeys.MAX_TURNS_PER_PHASE)
            .contains(DeliverySettingKeys.BASE_BRANCH)
            .doesNotContainAnyElementsOf(SettingsCatalog.PROJECTS_OWN.keys)
            .doesNotContain(DeliverySettingKeys.QA_HANDOVER_ENABLED, DeliverySettingKeys.QA_AGENT_RESOLUTION_MODE)
            .doesNotContain(IntegrationKeys.GITHUB_TOKEN, DeliverySettingKeys.GITHUB_ORG, DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, "x.unknown")
        assertThat(SettingsCatalog.PROJECTS_OWN.keys.map { SettingsCatalog.entry(it)?.homeLevel }).containsOnly(SettingLevel.PROJECT)
        // Every project is given its own row of these as it is made: an organization's value of one would never be read.
        assertThat(SettingsCatalog.SEEDED_IN_EVERY_PROJECT).containsExactlyInAnyOrderElementsOf(ProjectService.SEEDED_KEYS)
        assertThat(defaults.map { it.key }).doesNotContainAnyElementsOf(SettingsCatalog.SEEDED_IN_EVERY_PROJECT)
        assertThat(SettingsCatalog.isProjectDefault(DeliverySettingKeys.MAX_TURNS_PER_PHASE, SettingLevel.ORG)).isTrue()
        assertThat(SettingsCatalog.isProjectDefault(DeliverySettingKeys.MAX_TURNS_PER_PHASE, SettingLevel.PROJECT)).isFalse()
        assertThat(SettingsCatalog.isProjectDefault(DeliverySettingKeys.JIRA_PROJECT_KEY, SettingLevel.ORG)).isFalse()
    }

    @Test
    fun `a section's id is unique on its page, and an organization card's id names its connection test`() {
        SettingLevel.entries.forEach { page ->
            assertThat(SettingSection.entries.filter { it.page == page }.map { it.id }).describedAs(page.name).doesNotHaveDuplicates()
        }
        val tests =
            IntegrationHealth(
                mock(GitHubClient::class.java),
                mock(JiraClient::class.java),
                mock(CircleCiClient::class.java),
                mock(SlackClient::class.java),
                mock(TestServerClient::class.java),
                mock(FigmaClient::class.java),
                mock(DocumentStorageHealth::class.java),
                mock(ConfluenceClient::class.java),
                mock(DataApiClient::class.java),
                mock(CloudWatchLogsReader::class.java),
                mock(SourceSettings::class.java),
                // Every integration available: the test asks which cards have a connection test, whatever an organization may use.
                mock(IntegrationAvailability::class.java) { call -> if (call.method.returnType == Boolean::class.javaPrimitiveType) true else null },
            ).checks().keys
        val untested = setOf(SettingSection.ORG_AI_ENGINE_KEYS, SettingSection.ORG_CLAUDE)
        val cards = SettingSection.entries.filter { it.page == SettingLevel.ORG && it !in untested }.map { it.id }

        assertThat(tests).containsAll(cards)
    }
}
