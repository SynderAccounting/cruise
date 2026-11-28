package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.tenancy.TenantSource
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * What every `claude` process the portal starts gets from its project: the project's Claude credential
 * ([ClaudeCredentials]) as `CLAUDE_CODE_OAUTH_TOKEN` (subscription) or `ANTHROPIC_API_KEY` (API-key method), and its own
 * `CLAUDE_CONFIG_DIR`. Every launcher calls [apply] on the environment it is about to start, on the thread of the
 * project it runs for.
 *
 * **Exactly one credential.** Both variables are removed first, whatever was inherited, and only the method's own is
 * put back: the CLI prefers the API key when it finds both, so a run with both would bill the key while the project's
 * pages said subscription.
 *
 * **The root project keeps what it inherits.** The project with an empty storage key keeps the server's
 * `CLAUDE_CONFIG_DIR` (`.claude-cli` under the repositories' base on a server, else the CLI default), so its Chats
 * resume there and its `settings.json` keeps `includeCoAuthoredBy: false`.
 *
 * **Every other project gets `{project root}/.claude-cli`**, made on first use. The server's `settings.json` and
 * `CLAUDE.md` are copied in once and never edited afterwards. `skills/`, `agents/` and `commands/` are linked, not
 * copied (gstack's skills alone are over a gigabyte), each once and never over the project's own. No other server
 * state comes along (plugins, projects, history, sessions). Two first runs at once each find every copy and link whole
 * ([placeOnce]).
 *
 * The session sandbox mounts the project's directory alone, plus the links' targets ([sharedDirs]) read-only at their
 * own paths; no other link of the project's is followed into a mount. Whatever deletes a project's directory must
 * delete the links themselves: `File.deleteRecursively` follows a link to a directory and would empty the server's
 * own skills.
 */
@Component
class ClaudeProcessEnvironment(
    private val tenants: TenantSource,
    private val credentials: ClaudeCredentials,
    private val settings: DeliverySettingsResolver,
    /** The server's own Claude config directory, which a project's directory starts from. */
    private val serverConfigDir: () -> File,
) {
    @Autowired
    constructor(
        tenants: TenantSource,
        credentials: ClaudeCredentials,
        settings: DeliverySettingsResolver,
        /** `cruise.claude.server-config-dir`; unset on a server, which reads its environment. */
        @Value("\${cruise.claude.server-config-dir:}") configuredServerConfigDir: String,
    ) : this(tenants, credentials, settings, serverConfigDirFrom(configuredServerConfigDir))

    /**
     * Puts the open project's single credential and config directory into [environment]. Throws [IllegalStateException]
     * with no project open or when the project lacks the credential its method needs.
     */
    fun apply(environment: MutableMap<String, String>) {
        val tenant =
            tenants.current()?.takeUnless { it.isPlatform }?.takeIf { it.projectId != null }
                ?: throw IllegalStateException("No project is open: a Claude run belongs to a project")
        val method = credentials.methodFor(tenant)
        val credential = credentials.of(tenant, method) ?: throw IllegalStateException(ClaudeCredentials.requiredFor(method))
        environment.remove(TOKEN)
        environment.remove(API_KEY)
        environment[credential.variable] = credential.secret
        if (tenant.storageKey.isNotEmpty()) environment[CONFIG_DIR] = projectConfigDir().path
    }

    /** The server's `skills/`, `agents/`, `commands/` a project's sandbox shows read-only, for its links to lead somewhere. */
    fun sharedDirs(): List<File> = sharedOf(LINKED) { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }

    /**
     * The server's seed files (`settings.json`, `CLAUDE.md`), shown read-only to the root project's sandbox so a session
     * cannot rewrite what the next project starts with.
     */
    fun seedFiles(): List<File> = sharedOf(listOf(SETTINGS_FILE, INSTRUCTIONS_FILE)) { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }

    /** Of the server's config directory's [names], those of the wanted [kind] really inside it; a link is refused and logged. */
    private fun sharedOf(
        names: List<String>,
        kind: (Path) -> Boolean,
    ): List<File> {
        val server = serverConfigDir().absoluteFile
        val real = runCatching { server.toPath().toRealPath() }.getOrNull() ?: return emptyList()
        return names.mapNotNull { name ->
            val path = server.toPath().resolve(name)
            when {
                Files.isSymbolicLink(path) -> {
                    logger.warn { "Not shared with the session sandboxes: $path is a link" }
                    null
                }
                !kind(path) -> null
                runCatching { path.toRealPath().startsWith(real) }.getOrDefault(false) -> path.toFile()
                else -> {
                    logger.warn { "Not shared with the session sandboxes: $path is outside $server" }
                    null
                }
            }
        }
    }

    private fun projectConfigDir(): File {
        val root = File(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
        val dir = File(root, DIR_NAME)
        try {
            // Never through a link a session left in the project's directory ([AgentFiles]): every copy and link lands in it.
            AgentFiles.ensureDir(dir, root)
        } catch (e: IOException) {
            throw IllegalStateException("Could not create the project's Claude config directory $dir: ${e.message}", e)
        }
        val server = serverConfigDir().toPath()
        copyOnce(server.resolve(SETTINGS_FILE), dir.toPath().resolve(SETTINGS_FILE))
        // The rest only helps a run: failing to place it starts the run without it; the next run tries again.
        try {
            copyOnce(server.resolve(INSTRUCTIONS_FILE), dir.toPath().resolve(INSTRUCTIONS_FILE))
        } catch (e: Exception) {
            logger.warn { "Could not copy ${server.resolve(INSTRUCTIONS_FILE)} into $dir: ${e.message}" }
        }
        for (name in LINKED) {
            try {
                linkOnce(server.resolve(name), dir.toPath().resolve(name))
            } catch (e: Exception) {
                logger.warn { "Could not link ${server.resolve(name)} into $dir: ${e.message}" }
            }
        }
        return dir
    }

    private fun copyOnce(
        source: Path,
        target: Path,
    ) {
        // The server's own file, never a link: its directory is the root project's sessions' too.
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) return
        if (placeOnce(target) { temp -> Files.copy(source, temp) }) {
            logger.info { "Copied $source into ${target.parent}, a project's Claude config directory" }
        }
    }

    /** [target] made a link to the server directory [source], unless [target] exists; nothing when the server has none. */
    private fun linkOnce(
        source: Path,
        target: Path,
    ) {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) return
        if (placeOnce(target) { temp -> Files.createSymbolicLink(temp, source.toAbsolutePath()) }) {
            logger.info { "Linked $source into ${target.parent}, a project's Claude config directory" }
        }
    }

    /** Moves what [make] writes at a temporary name into place as [target] in one step, so no run finds half a copy. True if placed. */
    private fun placeOnce(
        target: Path,
        make: (Path) -> Unit,
    ): Boolean {
        val temp = target.resolveSibling(".${target.fileName}.${UUID.randomUUID()}.tmp")
        try {
            make(temp)
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return false
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE)
            return true
        } catch (e: IOException) {
            // Another first run placed it a moment ago.
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return false
            throw e
        } finally {
            try {
                Files.deleteIfExists(temp)
            } catch (e: IOException) {
                logger.warn { "Could not delete $temp, a temporary copy: ${e.message}" }
            }
        }
    }

    companion object {
        const val TOKEN = "CLAUDE_CODE_OAUTH_TOKEN"

        const val API_KEY = "ANTHROPIC_API_KEY"
        const val CONFIG_DIR = "CLAUDE_CONFIG_DIR"

        const val DIR_NAME = ".claude-cli"
        private const val SETTINGS_FILE = "settings.json"
        private const val INSTRUCTIONS_FILE = "CLAUDE.md"

        private val LINKED = listOf("skills", "agents", "commands")

        /** The server's own config directory: `CLAUDE_CONFIG_DIR`, else `$HOME/.claude`. */
        internal fun serverConfigDirOf(environment: Map<String, String>): File {
            environment[CONFIG_DIR]?.takeIf { it.isNotBlank() }?.let { return File(it) }
            return File(environment["HOME"]?.takeIf { it.isNotBlank() } ?: System.getProperty("user.home"), ".claude")
        }

        private fun serverConfigDirFrom(configured: String): () -> File =
            if (configured.isNotBlank()) {
                { File(configured) }
            } else {
                { serverConfigDirOf(System.getenv()) }
            }
    }
}
