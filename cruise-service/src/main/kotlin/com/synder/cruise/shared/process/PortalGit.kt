package com.synder.cruise.shared.process

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * How the portal runs git itself: never with anything a repository's configuration would make it run. Its own commands run
 * in repositories agent sessions work in, and a session can write their configuration (a hook in `.git/hooks` or
 * `core.hooksPath`, `core.fsmonitor`, a `filter.*.smudge`, an `include.path`); the portal's next checkout would run it
 * outside any sandbox, with the portal's GitHub token in its environment. So:
 * - every command gets [NO_HOOKS]: a command-line `-c` wins over every configuration file;
 * - git reads no system configuration and, of the global one (`$HOME/.gitconfig`, in a directory sessions write in), only
 *   the identity, copied as plain values into a file of the portal's own ([identityFile]); a repository's own identity and a
 *   command line's `-c user.*` still win over it;
 * - before each command, the repository's `--local` and `--worktree` configuration is cleared of every key that runs a
 *   program, reads another file or moves where git goes ([neutralize], [isDangerous]), each named in a warning, never its
 *   value. Credentials in a remote's address are stripped too: git takes them before any credential helper, so a stale
 *   token there rides every push (a dead one fails them all with "Invalid username or token");
 * - before that, the `.git` must be the directory's own ([repositoryProblem]): a session can rewrite a worktree's `.git`
 *   file to point at another project's repository, so the gitdir must be a clone's worktree entry that names this worktree
 *   back with that clone's `.git` as its `commondir`, and a `.git` that is a link is refused.
 *
 * An agent session's own git, on its own command line, is the session's business.
 */
object PortalGit {
    private val NOFOLLOW = LinkOption.NOFOLLOW_LINKS
    private const val GITDIR = "gitdir:"

    /** The most a `.git` file, a `gitdir` or a `commondir` holds: one path. */
    private const val MAX_LINK_FILE = 4096L

    /** Given before every portal git command's own arguments; `safe.bareRepository=explicit` keeps a bare-looking directory out. */
    val NO_HOOKS: List<String> =
        listOf("-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false", "-c", "safe.bareRepository=explicit")

    /** No system configuration, and as global configuration only the server's identity ([identityFile]), else `/dev/null`. */
    fun environment(): Map<String, String> = mapOf("GIT_CONFIG_NOSYSTEM" to "1", "GIT_CONFIG_GLOBAL" to (identity.get().value?.path ?: "/dev/null"))

    private fun serverGitConfig(): File = File(System.getenv("HOME")?.takeIf { it.isNotBlank() } ?: System.getProperty("user.home"), ".gitconfig")

    private val identity = AtomicReference(lazy { identityFile(serverGitConfig()) })

    /** For a test: reads the identity from [gitconfig] instead; null goes back to the server's. */
    internal fun useIdentityOf(gitconfig: File?) {
        identity.set(lazy { identityFile(gitconfig ?: serverGitConfig()) })
    }

