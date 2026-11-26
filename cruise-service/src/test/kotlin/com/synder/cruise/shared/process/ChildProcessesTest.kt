package com.synder.cruise.shared.process

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ChildProcessesTest {
    /** The cruise-service environment on a server — its compose file and the image — with made-up values. */
    private val server =
        mapOf(
            "SPRING_PROFILES_ACTIVE" to "production",
            "DB_URL" to "jdbc:postgresql://postgres:5432/cruise",
            "DB_USERNAME" to "cruise",
            "DB_PASSWORD" to "db-password",
            "JWT_SECRET" to "jwt-secret",
            "DATA_ENCRYPTION_KEY" to "data-key",
            "GOOGLE_CLIENT_ID" to "client-id",
            "GOOGLE_CLIENT_SECRET" to "client-secret",
            "GITHUB_SIGN_IN_CLIENT_ID" to "github-client-id",
            "GITHUB_SIGN_IN_CLIENT_SECRET" to "github-client-secret",
            "ATLASSIAN_SIGN_IN_CLIENT_ID" to "atlassian-client-id",
            "ATLASSIAN_SIGN_IN_CLIENT_SECRET" to "atlassian-client-secret",
            "CLAUDE_CODE_OAUTH_TOKEN" to "oauth-token",
            "CLAUDE_CONFIG_DIR" to "/home/cruise/repos/.claude-cli",
            "DELIVERY_REPOS_BASE_PATH" to "/home/cruise/repos",
            "HOME" to "/home/cruise/repos",
            "PATH" to "/usr/local/bin:/usr/bin:/bin",
            "JAVA_HOME" to "/usr/lib/jvm/default-jvm",
            "LANG" to "C.UTF-8",
            "SHELL" to "/bin/bash",
            "JAVA_OPTS" to "-Xmx768m -XX:MaxMetaspaceSize=384m",
            "SERVER_PORT" to "8080",
            "FRONTEND_URL" to "https://cruise.example.com",
        )

    private val portalSecrets =
        listOf(
            "SPRING_PROFILES_ACTIVE",
            "DB_URL",
            "DB_USERNAME",
            "DB_PASSWORD",
            "JWT_SECRET",
            "DATA_ENCRYPTION_KEY",
            "GOOGLE_CLIENT_ID",
            "GOOGLE_CLIENT_SECRET",
            "GITHUB_SIGN_IN_CLIENT_ID",
            "GITHUB_SIGN_IN_CLIENT_SECRET",
            "ATLASSIAN_SIGN_IN_CLIENT_ID",
            "ATLASSIAN_SIGN_IN_CLIENT_SECRET",
        )

    @Test
    fun `the portal's own configuration is not handed on - its database, its JWT key, its sign-in services, Spring itself`() {
        val environment = ChildProcesses.builder(listOf("true"), server).environment()

        assertThat(environment.keys).doesNotContainAnyElementsOf(portalSecrets)
    }

    @Test
    fun `everything else is handed on as it is, the Claude config directory and home included`() {
        val environment = ChildProcesses.builder(listOf("true"), server).environment()

        assertThat(environment).isEqualTo(server.filterKeys { it !in portalSecrets && it != "CLAUDE_CODE_OAUTH_TOKEN" })
        assertThat(environment).containsEntry("CLAUDE_CONFIG_DIR", "/home/cruise/repos/.claude-cli")
    }

    /**
     * The server's Claude token is the seed organization's credit, and git, its hooks, npm's install
     * scripts, Codex and Gemini have no use for it. No child inherits it; a `claude` run gets its project's token from
     * ClaudeProcessEnvironment instead.
     */
    @Test
    fun `the server's Claude token reaches no child - git, npm, Codex or Gemini`() {
        for (command in listOf(listOf("git", "commit"), listOf("npm", "ci"), listOf("codex", "exec"), listOf("gemini"), listOf("claude"))) {
            assertThat(ChildProcesses.builder(command, server).environment()).describedAs("$command").doesNotContainKey("CLAUDE_CODE_OAUTH_TOKEN")
        }
        assertThat(ChildProcesses.isPortalSecret("CLAUDE_CODE_OAUTH_TOKEN")).isTrue()
    }

    /**
     * The key of every stored secret. No other rule names it — no portal prefix, no API_KEY or ACCESS_KEY ending, no TOKEN
     * part — so ENCRYPTION does.
     */
    @Test
    fun `the data encryption key reaches no child`() {
        assertThat(ChildProcesses.isPortalSecret("DATA_ENCRYPTION_KEY")).isTrue()
        for (command in listOf(listOf("git", "commit"), listOf("npm", "ci"), listOf("claude"))) {
            assertThat(ChildProcesses.builder(command, server).environment()).describedAs("$command").doesNotContainKey("DATA_ENCRYPTION_KEY")
        }
    }

    @Test
    fun `nothing of the JVM's own environment slips in beside what was given`() {
        val environment = ChildProcesses.builder(listOf("true"), mapOf("PATH" to "/bin")).environment()

        assertThat(environment).isEqualTo(mapOf("PATH" to "/bin"))
    }

    @Test
    fun `a variable named like a credential is not handed on, whatever it is called`() {
        val credentials =
            listOf(
                "AWS_SECRET_ACCESS_KEY",
                "GITHUB_TOKEN",
                "GH_TOKEN",
                "OPENAI_API_KEY",
                "GEMINI_API_KEY",
                "NPM_PASSWORD",
                "SSH_PRIVATE_KEY",
                "gcp_credentials",
                "SPRING_DATASOURCE_PASSWORD",
                "JWT_ACCESS_EXPIRATION",
                "ANTHROPIC_API_KEY",
                "SLACK_BOT_TOKEN",
                "HF_TOKEN",
                "S3_ACCESS_KEY",
                "SERVICE_APIKEY",
                "SMTP_PASSWD",
            )

        assertThat(credentials.filterNot(ChildProcesses::isPortalSecret)).isEmpty()
    }

    /** A setting that merely counts tokens, or tunes how a key is fetched, is the agent's own configuration: it stays. */
    @Test
    fun `settings that count tokens or tune a key helper still reach the agent`() {
        val settings =
            listOf(
                "CLAUDE_CODE_MAX_OUTPUT_TOKENS",
                "MAX_THINKING_TOKENS",
                "MAX_MCP_OUTPUT_TOKENS",
                "CLAUDE_CODE_API_KEY_HELPER_TTL_MS",
            )

        assertThat(settings.filter(ChildProcesses::isPortalSecret)).isEmpty()
    }

    @Test
    fun `a real child sees exactly the environment it was given`() {
        val process = ChildProcesses.builder(listOf("/usr/bin/env"), server).redirectErrorStream(true).start()
        val printed =
            process.inputStream
                .bufferedReader()
                .readLines()
                .map { it.substringBefore('=') }
        process.waitFor()

        assertThat(printed).doesNotContainAnyElementsOf(portalSecrets + "CLAUDE_CODE_OAUTH_TOKEN")
        assertThat(printed).contains("CLAUDE_CONFIG_DIR", "HOME", "PATH", "JAVA_HOME")
    }
}
