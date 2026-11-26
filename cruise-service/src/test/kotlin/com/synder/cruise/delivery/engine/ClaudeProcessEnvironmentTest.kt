package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.shared.process.ChildProcesses
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TestTenancy
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock

/**
 * What a `claude` process gets from its project: the seed project exactly what it inherits, every other project
 * its subscription and a config directory of its own, made once — two first runs at once included — with copies of the
 * server's `settings.json` and `CLAUDE.md` and links to its skills, agents and commands. The server's directory is always
 * one under [tmp], never the real home's.
 */
class ClaudeProcessEnvironmentTest {
    @TempDir lateinit var tmp: File

    private val acmeWeb = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
    private var tenant: Tenant? = TestTenancy.SEED
    private var subscription: ClaudeSubscription? = null

    private val subscriptions: ClaudeSubscriptions =
        mock(ClaudeSubscriptions::class.java) { call -> if (call.method.name == "resolve") subscription else null }

    /** The rows a project reads its Claude method and API key from: none — the subscription — unless a test adds them. */
    private val rows = mutableListOf<SettingsEntry>()
    private val repository: SettingsRepository =
        mock(SettingsRepository::class.java) { call -> if (call.method.name == "findAllByKey") rows.filter { it.key == call.arguments[0] } else null }
    private val settingsService: SettingsService =
        mock(SettingsService::class.java) { call -> if (call.method.name == "decrypted") (call.arguments[0] as SettingsEntry).value else null }
    private val credentials = ClaudeCredentials(repository, settingsService, subscriptions)
    private val projectRoot get() = File(tmp, "repos/.projects/acme-web")
    private val settings: DeliverySettingsResolver =
        mock(DeliverySettingsResolver::class.java) { call ->
            if (call.method.name == "getString" && call.arguments[0] == DeliverySettingKeys.REPOS_BASE_PATH) projectRoot.path else null
        }

    /** The server's environment, as the compose file sets it on the server. */
    private val serverConfig get() = File(tmp, "repos/.claude-cli")
    private val server
        get() =
            mapOf(
                "PATH" to "/usr/local/bin:/usr/bin:/bin",
                "HOME" to File(tmp, "repos").path,
                ClaudeProcessEnvironment.TOKEN to "sk-ant-oat01-server-token-4f2c",
                ClaudeProcessEnvironment.CONFIG_DIR to serverConfig.path,
            )
    private var serverEnvironment: Map<String, String>? = null

    /** The bean as the server makes it, reading [serverEnvironment] — unless a test sets one, a home with nothing in it. */
    private fun environment() =
        ClaudeProcessEnvironment({ tenant }, credentials, settings) {
            ClaudeProcessEnvironment.serverConfigDirOf(serverEnvironment ?: mapOf("HOME" to File(tmp, "empty-home").path))
        }

    /**
     * A `claude` run of the seed project's environment — what ChildProcesses hands it, then [ClaudeProcessEnvironment.apply] — is byte for
     * byte the one it had when every child still inherited the server's token, now that the seed organization's row holds that
     * token; with no row the run is refused, as any organization's is — the server's own token stands in for nobody. Every
     * other child of the portal — git and its hooks, npm, Codex, Gemini — gets no token at all.
     */
    @Test
    fun `the seed project's claude gets exactly the environment it had before, from its row alone, and no other child gets a token`() {
        serverEnvironment = server
        val token = server.getValue(ClaudeProcessEnvironment.TOKEN)
        subscription = ClaudeSubscription(token, ClaudeSubscription.Source.ORG, "Imported from the server's environment")
        val environment = ChildProcesses.builder(listOf("claude", "-p", "hi"), server).environment()

        environment().apply(environment)

        assertThat(environment).isEqualTo(server)
        subscription = null
        val unsigned = ChildProcesses.builder(listOf("claude", "-p", "hi"), server).environment()
        assertThatThrownBy { environment().apply(unsigned) }
            .describedAs("no subscription: the server's token signs in no run")
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage(ClaudeSubscriptions.REQUIRED)

        val nothingSet = server - ClaudeProcessEnvironment.TOKEN
        val credentials = mock(CredentialResolver::class.java)
        val others =
            mapOf(
                "git" to ChildProcesses.builder(listOf("git", "commit"), server).environment(),
                "npm" to ChildProcesses.builder(listOf("npm", "ci"), server).environment(),
                "codex" to
                    ChildProcesses.builder(listOf("codex"), server).environment().also {
                        CodexEngine { "codex" }.injectAuthEnv(it, credentials, AuthMethod.API_KEY)
                    },
                "gemini" to
                    ChildProcesses.builder(listOf("gemini"), server).environment().also {
                        GeminiEngine { "gemini" }.injectAuthEnv(it, credentials, AuthMethod.SUBSCRIPTION)
                    },
            )
        others.forEach { (child, environment) -> assertThat(environment).describedAs(child).isEqualTo(nothingSet) }
        assertThat(File(tmp, "repos/.projects")).describedAs("no project directory is made for Backend").doesNotExist()
    }