    /**
     * A git configuration file of the portal's own holding only [gitconfig]'s `user.name` and `user.email`, read as plain values
     * (`--no-includes`) and written back by git itself; null when it has neither. Logged either way: the email is no secret.
     */
    internal fun identityFile(gitconfig: File): File? {
        val values =
            listOf("user.name", "user.email").mapNotNull { key ->
                run(File("/"), listOf("config", "--file", gitconfig.absolutePath, "--no-includes", "--get", key), bare = true)
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { key to it }
            }
        if (values.isEmpty()) {
            logger.info { "portal git: no user.name or user.email in ${gitconfig.absolutePath} — its commits have no default identity" }
            return null
        }
        val file = Files.createTempFile("cruise-portal-git-identity-", ".gitconfig").toFile().apply { deleteOnExit() }
        for ((key, value) in values) run(File("/"), listOf("config", "--file", file.absolutePath, key, value), bare = true)
        logger.info {
            "portal git: default identity ${values.joinToString(
                " ",
            ) { "${it.first}=${it.second}" }}, from ${gitconfig.absolutePath} (nothing else of it is read)"
        }
        return file
    }

    fun command(args: List<String>): List<String> = listOf("git") + NO_HOOKS + args

    fun builder(
        args: List<String>,
        dir: File,
    ): ProcessBuilder =
        ChildProcesses.builder(command(args)).directory(dir).also { builder ->
            builder.environment().putAll(environment())
        }

    /** Keys whose value git runs as a command, or a file whose configuration it reads, in any section or subsection. */
    private val DANGEROUS_KEYS =
        setOf(
            "core.fsmonitor",
            "core.hookspath",
            "core.sshcommand",
            "core.askpass",
            "core.editor",
            "core.pager",
            "core.gitproxy",
            "core.worktree",
            "core.alternaterefscommand",
            "sequence.editor",
            "diff.external",
            "gpg.program",
            "include.path",
            "uploadpack.packobjectshook",
        )

    /** `section.<subsection>.key` keys that run a command or name another file. */
    private val DANGEROUS_PATTERNS =
        listOf(
            Regex("""filter\..+\.(smudge|clean|process)"""),
            Regex("""diff\..+\.(textconv|command)"""),
            Regex("""merge\..+\.driver"""),
            Regex("""(mergetool|difftool)\..+\.(cmd|path)"""),
            Regex("""credential\..*"""),
            Regex("""gpg\..+\.program"""),
            Regex("""includeif\..+\.path"""),
            Regex("""uploadpack\..+"""),
            Regex("""receivepack\..+"""),
            Regex("""remote\..+\.(uploadpack|receivepack|vcs)"""),
            Regex("""protocol\.(.+\.)?allow"""),
            Regex("""pager\..+"""),
            Regex("""submodule\..+\.update"""),
            Regex("""trace2\..+"""),
            Regex("""sendemail\..+"""),
            Regex("""url\..+\.(insteadof|pushinsteadof)"""),
        )

    private val REMOTE_ADDRESS = Regex("""remote\..+\.(url|pushurl)""")

    /** An address with a user (and maybe a password) before its host: `scheme://userinfo@rest`. */
    private val WITH_CREDENTIALS = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*://)[^/@\s]+@(.+)$""")

    /** [address] without its user and password; null when it has none. */
    internal fun withoutCredentials(address: String): String? =
        WITH_CREDENTIALS.matchEntire(address.trim())?.let { it.groupValues[1] + it.groupValues[2] }

    /** [text] with every address's user and password hidden, for the log. */
    private fun masked(text: String): String = text.replace(Regex("""://[^/@\s]+@"""), "://***@")

    fun isDangerous(name: String): Boolean {
        val key = name.trim().lowercase()
        return key in DANGEROUS_KEYS || DANGEROUS_PATTERNS.any { it.matches(key) }
    }

    /**
     * Why git may not run in [dir]: the `.git` it would find (the directory's own or its nearest parent's) is a link, or a file
     * whose gitdir is not a clone's worktree entry naming this worktree back. Null for a `.git` directory, a worktree as git makes
     * one, or no `.git` at all (a clone into a new directory). Logged when refused.
     */
    fun repositoryProblem(dir: File): String? {
        val dotGit = generateSequence(dir.absoluteFile) { it.parentFile }.map { File(it, ".git").toPath() }.firstOrNull { Files.exists(it, NOFOLLOW) }
        val problem = dotGit?.let(::gitLinkProblem) ?: return null
        logger.warn { "Refused to run git in ${dir.absolutePath}: $problem" }
        return problem
    }

    private fun gitLinkProblem(dotGit: Path): String? {
        if (Files.isSymbolicLink(dotGit)) return "$dotGit is a link"
        if (Files.isDirectory(dotGit, NOFOLLOW)) return null
        if (!Files.isRegularFile(dotGit, NOFOLLOW) || Files.size(dotGit) > MAX_LINK_FILE) return "$dotGit is no repository"
        val named =
            Files
                .readAllLines(dotGit)
                .firstOrNull()
                ?.takeIf { it.startsWith(GITDIR) }
                ?.removePrefix(GITDIR)
                ?.trim()
        if (named.isNullOrEmpty()) return "$dotGit names no gitdir"
        val gitdir = dotGit.parent.resolve(named).normalize()
        val main = gitdir.parent?.takeIf { it.fileName?.toString() == "worktrees" }?.parent
        if (main == null || main.fileName?.toString() != ".git" || !Files.isDirectory(main, NOFOLLOW)) {
            return "$dotGit names $gitdir, which is no worktree of a clone"
        }
        val back = readLink(gitdir.resolve("gitdir"))?.let { gitdir.resolve(it).normalize() }
        if (back == null || !samePath(back, dotGit)) return "$dotGit names $gitdir, the worktree entry of ${back ?: "nothing"}, not of this worktree"
        val common = readLink(gitdir.resolve("commondir"))?.let { gitdir.resolve(it).normalize() }
        if (common == null || !samePath(common, main)) return "$dotGit names $gitdir, whose common directory is ${common ?: "missing"}, not $main"
        return null
    }

    /** The first line of a small regular file (a gitdir's `gitdir` or `commondir`) reached through no link; null otherwise. */
    private fun readLink(file: Path): String? =
        file
            .takeIf { Files.isRegularFile(it, NOFOLLOW) && Files.size(it) <= MAX_LINK_FILE }
            ?.let { Files.readAllLines(it).firstOrNull()?.trim() }
            ?.takeIf { it.isNotEmpty() }

    /** Whether [a] and [b] are one path, by their real paths where both exist, so a base reached through a link still matches. */
    private fun samePath(
        a: Path,
        b: Path,
    ): Boolean = runCatching { a.toRealPath() == b.toRealPath() }.getOrElse { a.toAbsolutePath().normalize() == b.toAbsolutePath().normalize() }

    /** [repositoryProblem] as a refusal ([PortalGitRefused]), before anything of the repository is read or run. */
    fun requireOwnRepository(dir: File) {
        repositoryProblem(dir)?.let { throw PortalGitRefused("git was not run in ${dir.absolutePath}: $it") }
    }

    /**
     * Clears every [isDangerous] key, and the credentials in remote addresses, from the `--local` and `--worktree` configuration
     * of [dir]'s repository (included files go with the `include` keys); answers the keys changed. Throws [PortalGitRefused] for
     * a repository that is not the directory's own. Does nothing outside a repository or when the configuration cannot be read.
     */
    fun neutralize(dir: File): List<String> {
        if (!dir.isDirectory) return emptyList()
        requireOwnRepository(dir)
        val listed = run(dir, listOf("config", "--list", "--no-includes", "--name-only", "--show-scope")) ?: return emptyList()
        val found =
            listed
                .lines()
                .mapNotNull { line ->
                    val scope = line.substringBefore('\t', "")
                    val key = line.substringAfter('\t', "")
                    (scope to key).takeIf { (scope == "local" || scope == "worktree") && key.isNotEmpty() && isDangerous(key) }
                }.distinct()
        for ((scope, key) in found) {
            logger.warn {
                "git configuration of ${dir.absolutePath}: removed ${masked(key)} ($scope) — it would make the portal's git run a " +
                    "program, read another file or go elsewhere"
            }
            run(dir, listOf("config", "--$scope", "--unset-all", key))
        }
        val addresses =
            listed
                .lines()
                .mapNotNull { line ->
                    val scope = line.substringBefore('\t', "")
                    val key = line.substringAfter('\t', "")
                    (scope to key).takeIf { (scope == "local" || scope == "worktree") && REMOTE_ADDRESS.matches(key.lowercase()) }
                }.distinct()
                .filter { (scope, key) -> stripCredentials(dir, scope, key) }
        return found.map { masked(it.second) } + addresses.map { it.second }
    }

    /** Rewrites each value of [key] in [scope] without its user and password; whether any held one. Logs the key, never an address. */
    private fun stripCredentials(
        dir: File,
        scope: String,
        key: String,
    ): Boolean {
        val values = run(dir, listOf("config", "--$scope", "--get-all", key))?.lines()?.filter { it.isNotBlank() } ?: return false
        if (values.none { withoutCredentials(it) != null }) return false
        logger.warn {
            "git configuration of ${dir.absolutePath}: removed the credentials from $key ($scope) — git would push with them, " +
                "not with the token the portal hands it"
        }
        run(dir, listOf("config", "--$scope", "--unset-all", key))
        for (value in values) run(dir, listOf("config", "--$scope", "--add", key, withoutCredentials(value) ?: value))
        return true
    }

    /** One bounded `git` [args] in [dir]: its output on success, else null. [bare]: no configuration at all, for the identity's own reads and writes. */
    private fun run(
        dir: File,
        args: List<String>,
        bare: Boolean = false,
    ): String? =
        try {
            val builder =
                if (bare) {
                    ChildProcesses.builder(command(args)).directory(dir).also {
                        it.environment().putAll(mapOf("GIT_CONFIG_NOSYSTEM" to "1", "GIT_CONFIG_GLOBAL" to "/dev/null"))
                    }
                } else {
                    builder(args, dir)
                }
            val process = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start()
            process.outputStream.close()
            val output = StringBuilder()
            val reader = Thread { runCatching { process.inputStream.bufferedReader().forEachLine { output.appendLine(it) } } }.apply { start() }
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                ProcessTree.kill(process)
                null
            } else {
                reader.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS))
                output.toString().takeIf { process.exitValue() == 0 }
            }
        } catch (e: Exception) {
            logger.warn { "git ${args.firstOrNull()} in ${dir.absolutePath} could not run: ${e.message}" }
            null
        }

    private const val TIMEOUT_SECONDS = 30L
}
