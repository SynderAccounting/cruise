package com.synder.cruise.integration

/**
 * Keys of the integrations' addresses and credentials. Each is an organization connection (an `INTEGRATION_TOKEN` row,
 * [com.synder.cruise.settings.domain.SettingScopes]) that a project may override, except Slack's two, which are read with no project.
 */
object IntegrationKeys {
    const val JIRA_URL = "JIRA_URL"
    const val JIRA_EMAIL = "JIRA_EMAIL"
    const val JIRA_TOKEN = "JIRA_TOKEN"

    /**
     * Secret JSON row of a Jira connected through Atlassian: site, cloud id, account and OAuth refresh token
     * ([com.synder.cruise.integration.jira.atlassian.JiraAtlassianConnection]). When set, Jira is called through Atlassian's API
     * instead of [JIRA_EMAIL] and [JIRA_TOKEN]. Written only by Connect with Atlassian; never overridden by a project.
     */
    const val JIRA_OAUTH = "JIRA_OAUTH"
    const val GITHUB_TOKEN = "GITHUB_TOKEN"
    const val CIRCLECI_TOKEN = "CIRCLECI_TOKEN"
    const val FIGMA_TOKEN = "FIGMA_TOKEN"
    const val CONFLUENCE_EMAIL = "CONFLUENCE_EMAIL"
    const val CONFLUENCE_TOKEN = "CONFLUENCE_TOKEN"
    const val DATA_API_TOKEN = "DATA_API_TOKEN"
    const val CLOUDWATCH_ACCESS_KEY_ID = "CLOUDWATCH_ACCESS_KEY_ID"
    const val CLOUDWATCH_SECRET_ACCESS_KEY = "CLOUDWATCH_SECRET_ACCESS_KEY"
    const val SLACK_TOKEN = "SLACK_TOKEN"
    const val SLACK_SIGNING_SECRET = "SLACK_SIGNING_SECRET"

    /** The test-server management application: its address and the account the portal signs in with. */
    const val TEST_SERVER_BASE_URL = "TEST_SERVER_BASE_URL"
    const val TEST_SERVER_EMAIL = "TEST_SERVER_EMAIL"
    const val TEST_SERVER_PASSWORD = "TEST_SERVER_PASSWORD"

    /**
     * That application's API: the path reporting its servers, the path starting a deploy, and the field carrying a server's
     * number in the start call ([com.synder.cruise.integration.testserver.TestServerClient]). Unset: the connection is not set up.
     */
    const val TEST_SERVER_STATUS_PATH = "TEST_SERVER_STATUS_PATH"
    const val TEST_SERVER_START_PATH = "TEST_SERVER_START_PATH"
    const val TEST_SERVER_NUMBER_FIELD = "TEST_SERVER_NUMBER_FIELD"

    /** API keys of the Codex and Gemini CLIs; a session gets each as the environment variable of the same name. */
    const val OPENAI_API_KEY = "OPENAI_API_KEY"
    const val GEMINI_API_KEY = "GEMINI_API_KEY"

    /**
     * The Claude subscription: the `claude setup-token` token (every Claude run of its projects signs in with it, as the
     * environment variable of the same name) and the name of the person whose monthly credit it draws, which the token doesn't say.
     */
    const val CLAUDE_CODE_OAUTH_TOKEN = "CLAUDE_CODE_OAUTH_TOKEN"
    const val CLAUDE_SUBSCRIPTION_OWNER = "CLAUDE_SUBSCRIPTION_OWNER"

    /**
     * Anthropic API key Claude runs sign in with instead of the subscription when `delivery.engine-auth` → `anthropic.method` is
     * `apiKey`; set as the environment variable of the same name, never beside the token ([com.synder.cruise.delivery.engine.ClaudeProcessEnvironment]).
     */
    const val ANTHROPIC_API_KEY = "ANTHROPIC_API_KEY"

    val ALL: Set<String> =
        setOf(
            JIRA_URL,
            JIRA_EMAIL,
            JIRA_TOKEN,
            JIRA_OAUTH,
            GITHUB_TOKEN,
            CIRCLECI_TOKEN,
            FIGMA_TOKEN,
            CONFLUENCE_EMAIL,
            CONFLUENCE_TOKEN,
            DATA_API_TOKEN,
            CLOUDWATCH_ACCESS_KEY_ID,
            CLOUDWATCH_SECRET_ACCESS_KEY,
            SLACK_TOKEN,
            SLACK_SIGNING_SECRET,
            TEST_SERVER_BASE_URL,
            TEST_SERVER_EMAIL,
            TEST_SERVER_PASSWORD,
            TEST_SERVER_STATUS_PATH,
            TEST_SERVER_START_PATH,
            TEST_SERVER_NUMBER_FIELD,
            OPENAI_API_KEY,
            GEMINI_API_KEY,
            CLAUDE_CODE_OAUTH_TOKEN,
            CLAUDE_SUBSCRIPTION_OWNER,
            ANTHROPIC_API_KEY,
        )
}
