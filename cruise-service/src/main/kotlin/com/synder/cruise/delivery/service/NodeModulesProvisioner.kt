package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.shared.process.ChildProcesses
import java.io.File
import java.security.MessageDigest
import java.time.Duration
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Keeps every front end's `node_modules` installed IN THE MAIN CLONE, so a session's worktree can be hardlink-warmed
 * from it ([SessionWorkspaceManager.warmNodeModules]) instead of installing from scratch. Without it, a repository
 * whose front end nobody installed by hand (accounting's `frontend/`) left the agent with no `eslint`/`tsc`, and a
 * session that ran `npm ci` in a 2.5 GB container could be OOM-killed part-way, leaving a tree with no `.bin` that
 * looks installed to anything checking only for the directory.
 *
 * Runs where minutes are affordable (repository init, scheduled refresh), never on a phase start. Idempotent and cheap:
 * an install happens only when the tree is unusable or the lockfile changed since the stamp this writes.
 *
 * `npm ci` runs the repository's own lifecycle scripts, the tenant's code. While the session sandbox is on it runs in
 * the project's sandbox like its sessions, with the project's home and no credential at all ([AgentRuns]); where the
 * sandbox cannot run, nothing is installed. With the sandbox off it runs unconfined, since some front ends build in
 * their postinstall. The clone's files it reads and writes (lockfile, stamp, package directories) are taken with no
 * link followed ([AgentFiles]): sessions write in the clone.
 */
@Component
class NodeModulesProvisioner(
    /** The project's runs: the sandbox an install goes into while it is on. */
    private val runs: AgentRuns = AgentRuns.UNCONFINED,
) {
    internal var npmCommand: String = "npm"

    internal var installTimeout: Duration = Duration.ofMinutes(INSTALL_TIMEOUT_MINUTES)

    /**
     * Installs what is missing under [repoRoot]; returns one line per package directory it acted on. Never throws: a
     * failing install must not break a clone or a refresh.
     *
     * Holds the clone's node_modules lock ([RepoLocks.withNodeModulesLock]), not the clone's own, so a worktree warmed
     * from this tree waits for the install (or goes without) rather than copy a half-rewritten one, and a phase start's
     * git work never waits for npm.
     */
    fun ensureInstalled(repoRoot: File): List<String> {
        if (!repoRoot.isDirectory) return emptyList()
        return RepoLocks.withNodeModulesLock(repoRoot) { installMissing(repoRoot) }
    }

    private fun installMissing(repoRoot: File): List<String> {
        val notes = mutableListOf<String>()
        for (pkgDir in packageDirs(repoRoot)) {
            val why = reasonToInstall(pkgDir) ?: continue
            val where = pkgDir.relativeToOrSelf(repoRoot).path.ifEmpty { "." }
            val installed = runInstall(pkgDir)
            notes +=
                if (installed) {
                    "${repoRoot.name}/$where: npm dependencies installed ($why)"
                } else {
                    "${repoRoot.name}/$where: npm install FAILED ($why) — lint/type checks will be unavailable there"
                }
        }
        return notes
    }

    /** Every directory holding a `package.json`, root first; depth-limited and `node_modules`-blind (a dependency tree holds thousands). */
    fun packageDirs(repoRoot: File): List<File> {
        val found = mutableListOf<File>()

        fun walk(
            dir: File,
            depth: Int,
        ) {
            if (AgentFiles.isFile(File(dir, "package.json"), repoRoot)) found += dir
            if (depth >= MAX_PACKAGE_DEPTH) return
            // No link is followed: a directory a session linked elsewhere is no package of the clone's.
            AgentFiles
                .list(dir, repoRoot)
                .filter { AgentFiles.isDirectory(it) && it.name != "node_modules" && !it.name.startsWith(".") }
                .forEach { walk(it, depth + 1) }
        }
        walk(repoRoot, 0)
        return found
    }

    /** Usable only when `.bin` exists (where `eslint` and `tsc` come from); an interrupted install leaves it absent. */
    fun isUsable(pkgDir: File): Boolean = File(pkgDir, "node_modules/.bin").isDirectory

    private fun reasonToInstall(pkgDir: File): String? =
        when {
            !isUsable(pkgDir) ->
                if (File(pkgDir, "node_modules").exists()) "incomplete node_modules — no .bin" else "no node_modules"
            stampOf(pkgDir) != lockFingerprint(pkgDir) -> "lockfile changed"
            else -> null
        }

    /** `npm ci` with a lockfile, else (or when ci refuses a lockfile out of step with package.json) `npm install`: a working tree beats a pristine one. */
    private fun runInstall(pkgDir: File): Boolean {
        val hasLock = AgentFiles.isFile(File(pkgDir, "package-lock.json"), pkgDir)
        val ok =
            (hasLock && npm(pkgDir, "ci")) ||
                npm(pkgDir, "install", "--no-audit", "--no-fund")
        // A package with nothing to install has no node_modules for the stamp: no stamp, rather than an exception.
        if (ok && AgentFiles.isDirectory(File(pkgDir, "node_modules"))) {
            runCatching { AgentFiles.writeText(File(pkgDir, STAMP_PATH), pkgDir, lockFingerprint(pkgDir)) }
                .onFailure { logger.warn { "Could not stamp the install in $pkgDir: ${it.message}" } }
        }
        return ok
    }

    private fun npm(
        pkgDir: File,
        vararg args: String,
    ): Boolean {
        val what = "npm ${args.joinToString(" ")} in $pkgDir"
        return try {
            val run =
                if (runs.sandboxed()) {
                    sandboxedNpm(
                        pkgDir,
                        args.toList(),
                    )
                } else {
                    runBounded(listOf(npmCommand) + args, pkgDir, installTimeout, closeInput = true)
                }
            when {
                run.timedOut -> {
                    logger.warn { "$what timed out after ${installTimeout.readable()} and was stopped, with every process it started" }
                    false
                }
                run.exitCode != 0 -> {
                    logger.warn { "$what failed: ${run.output.takeLast(500)}" }
                    false
                }
                else -> {
                    logger.info { "$what succeeded" }
                    true
                }
            }
        } catch (e: Exception) {
            logger.warn { "$what could not run: ${e.message}" }
            false
        }
    }

    /**
     * One npm run in the project's sandbox ([AgentRuns.open]): the environment a session starts from with the project's
     * home and caches, no GitHub token, no sign-in, and the run's directory deleted after. Throws [LocalSessionRefused]
     * while the sandbox is on and cannot run here: nothing is installed outside it.
     */
    private fun sandboxedNpm(
        pkgDir: File,
        args: List<String>,
    ): BoundedRun {
        val environment = ChildProcesses.builder(listOf(npmCommand)).environment()
        val run = runs.open(environment)
        try {
            val command = run.command(listOf(npmCommand) + args, environment, pkgDir)
            return runBounded(command, pkgDir, installTimeout, environment = environment, closeInput = true)
        } finally {
            run.close()
        }
    }

    private fun stampOf(pkgDir: File): String? = AgentFiles.readText(File(pkgDir, STAMP_PATH), pkgDir)?.trim()

    /** Digest of the lockfile (or package.json without one). */
    private fun lockFingerprint(pkgDir: File): String {
        val source =
            listOf("package-lock.json", "npm-shrinkwrap.json", "package.json")
                .map { File(pkgDir, it) }
                .firstOrNull { AgentFiles.isFile(it, pkgDir) } ?: return "none"
        val bytes = AgentFiles.readBytes(source, pkgDir, MAX_LOCKFILE_BYTES) ?: return "unreadable"
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** Root plus two levels: covers `frontend/`, `backend/`, `apps/web/`, never a dependency tree. */
        private const val MAX_PACKAGE_DEPTH = 2

        private const val STAMP_PATH = "node_modules/.cruise-install-stamp"

        /** A cold install of a large front end takes minutes; past this is a hang. */
        private const val INSTALL_TIMEOUT_MINUTES = 20L

        /** A lockfile larger than this is no front end's; its digest is not taken. */
        private const val MAX_LOCKFILE_BYTES = 128L * 1024 * 1024
    }
}

internal fun DeliverySettingsResolver.npmProvisionEnabled(): Boolean = getBoolean(DeliverySettingKeys.NPM_PROVISION_ENABLED, true)