    @Test
    fun `another project's claude gets its own token and config directory, with the server's settings copied in`() {
        serverEnvironment = server
        File(serverConfig, "settings.json").apply { parentFile.mkdirs() }.writeText("{\"includeCoAuthoredBy\": false}\n")
        tenant = acmeWeb
        subscription = ClaudeSubscription("sk-ant-oat01-acme-token", ClaudeSubscription.Source.ORG, "Alex Morgan")
        val environment = server.toMutableMap()

        environment().apply(environment)

        val own = File(projectRoot, ".claude-cli")
        assertThat(environment[ClaudeProcessEnvironment.TOKEN]).isEqualTo("sk-ant-oat01-acme-token")
        assertThat(environment[ClaudeProcessEnvironment.CONFIG_DIR]).isEqualTo(own.path)
        assertThat(environment["HOME"]).isEqualTo(server["HOME"])
        assertThat(File(own, "settings.json").readText()).isEqualTo("{\"includeCoAuthoredBy\": false}\n")
    }

    /**
     * Claude API key: a project whose method is the API key gets `ANTHROPIC_API_KEY` and no token — whatever its
     * environment held of either, and though its organization has a subscription too: the CLI prefers a key it finds beside
     * a token, so a run never gets both.
     */
    @Test
    fun `a project on the API key gets its key and no token, and one on the subscription gets its token and no key`() {
        serverEnvironment = server
        tenant = acmeWeb
        subscription = ClaudeSubscription("sk-ant-oat01-acme-token", ClaudeSubscription.Source.ORG, "Alex Morgan")
        rows += entry(DeliverySettingKeys.ENGINE_AUTH, """{"anthropic":{"method":"apiKey"}}""", acmeWeb.orgId, null)
        rows += entry(IntegrationKeys.ANTHROPIC_API_KEY, "sk-ant-api03-acme-key", acmeWeb.orgId, null)
        val inherited = server + (ClaudeProcessEnvironment.API_KEY to "sk-ant-api03-stray-server-key")

        val onKey = inherited.toMutableMap().also { environment().apply(it) }

        assertThat(onKey[ClaudeProcessEnvironment.API_KEY]).isEqualTo("sk-ant-api03-acme-key")
        assertThat(onKey).doesNotContainKey(ClaudeProcessEnvironment.TOKEN)
        assertThat(onKey[ClaudeProcessEnvironment.CONFIG_DIR]).isEqualTo(File(projectRoot, ".claude-cli").path)

        rows += entry(IntegrationKeys.ANTHROPIC_API_KEY, "sk-ant-api03-web-own-key", acmeWeb.orgId, acmeWeb.projectId)
        val own = inherited.toMutableMap().also { environment().apply(it) }
        assertThat(own[ClaudeProcessEnvironment.API_KEY]).describedAs("the project's override").isEqualTo("sk-ant-api03-web-own-key")

        rows += entry(DeliverySettingKeys.ENGINE_AUTH, """{"anthropic":{"method":"subscription"}}""", acmeWeb.orgId, acmeWeb.projectId)
        val onSubscription = inherited.toMutableMap().also { environment().apply(it) }
        assertThat(onSubscription[ClaudeProcessEnvironment.TOKEN]).isEqualTo("sk-ant-oat01-acme-token")
        assertThat(onSubscription).doesNotContainKey(ClaudeProcessEnvironment.API_KEY)
    }

