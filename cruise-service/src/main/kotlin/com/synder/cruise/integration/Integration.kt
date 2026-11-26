package com.synder.cruise.integration

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.settings.domain.SettingSection
import com.synder.cruise.sources.SourceSettingKeys

/**
 * The integrations an organization connects — the cards of Organization settings → Connections, each with every settings
 * key it owns: its addresses and credentials ([IntegrationKeys]) and its source connector's section ([connector]) where it
 * has one. The AI engines' card holds two of them, OpenAI's key and Gemini's. A key of the organization's page belongs to
 * exactly one integration (the catalog's tests hold the two lists equal), so what is said of an integration — that an
 * organization may not use it — is said of its keys.
 *
 * Which ones an organization may use is [IntegrationAvailability]'s: every integration, but one the platform restricts
 * (`platform.restricted-integrations`) and has not enabled for it. The portal cannot work without Jira, GitHub, Files or
 * Claude — its subscription or its API key: those are never restricted ([restrictable] false).
 */
enum class Integration(
    val title: String,
    /** Its card; the card's id is also the name of its connection test, where it has one. */
    val section: SettingSection,
    /** Every settings key it owns, in its card's order. */
    val keys: List<String>,
    /** Its source connector's section, when it has one: one of [keys]. */
    val connector: String? = null,
    val restrictable: Boolean = true,
) {
    JIRA(
        "Jira",
        SettingSection.ORG_JIRA,
        listOf(
            IntegrationKeys.JIRA_URL,
            IntegrationKeys.JIRA_EMAIL,
            IntegrationKeys.JIRA_TOKEN,
            IntegrationKeys.JIRA_OAUTH,
            SourceSettingKeys.JIRA,
        ),
        SourceSettingKeys.JIRA,
        restrictable = false,
    ),
    GITHUB(
        "GitHub",
        SettingSection.ORG_GITHUB,
        listOf(IntegrationKeys.GITHUB_TOKEN, DeliverySettingKeys.GITHUB_ORG, DeliverySettingKeys.BOT_GITHUB_LOGIN, SourceSettingKeys.GIT),
        SourceSettingKeys.GIT,
        restrictable = false,
    ),
    CIRCLECI("CircleCI", SettingSection.ORG_CIRCLECI, listOf(IntegrationKeys.CIRCLECI_TOKEN)),
    FIGMA("Figma", SettingSection.ORG_FIGMA, listOf(IntegrationKeys.FIGMA_TOKEN, SourceSettingKeys.FIGMA), SourceSettingKeys.FIGMA),
    CONFLUENCE(
        "Confluence",
        SettingSection.ORG_CONFLUENCE,
        listOf(IntegrationKeys.CONFLUENCE_EMAIL, IntegrationKeys.CONFLUENCE_TOKEN, SourceSettingKeys.CONFLUENCE),
        SourceSettingKeys.CONFLUENCE,
    ),
    DATA_API("Data API", SettingSection.ORG_DATA_API, listOf(IntegrationKeys.DATA_API_TOKEN, SourceSettingKeys.DATA_API), SourceSettingKeys.DATA_API),
    CLOUDWATCH(
        "CloudWatch Logs",
        SettingSection.ORG_CLOUDWATCH,
        listOf(IntegrationKeys.CLOUDWATCH_ACCESS_KEY_ID, IntegrationKeys.CLOUDWATCH_SECRET_ACCESS_KEY, SourceSettingKeys.CLOUDWATCH),
        SourceSettingKeys.CLOUDWATCH,
    ),
    SLACK(
        "Slack",
        SettingSection.ORG_SLACK,
        listOf(IntegrationKeys.SLACK_TOKEN, IntegrationKeys.SLACK_SIGNING_SECRET, DeliverySettingKeys.SLACK_PROJECT),
    ),
    TEST_SERVER(
        "Test Server",
        SettingSection.ORG_TEST_SERVER,
        listOf(
            IntegrationKeys.TEST_SERVER_BASE_URL,
            IntegrationKeys.TEST_SERVER_EMAIL,
            IntegrationKeys.TEST_SERVER_PASSWORD,
            IntegrationKeys.TEST_SERVER_STATUS_PATH,
            IntegrationKeys.TEST_SERVER_START_PATH,
            IntegrationKeys.TEST_SERVER_NUMBER_FIELD,
            DeliverySettingKeys.QA_TEST_SERVER_URL,
        ),
    ),
    FILES(
        "Files",
        SettingSection.ORG_FILES,
        listOf(
            DeliverySettingKeys.DOC_STORAGE_TARGETS,
            DeliverySettingKeys.S3_ACCESS_KEY,
            DeliverySettingKeys.S3_SECRET_KEY,
            DeliverySettingKeys.S3_REGION,
            DeliverySettingKeys.S3_BUCKET,
            DeliverySettingKeys.S3_FOLDER,
        ),
        restrictable = false,
    ),
    OPENAI("OpenAI", SettingSection.ORG_AI_ENGINE_KEYS, listOf(IntegrationKeys.OPENAI_API_KEY)),
    GEMINI("Gemini", SettingSection.ORG_AI_ENGINE_KEYS, listOf(IntegrationKeys.GEMINI_API_KEY)),
    CLAUDE(
        "Claude",
        SettingSection.ORG_CLAUDE,
        listOf(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, IntegrationKeys.CLAUDE_SUBSCRIPTION_OWNER, IntegrationKeys.ANTHROPIC_API_KEY),
        restrictable = false,
    ),
    ;

    companion object {
        private val byKey: Map<String, Integration> = entries.flatMap { integration -> integration.keys.map { it to integration } }.toMap()

        /** The integrations whose sources a snapshot may hold besides Jira's, in the order the prompts name them. */
        val SNAPSHOT_CONNECTORS: Set<Integration> = linkedSetOf(FIGMA, CONFLUENCE, DATA_API, CLOUDWATCH)

        /** The integration settings key [key] belongs to; null for a key no integration owns — a project's, the server's. */
        fun ofKey(key: String): Integration? = byKey[key]

        /** The integration whose connection test is named [name] (`/api/integrations/health/{name}`); null for none. */
        fun ofConnectionTest(name: String): Integration? =
            entries.singleOrNull {
                it.section.id == name &&
                    it.section != SettingSection.ORG_AI_ENGINE_KEYS
            }

        /** The integration named [id] in any case — `DATA_API`, `data_api` —, or null. */
        fun named(id: String): Integration? = entries.firstOrNull { it.name.equals(id.trim(), ignoreCase = true) }
    }
}
