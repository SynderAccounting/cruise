package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.RepoNames
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.shared.files.AgentFileRefused
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Duration
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Owns per-session git worktrees. Every agent session runs in a disposable worktree under
 * {repos-base-path}/.worktrees/{groupDir}/{repo} — grouped by branch so all repos of one task/fix
 * are SIBLINGS (prompts tell the agent to read "the other repo (sibling directory)"). The main
 * clone {repos-base-path}/{repo} is never used by sessions; worktrees share its .git (objects,
 * branches, local commits), so cross-phase state in local commits survives worktree churn.
 */
@Component
class SessionWorkspaceManager(
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val gitExecutor: GitExecutor,
    private val credentialResolver: CredentialResolver,
    private val nodeModulesProvisioner: NodeModulesProvisioner,
) {
    private val reposBasePath: String
        get() = deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")

    /**
     * Every edit of an exclude file, under one lock: phase starts are prepared side by side and a bug fix starts beside
     * them, and a removal rewrites the file — unguarded, it could drop the line another start had just appended.
     */
    private val excludeEdits = Any()

    /**
     * The dir (relative to repos-base-path) a session for [repo]/[groupDir] runs in. [repo] is a repository's name
     * ([RepoNames]): anything else is refused before it is part of a path.
     */
    fun workingDirFor(
        repo: String,
        groupDir: String,
    ): String {
        require(RepoNames.isName(repo)) { RepoNames.refusal(repo) }
        return "$WORKTREES_DIR/$groupDir/$repo"
    }

    /**
     * Where [repo]/[groupDir]'s on-disk session work lives right now: the worktree when it exists, else
     * the main clone (the worktree was already released — callers then fall through to their
     * remote/GitHub paths naturally).
     */
    fun sessionDir(
        repo: String,
        groupDir: String,
    ): File = sessionDirOrNull(repo, groupDir) ?: mainCloneOf(repo)

    /** [repo]'s main clone: the checkout every worktree of it shares its `.git` with, and the one its lock is named by. */
    fun mainCloneOf(repo: String): File = RepoNames.directory(reposBasePath, repo)

    /**
     * [repo]/[groupDir]'s session work on disk and nothing else: its worktree, null once that is gone. Unlike [sessionDir],
     * never the main clone: it sits on the base branch, and a file of the same name in it is somebody else's, merged long ago.
     */
    fun sessionDirOrNull(
        repo: String,
        groupDir: String,
    ): File? = File(reposBasePath, workingDirFor(repo, groupDir)).takeIf { it.exists() }

    /** What [catchUpWithOrigin] did with a branch's worktree. */
    enum class CatchUp { NO_WORKTREE, UP_TO_DATE, FAST_FORWARDED, DIVERGED }

    /**
     * Brings [repo]'s worktree of [branch] up to origin after the portal changed the branch through the API — a fetch into
     * the main clone, then the fast-forward a reused worktree gets before a session — under the clone's lock. A worktree
     * with commits origin lacks is left as it is: [CatchUp.DIVERGED]. With the worktree gone there is none to bring:
     * [CatchUp.NO_WORKTREE].
     */
    fun catchUpWithOrigin(
        repo: String,
        branch: String,
    ): CatchUp {
        val worktree = sessionDirOrNull(repo, branch) ?: return CatchUp.NO_WORKTREE
        val mainClone = mainCloneOf(repo)
        return RepoLocks.withLock(mainClone) {
            fetch(mainClone, repo)
            fastForwardToOrigin(worktree, branch)
        }
    }

    /**
     * Ensures the worktree exists and is checked out per [spec]; returns the session workingDir
     * relative to repos-base-path. Reuses an existing healthy worktree (Retry & continue keeps
     * on-disk work); recovers a broken one. Throws [IllegalStateException] if the main clone is
     * missing or git fails.
     *
     * Its git work runs under the main clone's lock ([RepoLocks]): phase starts are prepared side by side, and two of them on
     * the same repository — or one and the scheduled refresh — must not fetch into it or add worktrees to it at the same
     * moment. A fresh worktree's node_modules warm-up runs after it, under the clone's node_modules lock, which it waits
     * for at most [warmUpWait] while an npm install holds it.
     */
    fun prepare(
        repo: String,
        groupDir: String,
        spec: WorkspaceSpec,
    ): String {
        val mainClone = mainCloneOf(repo)
        if (!File(mainClone, ".git").exists()) {
            throw IllegalStateException("Repository $repo is not initialized at $mainClone — cannot prepare a worktree")
        }
        val prepared = RepoLocks.withLock(mainClone) { prepareLocked(mainClone, repo, groupDir, spec) }
        if (prepared.created) {
            // Outside the clone's lock: hardlinking is no git work, and waiting out an npm install in the clone must not
            // hold every other start of this repository as well.
            warmNodeModules(mainClone, repo, prepared.rel)
            logger.info { "workspace: prepared ${prepared.rel} (${spec::class.simpleName})" }
        }
        return prepared.rel
    }

    /** A worktree [prepareLocked] left at [rel]: [created] when it is a new one, to be warmed, rather than one reused. */
    private class Prepared(
        val rel: String,
        val created: Boolean,
    )

    private fun prepareLocked(
        mainClone: File,
        repo: String,
        groupDir: String,
        spec: WorkspaceSpec,
    ): Prepared {
        fetch(mainClone, repo)
        val rel = workingDirFor(repo, groupDir)
        val path = File(reposBasePath, rel)

        if (path.exists()) {
            if (File(path, ".git").exists() && !spec.isFresh()) {
                seedAgentsFile(mainClone, path)
                if (spec is WorkspaceSpec.Branch) fastForwardToOrigin(path, spec.branch)
                return Prepared(rel, created = false) // healthy — reuse (Retry & continue)
            }
            // Broken leftover (crash between add and use), or a fresh checkout that must not
            // inherit the discarded attempt's working tree: unregister + delete, then recreate.
            gitExecutor.run(mainClone, listOf("worktree", "remove", "--force", path.absolutePath))
            gitExecutor.run(mainClone, listOf("worktree", "prune"))
            AgentFiles.deleteTree(path, File(reposBasePath))
        }
        AgentFiles.ensureDir(path.parentFile, File(reposBasePath))

        var result = worktreeAdd(mainClone, path, spec)
        if (!result.ok) {
            // One retry after pruning stale registrations (a crashed worktree can still hold the branch).
            gitExecutor.run(mainClone, listOf("worktree", "prune"))
            result = worktreeAdd(mainClone, path, spec)
            if (!result.ok) throw IllegalStateException("git worktree add failed for $repo/$groupDir: ${result.output}")
        }
        seedAgentsFile(mainClone, path)
        // An existing local branch checked out as it was left: origin may have moved past it since.
        if (spec is WorkspaceSpec.Branch && !spec.fresh) fastForwardToOrigin(path, spec.branch)
        return Prepared(rel, created = true)
    }

    /**
     * How long a fresh worktree's warm-up waits for an npm install under way in the main clone:
     * `delivery.node-modules-warmup-wait-seconds`, 120 when unset or negative; 0 means it never waits.
     */
    internal fun warmUpWait(): Duration =
        Duration.ofSeconds(
            deliverySettingsResolver
                .getLong(DeliverySettingKeys.NODE_MODULES_WARMUP_WAIT_SECONDS, DEFAULT_WARM_UP_WAIT_SECONDS)
                .takeIf { it >= 0 } ?: DEFAULT_WARM_UP_WAIT_SECONDS,
        )

    /**
     * Brings a branch's worktree up to origin when origin is strictly ahead — the work an external agent pushed while this
     * copy sat still, before a local phase builds on it. Only ever a fast-forward: a copy with commits origin lacks (a
     * local phase's unpushed documents) is left as it is and said so, because merging the two is not something to guess.
     */
    private fun fastForwardToOrigin(
        worktree: File,
        branch: String,
    ): CatchUp {
        val remote = "origin/$branch"
        if (!gitExecutor.run(worktree, listOf("rev-parse", "--verify", "--quiet", remote)).ok) return CatchUp.UP_TO_DATE
        val behind = gitExecutor.run(worktree, listOf("rev-list", "--count", "HEAD..$remote"))
        if (!behind.ok || behind.output.trim() == "0") return CatchUp.UP_TO_DATE
        val ahead = gitExecutor.run(worktree, listOf("rev-list", "--count", "$remote..HEAD"))
        if (!ahead.ok || ahead.output.trim() != "0") {
            logger.warn { "workspace: $branch and $remote have both moved on — left as it is" }
            return CatchUp.DIVERGED
        }
        val ff = gitExecutor.run(worktree, listOf("merge", "--ff-only", remote))
        return if (ff.ok) {
            logger.info { "workspace: fast-forwarded $branch to $remote" }
            CatchUp.FAST_FORWARDED
        } else {
            logger.warn { "workspace: could not fast-forward $branch to $remote: ${ff.output.take(200)}" }
            CatchUp.DIVERGED
        }
    }

    /**
     * Hardlink-farms EVERY front end's node_modules from the main clone into a FRESH worktree — the
     * repository root and each nested package directory alike. It used to warm only the root, which
     * is why a repository whose front end lives in a subdirectory (accounting/frontend) reached the
     * agent with no eslint or tsc, while a root-level one (core) worked.
     *
     * Under the clone's node_modules lock, which an npm install in the clone holds throughout — `npm ci` deletes the tree
     * before it writes it again. While one runs this waits [warmUpWait] at most, then goes without and says so: the agent
     * then installs its own, which is slower than a warm-up but beats holding the start, its task and its session slot
     * for the rest of the install.
     */
    private fun warmNodeModules(
        mainClone: File,
        repo: String,
        rel: String,
    ) {
        val worktree = File(reposBasePath, rel)
        val wait = warmUpWait()
        val warmed =
            RepoLocks.tryWithNodeModulesLock(mainClone, wait) {
                for (pkgDir in nodeModulesProvisioner.packageDirs(mainClone)) {
                    warmOneNodeModules(pkgDir, File(worktree, pkgDir.relativeToOrSelf(mainClone).path))
                }
            }
        if (!warmed) {
            logger.warn {
                "workspace: node_modules warm-up skipped for $rel — npm was still installing in the $repo clone after " +
                    "${wait.readable()}; the agent installs its own dependencies"
            }
        }
    }

    /**
     * One directory's worth (seconds, near-zero disk). Without it the agent finds no node_modules and
     * runs `npm ci` — minutes of silence and a memory spike inside the container. Hardlinks are safe
     * with npm's unlink-and-rewrite update strategy; a version-skewed lockfile just makes the agent run
     * a fast incremental install. Best-effort: on any failure the partial dir is removed so the agent
     * sees a clean "no deps" signal instead of a half-linked tree.
     */
    private fun warmOneNodeModules(
        srcPkgDir: File,
        dstPkgDir: File,
    ) {
        val src = File(srcPkgDir, "node_modules")
        val dst = File(dstPkgDir, "node_modules")
        // A source without .bin is an interrupted install: copying it would hand the agent the very
        // "installed but nothing runnable" tree this is meant to prevent.
        if (!nodeModulesProvisioner.isUsable(srcPkgDir) || dst.exists() || !dstPkgDir.isDirectory) return
        try {
            var links = 0
            Files.walkFileTree(
                src.toPath(),
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(
                        dir: Path,
                        attrs: BasicFileAttributes,
                    ): FileVisitResult {
                        Files.createDirectories(dst.toPath().resolve(src.toPath().relativize(dir)))
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(
                        file: Path,
                        attrs: BasicFileAttributes,
                    ): FileVisitResult {
                        val target = dst.toPath().resolve(src.toPath().relativize(file))
                        if (attrs.isSymbolicLink) {
                            Files.createSymbolicLink(target, Files.readSymbolicLink(file))
                        } else {
                            Files.createLink(target, file)
                            links++
                        }
                        return FileVisitResult.CONTINUE
                    }
                },
            )
            logger.info { "workspace: warmed ${dstPkgDir.name}/node_modules ($links hardlinks)" }
        } catch (e: Exception) {
            logger.warn { "workspace: node_modules warm-up failed for $dstPkgDir: ${e.message}" }
            AgentFiles.deleteTree(dst, dstPkgDir)
        }
    }

    /** Removes one repo's worktree of a group. Safe on missing dirs. */
    fun release(
        repo: String,
        groupDir: String,
    ) {
        val mainClone = mainCloneOf(repo)
        val path = File(reposBasePath, "$WORKTREES_DIR/$groupDir/$repo") // [repo] is a name: mainCloneOf refused anything else
        if (File(mainClone, ".git").exists()) {
            gitExecutor.run(mainClone, listOf("worktree", "remove", "--force", path.absolutePath))
            gitExecutor.run(mainClone, listOf("worktree", "prune"))
        }
        // Never through a link a session left on the way: a worktree, or a group of them, deleted as what it is.
        val root = File(reposBasePath)
        AgentFiles.deleteTree(path, root)
        path.parentFile?.takeIf { AgentFiles.isDirectory(it) && AgentFiles.list(it, root).isEmpty() }?.delete()
        logger.info { "workspace: released $WORKTREES_DIR/$groupDir/$repo" }
    }

    /** Removes every repo worktree of a branch group. */
    fun releaseGroup(groupDir: String) {
        val root = File(reposBasePath)
        val group = File(reposBasePath, "$WORKTREES_DIR/$groupDir")
        AgentFiles.list(group, root).filter(AgentFiles::isDirectory).forEach { release(it.name, groupDir) }
        AgentFiles.deleteTree(group, root)
    }

    private fun WorkspaceSpec.isFresh(): Boolean = this is WorkspaceSpec.Branch && fresh

    private fun worktreeAdd(
        mainClone: File,
        path: File,
        spec: WorkspaceSpec,
    ) = when (spec) {
        is WorkspaceSpec.Branch -> {
            if (spec.fresh) discardBranch(mainClone, spec.branch)
            if (branchExists(mainClone, spec.branch)) {
                gitExecutor.run(mainClone, listOf("worktree", "add", path.absolutePath, spec.branch))
            } else {
                gitExecutor.run(mainClone, listOf("worktree", "add", "-b", spec.branch, path.absolutePath, startPoint(mainClone, spec)))
            }
        }
        is WorkspaceSpec.DetachedAt -> {
            // Prefer the freshly-fetched remote tip: the local branch may be stale (e.g. the task's
            // worktree pushed commits that never landed back in the main clone's local ref).
            val originRef = "origin/${spec.ref}"
            val ref =
                if (gitExecutor.run(mainClone, listOf("rev-parse", "--verify", "--quiet", originRef)).ok) originRef else spec.ref
            gitExecutor.run(mainClone, listOf("worktree", "add", "--detach", path.absolutePath, ref))
        }
    }

    private fun branchExists(
        mainClone: File,
        branch: String,
    ): Boolean = gitExecutor.run(mainClone, listOf("rev-parse", "--verify", "--quiet", "refs/heads/$branch")).ok

    /**
     * Drops every local trace of [branch] so the next cut starts at the base. The worktree that
     * held the branch is already gone by the time this runs (see [prepare]), so `branch -D` is not
     * refused. The remote-tracking ref goes too: prepare() fetches BEFORE branching, so whenever
     * GitHub still has the branch (a failed remote delete is only a warning), origin/[branch] has
     * just been re-created — and [startPoint] would resurrect the discarded attempt from it.
     */
    private fun discardBranch(
        mainClone: File,
        branch: String,
    ) {
        gitExecutor.run(mainClone, listOf("branch", "-D", branch))
        gitExecutor.run(mainClone, listOf("update-ref", "-d", "refs/remotes/origin/$branch"))
    }

    private fun startPoint(
        mainClone: File,
        spec: WorkspaceSpec.Branch,
    ): String =
        when {
            !spec.fresh && gitExecutor.run(mainClone, listOf("rev-parse", "--verify", "--quiet", "origin/${spec.branch}")).ok ->
                "origin/${spec.branch}"
            gitExecutor.run(mainClone, listOf("rev-parse", "--verify", "--quiet", "origin/${spec.baseBranch}")).ok ->
                "origin/${spec.baseBranch}"
            else -> spec.baseBranch
        }

    /**
     * Best-effort authenticated fetch — offline/test repos without a remote must not fail prepare. A failed or timed-out
     * one is a warning, though: the start goes on from the refs the last good fetch left, which may be behind origin.
     */
    private fun fetch(
        mainClone: File,
        repo: String,
    ) {
        val token = credentialResolver.resolveOrNull(IntegrationKeys.GITHUB_TOKEN)
        val result = gitExecutor.run(mainClone, listOf("fetch", "origin"), token)
        if (result.ok) return
        val how = if (result.exitCode == TIMED_OUT_EXIT_CODE) "timed out" else "failed"
        logger.warn { "workspace: fetch of $repo $how — preparing from the refs of its last fetch, which may be stale: ${result.output.take(1000)}" }
    }

    /**
     * Copies the main clone's generated AGENTS.md (if any) into a session worktree so the agent
     * picks it up during phases, and adds it to the clone's shared .git/info/exclude so it is never
     * committed to a branch/PR and never removed by `git clean` (ignored files are skipped without
     * `-x`). Local aid only — mirrors AgentsFileService's "no git commit/push" intent.
     *
     * A guide the repository commits is in the worktree by its checkout and is left as that branch has it.
     */
    private fun seedAgentsFile(
        mainClone: File,
        worktree: File,
    ) {
        val guide = AgentsFiles.find(mainClone) { AgentsFiles.tracked(gitExecutor, mainClone, it) }?.takeUnless { it.committed } ?: return
        // The clone's own file, read and written with no link followed: sessions write in both trees.
        val text = AgentFiles.readText(File(mainClone, guide.name), mainClone) ?: return
        ensureLocallyIgnored(mainClone, guide.name)
        runCatching { AgentFiles.writeText(File(worktree, guide.name), worktree, text) }
            .onFailure { logger.warn { "workspace: could not seed ${guide.name} into ${worktree.name}: ${it.message}" } }
    }

    /**
     * Adds [entry] to [repo]'s clone-level exclude list — the same mechanism that keeps a generated
     * AGENTS.md out of branches. Ignore rules apply only to UNTRACKED files, so this both keeps a
     * staged phase document out of `git add -A` and saves it from the janitor's `clean -fd`.
     */
    fun ignoreLocally(
        repo: String,
        entry: String,
    ) = ensureLocallyIgnored(mainCloneOf(repo), entry)

    /** Removes [entry] from [repo]'s clone-level exclude list; an entry or a list that is not there is not an error. */
    fun stopIgnoringLocally(
        repo: String,
        entry: String,
    ) {
        val clone = mainCloneOf(repo)
        val exclude = File(clone, ".git/info/exclude")
        synchronized(excludeEdits) {
            val lines = AgentFiles.readText(exclude, clone)?.lines()?.dropLastWhile { it.isEmpty() } ?: return
            val kept = lines.filterNot { it.trim() == entry }
            if (kept.size == lines.size) return
            replaceAtomically(exclude, if (kept.isEmpty()) "" else kept.joinToString("\n", postfix = "\n"), root = clone)
        }
    }

    /**
     * `docs/{key}/` excluded in [repo]'s clone exactly when [excluded] — a task's or a bug's documents directory, kept in
     * step with whether its documents belong on the branch. Both directions matter: excluded, a document the portal files
     * itself cannot be swept into an agent's `git add -A`; still excluded once the branch is a storage target again, it is
     * a directory every `git add` refuses.
     */
    fun excludeDocuments(
        repo: String,
        key: String,
        excluded: Boolean,
    ) = if (excluded) ignoreLocally(repo, "docs/$key/") else stopIgnoringLocally(repo, "docs/$key/")

    /**
     * Drops from [clone]'s exclude list every `docs/{KEY}/` line whose key is not [live] — the task or bug fix it was added
     * for is over. [excludeDocuments] adds such a line at a session start and nothing took it out again, so the list grew
     * by a line per task and per bug for good. Only lines of that shape — `docs/`, an issue key, `/` — are the portal's;
     * anything else is left alone, and a file with nothing to drop is not rewritten. Returns how many lines went.
     */
    fun pruneDocumentExclusions(
        clone: File,
        live: Set<String>,
    ): Int {
        val exclude = File(clone, ".git/info/exclude")
        synchronized(excludeEdits) {
            val lines = AgentFiles.readText(exclude, clone)?.lines()?.dropLastWhile { it.isEmpty() } ?: return 0
            val kept = lines.filterNot { line -> DOCUMENTS_EXCLUSION.matchEntire(line.trim())?.let { it.groupValues[1] !in live } ?: false }
            val removed = lines.size - kept.size
            if (removed > 0) replaceAtomically(exclude, if (kept.isEmpty()) "" else kept.joinToString("\n", postfix = "\n"), root = clone)
            return removed
        }
    }

    /** Adds [entry] to the clone's .git/info/exclude (idempotent); shared by all its worktrees. */
    private fun ensureLocallyIgnored(
        mainClone: File,
        entry: String,
    ) {
        val exclude = File(mainClone, ".git/info/exclude")
        if (!AgentFiles.isDirectory(exclude.parentFile)) return
        synchronized(excludeEdits) {
            // A link or anything else that is no file of the clone's is replaced, never read or written through.
            val current = AgentFiles.readText(exclude, mainClone) ?: ""
            if (current.lineSequence().none { it.trim() == entry }) {
                replaceAtomically(
                    exclude,
                    current + (
                        if (current.isEmpty() ||
                            current.endsWith("\n")
                        ) {
                            "$entry\n"
                        } else {
                            "\n$entry\n"
                        }
                    ),
                    root = mainClone,
                )
            }
        }
    }

    companion object {
        const val WORKTREES_DIR = ".worktrees"
        const val DEFAULT_WARM_UP_WAIT_SECONDS = 120L

        /** The line [excludeDocuments] writes: `docs/`, a task's or a bug's issue key, `/`. */
        private val DOCUMENTS_EXCLUSION = Regex("""docs/([A-Z][A-Z0-9_]*-\d+)/""")

        /**
         * Writes [content] to a file of its own in [stagingDir] and renames it over [target], so that a reader never meets half
         * a file. A git command in another worktree of the clone can read the exclude list at any moment, and a
         * truncate-then-write would show it an empty one — every untracked document and the seeded AGENTS.md un-ignored for
         * that instant, and swept up by a `git add -A` that happened to run in it; a session about to start reads a document
         * the same way. [stagingDir] must be on [target]'s file system, and it is where a write cut short leaves its staged
         * file: beside the target by default, and for a file in a working tree, outside that tree, where no `git add` of it
         * can pick the file up. A file system that cannot rename atomically still gets the rename.
         */
        internal fun replaceAtomically(
            target: File,
            content: String,
            stagingDir: File = target.parentFile,
            root: File,
        ) {
            // The target's directory is a session's: no level of it below [root] may be a link, or the rename lands there.
            AgentFiles.refusal(target.absoluteFile.parentFile, root)?.let { throw AgentFileRefused("refused to write $target: $it") }
            if (AgentFiles.isDirectory(target)) throw AgentFileRefused("refused to write $target: it is a directory")
            val staged = File.createTempFile(".${target.name}.", ".cruise-tmp", stagingDir)
            try {
                staged.writeText(content)
                if (!Files.isSymbolicLink(target.toPath())) {
                    runCatching {
                        Files.setPosixFilePermissions(
                            staged.toPath(),
                            Files.getPosixFilePermissions(target.toPath(), LinkOption.NOFOLLOW_LINKS),
                        )
                    }
                }
                try {
                    Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                staged.delete()
            }
        }
    }
}