    @Test
    fun `a project on the API key with none set gets no Claude run, though its organization has a subscription`() {
        serverEnvironment = server
        tenant = acmeWeb
        subscription = ClaudeSubscription("sk-ant-oat01-acme-token", ClaudeSubscription.Source.ORG, null)
        rows += entry(DeliverySettingKeys.ENGINE_AUTH, """{"anthropic":{"method":"apikey"}}""", acmeWeb.orgId, null)
        rows += entry(IntegrationKeys.ANTHROPIC_API_KEY, "sk-ant-api03-a-platform-row", null, null)

        assertThatThrownBy { environment().apply(server.toMutableMap()) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage(ClaudeCredentials.API_KEY_REQUIRED)
    }

    @Test
    fun `a settings file the project's directory has is never touched`() {
        serverEnvironment = server
        File(serverConfig, "settings.json").apply { parentFile.mkdirs() }.writeText("{\"includeCoAuthoredBy\": false}\n")
        val own = File(File(projectRoot, ".claude-cli").apply { mkdirs() }, "settings.json").apply { writeText("{\"model\": \"opus\"}\n") }
        tenant = acmeWeb
        subscription = ClaudeSubscription("sk-ant-oat01-acme-token", ClaudeSubscription.Source.PROJECT, null)

        environment().apply(server.toMutableMap())

        assertThat(own.readText()).isEqualTo("{\"model\": \"opus\"}\n")
    }

    @Test
    fun `with no CLAUDE_CONFIG_DIR the server's settings are the CLI's default ones, and with none the directory is made empty`() {
        val home = File(tmp, "home")
        File(home, ".claude/settings.json").apply { parentFile.mkdirs() }.writeText("{}\n")
        serverEnvironment = mapOf("HOME" to home.path)
        tenant = acmeWeb
        subscription = ClaudeSubscription("sk-ant-oat01-acme-token", ClaudeSubscription.Source.ORG, null)

        environment().apply(mutableMapOf())
        assertThat(File(projectRoot, ".claude-cli/settings.json").readText()).isEqualTo("{}\n")

        File(projectRoot, ".claude-cli").deleteRecursively()
        serverEnvironment = mapOf("HOME" to File(tmp, "nobody").path)
        environment().apply(mutableMapOf())
        assertThat(File(projectRoot, ".claude-cli")).isDirectory()
        assertThat(File(projectRoot, ".claude-cli/settings.json")).doesNotExist()
    }

    /**
     * Two first runs of a project at once — a phase session and a Chat turn, say: both start, each finding the
     * directory made, the settings whole — never half a copy — and the skills linked; one copy and one link are left, with
     * nothing beside them.
     */
    @Test
    fun `two first runs of a project at once both start, each with whole copies, and leave one of each`() {
        serverEnvironment = server
        val settingsText = "{\"includeCoAuthoredBy\": false, \"env\": {\"PADDING\": \"${"x".repeat(2_000_000)}\"}}\n"
        File(serverConfig, "settings.json").apply { parentFile.mkdirs() }.writeText(settingsText)
        repeat(SKILLS) { File(serverConfig, "skills/gstack/skill-$it/SKILL.md").apply { parentFile.mkdirs() }.writeText("# skill $it\n") }
        tenant = acmeWeb
        subscription = ClaudeSubscription("sk-ant-oat01-acme-token", ClaudeSubscription.Source.ORG, null)
        val own = File(projectRoot, ".claude-cli")
        val pool = Executors.newFixedThreadPool(RUNS)
        try {
            repeat(ROUNDS) { round ->
                deleteLinksNotTargets(own)
                val start = CyclicBarrier(RUNS)
                val runs =
                    List(RUNS) {
                        pool.submit<Pair<String, Int>> {
                            start.await(10, TimeUnit.SECONDS)
                            environment().apply(mutableMapOf())
                            // What this run's claude finds the moment it starts.
                            File(own, "settings.json").readText() to File(own, "skills/gstack").list().orEmpty().size
                        }
                    }
                runs.forEach { assertThat(it.get(30, TimeUnit.SECONDS)).describedAs("round $round").isEqualTo(settingsText to SKILLS) }
                assertThat(own.list()).describedAs("round $round").containsExactlyInAnyOrder("settings.json", "skills")
                assertThat(Files.isSymbolicLink(File(own, "skills").toPath())).describedAs("round $round").isTrue()
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * The server's instructions come along as the project's own copy, its skills, agents and commands as links to the
     * server's directories — gstack's skills, which the prompts send agents to, are too big to copy for every project. Each
     * once, where the server has it, never over what the project's directory has of its own; the server's state never.
     */
    @Test
    fun `another project's directory copies the server's instructions, links its skills, agents and commands, and leaves its state`() {
        serverEnvironment = server
        val onServer = { path: String, text: String -> File(serverConfig, path).apply { parentFile.mkdirs() }.writeText(text) }
        onServer("settings.json", "{}\n")
        onServer("CLAUDE.md", "# the server's instructions\n")
        onServer("skills/gstack/review/SKILL.md", "# review\n")
        onServer("agents/planner.md", "# planner\n")
        onServer("commands/ship.md", "# ship\n")
        for (state in listOf("plugins/installed_plugins.json", "projects/-repos/1.jsonl", "sessions/1.json", "history.jsonl", ".claude.json")) {
            onServer(state, "{}\n")
        }
        // Commands the project's directory has of its own already: they stay, with no link put over them.
        val ownCommand = File(projectRoot, ".claude-cli/commands/deploy.md").apply { parentFile.mkdirs() }.apply { writeText("# deploy\n") }
        tenant = acmeWeb
        subscription = ClaudeSubscription("sk-ant-oat01-acme-token", ClaudeSubscription.Source.ORG, null)

        environment().apply(mutableMapOf())

        val own = File(projectRoot, ".claude-cli")
        assertThat(own.list()).containsExactlyInAnyOrder("settings.json", "CLAUDE.md", "skills", "agents", "commands")
        assertThat(Files.isSymbolicLink(File(own, "CLAUDE.md").toPath())).isFalse()
        assertThat(File(own, "CLAUDE.md").readText()).isEqualTo("# the server's instructions\n")
        for (linked in listOf("skills", "agents")) {
            assertThat(Files.readSymbolicLink(File(own, linked).toPath())).describedAs(linked).isEqualTo(File(serverConfig, linked).toPath())
        }
        assertThat(File(own, "skills/gstack/review/SKILL.md").readText()).isEqualTo("# review\n")
        assertThat(Files.isSymbolicLink(File(own, "commands").toPath())).isFalse()
        assertThat(File(own, "commands").list()).containsExactly("deploy.md")
        assertThat(ownCommand.readText()).isEqualTo("# deploy\n")

        // Made once: the project's CLAUDE.md stays its own, and what the server's skills gain later shows through the link.
        File(own, "CLAUDE.md").writeText("# the project's own\n")
        onServer("CLAUDE.md", "# the server's, changed\n")
        onServer("skills/gstack/ship/SKILL.md", "# ship\n")

        environment().apply(mutableMapOf())

        assertThat(File(own, "CLAUDE.md").readText()).isEqualTo("# the project's own\n")
        assertThat(File(own, "skills/gstack/ship/SKILL.md").readText()).isEqualTo("# ship\n")
        assertThat(own.list()).containsExactlyInAnyOrder("settings.json", "CLAUDE.md", "skills", "agents", "commands")
    }

    @Test
    fun `an organization with no subscription gets no Claude run, and nothing runs without a project`() {
        tenant = acmeWeb
        assertThatThrownBy { environment().apply(mutableMapOf()) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage(ClaudeSubscriptions.REQUIRED)

        for (none in listOf(null, Tenant.PLATFORM, Tenant(acmeWeb.orgId, null))) {
            tenant = none
            assertThatThrownBy { environment().apply(mutableMapOf()) }.isInstanceOf(IllegalStateException::class.java)
        }
    }

    /**
     * [dir] and all it holds, a link as the link and not what it points to — `File.deleteRecursively` follows a link to a
     * directory and would empty the server's skills through the project's.
     */
    private fun deleteLinksNotTargets(dir: File) {
        if (!dir.exists()) return
        Files.walk(dir.toPath()).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
    }

    private companion object {
        /** First runs at once, how many times the race is run, and the skills the server has. */
        const val RUNS = 6
        const val ROUNDS = 20
        const val SKILLS = 3
    }

    /**
     * What the sandboxes show of the server's directory: its skills, agents and commands and its seed files — never a link
     * there, whoever left it: a link would hand a project's sandbox whatever it points at.
     */
    @Test
    fun `the server's shared directories and seed files are what the server has, never a link`() {
        serverEnvironment = server
        File(serverConfig, "skills/gstack").mkdirs()
        File(serverConfig, "agents").mkdirs()
        File(serverConfig, "settings.json").writeText("{}")
        val elsewhere = File(tmp, "elsewhere").apply { mkdirs() }
        java.nio.file.Files
            .createSymbolicLink(File(serverConfig, "commands").toPath(), elsewhere.toPath())
        java.nio.file.Files
            .createSymbolicLink(File(serverConfig, "CLAUDE.md").toPath(), File(elsewhere, "x").apply { writeText("x") }.toPath())

        assertThat(environment().sharedDirs()).containsExactly(File(serverConfig, "skills").absoluteFile, File(serverConfig, "agents").absoluteFile)
        assertThat(environment().seedFiles()).containsExactly(File(serverConfig, "settings.json").absoluteFile)
    }

    private fun entry(
        key: String,
        value: String,
        orgId: UUID?,
        projectId: UUID?,
    ) = SettingsEntry(
        key,
        value,
        if (key == DeliverySettingKeys.ENGINE_AUTH) SettingsCategory.DELIVERY_SETTING else SettingsCategory.INTEGRATION_TOKEN,
        orgId = orgId,
        projectId = projectId,
    )
}
