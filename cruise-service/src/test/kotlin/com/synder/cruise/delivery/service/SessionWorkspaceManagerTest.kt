package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CredentialResolver
import java.io.File
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SessionWorkspaceManagerTest {
    @Mock lateinit var settingsResolver: DeliverySettingsResolver

    @Mock lateinit var credentialResolver: CredentialResolver

    @TempDir lateinit var base: File

    private lateinit var manager: SessionWorkspaceManager

    @BeforeEach
    fun setUp() {
        `when`(settingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(base.absolutePath)
        `when`(credentialResolver.resolveOrNull("GITHUB_TOKEN")).thenReturn(null)
        manager = SessionWorkspaceManager(settingsResolver, GitExecutor(), credentialResolver, NodeModulesProvisioner())
    }

    /** A session's own work: never the main clone, which sits on the base branch with older files. */
    @Test
    fun `a session's own work dir is its worktree, and none at all once the worktree is gone`() {
        File(base, ".worktrees/ACME-2-AI-fix/backend").mkdirs()

        assertEquals(File(base, ".worktrees/ACME-2-AI-fix/backend"), manager.sessionDirOrNull("backend", "ACME-2-AI-fix"))
        assertEquals(null, manager.sessionDirOrNull("backend", "ACME-3-AI-fix"))
        assertEquals(File(base, "backend"), manager.sessionDir("backend", "ACME-3-AI-fix"), "sessionDir still falls back to the clone")
    }

    @Test
    fun `a repository's main clone is the one directory named for it under the repositories' base`() {
        assertEquals(File(base, "backend"), manager.mainCloneOf("backend"))
    }

    /** Real git repo with one commit on branch "main". */
    private fun initRepo(name: String): File {
        val dir = File(base, name).apply { mkdirs() }
        git(dir, "init", "-b", "main")
        git(dir, "config", "user.email", "t@t")
        git(dir, "config", "user.name", "t")
        File(dir, "README.md").writeText("x")
        git(dir, "add", ".")
        git(dir, "commit", "-m", "init")
        return dir
    }

    private fun git(
        dir: File,
        vararg args: String,
    ): String {
        val p = ProcessBuilder(listOf("git") + args).directory(dir).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $out" }
        return out
    }

    @Test
    fun `prepare Branch creates a worktree with a new branch cut from the base`() {
        initRepo("backend")

        val rel = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))

        assertEquals(".worktrees/ACME-1-AI-x/backend", rel)
        val wt = File(base, rel)
        assertTrue(File(wt, "README.md").exists())
        assertEquals("ACME-1-AI-x", git(wt, "rev-parse", "--abbrev-ref", "HEAD").trim())
    }

    @Test
    fun `prepare reuses an existing worktree keeping on-disk work`() {
        initRepo("backend")
        val rel = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))
        File(File(base, rel), "wip.txt").writeText("uncommitted")

        val again = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))

        assertEquals(rel, again)
        assertTrue(File(File(base, again), "wip.txt").exists()) // Retry & continue keeps on-disk work
    }

    @Test
    fun `prepare Branch checks out an existing local branch`() {
        val repo = initRepo("backend")
        git(repo, "branch", "ACME-2-AI-y")

        val rel = manager.prepare("backend", "ACME-2-AI-y", WorkspaceSpec.Branch("ACME-2-AI-y", "main"))

        assertEquals("ACME-2-AI-y", git(File(base, rel), "rev-parse", "--abbrev-ref", "HEAD").trim())
    }

    @Test
    fun `prepare DetachedAt leaves the branch free for other worktrees`() {
        val repo = initRepo("backend")
        git(repo, "branch", "ACME-1-AI-x")

        val rel = manager.prepare("backend", "ACME-2-AI-fix", WorkspaceSpec.DetachedAt("ACME-1-AI-x"))

        val wt = File(base, rel)
        assertEquals("HEAD", git(wt, "rev-parse", "--abbrev-ref", "HEAD").trim()) // detached
        // the branch itself is still checkout-able elsewhere:
        val rel2 = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))
        assertEquals("ACME-1-AI-x", git(File(base, rel2), "rev-parse", "--abbrev-ref", "HEAD").trim())
    }

    @Test
    fun `prepare DetachedAt prefers the fetched origin tip over a stale local branch`() {
        val repo = initRepo("backend")
        git(repo, "branch", "ACME-1-AI-x") // stale local tip
        // Simulate a fetched, newer remote tip for the same branch:
        File(repo, "newer.txt").writeText("y")
        git(repo, "add", ".")
        git(repo, "commit", "-m", "newer")
        val newerSha = git(repo, "rev-parse", "HEAD").trim()
        git(repo, "update-ref", "refs/remotes/origin/ACME-1-AI-x", newerSha)
        git(repo, "reset", "--hard", "HEAD~1") // main back; local ACME-1-AI-x still at the old tip

        val rel = manager.prepare("backend", "ACME-2-AI-fix", WorkspaceSpec.DetachedAt("ACME-1-AI-x"))

        assertEquals(newerSha, git(File(base, rel), "rev-parse", "HEAD").trim())
    }

    @Test
    fun `prepare warms node_modules from the main clone via hardlinks`() {
        val repo = initRepo("backend")
        // A front end IS its package.json — that is how the portal finds one to warm from.
        File(repo, "package.json").writeText("""{"name":"backend"}""")
        File(repo, "node_modules/pkg").mkdirs()
        File(repo, "node_modules/pkg/index.js").writeText("module.exports = 1")
        File(repo, "node_modules/.bin").mkdirs()
        java.nio.file.Files.createSymbolicLink(
            File(repo, "node_modules/.bin/tool").toPath(),
            java.nio.file.Paths
                .get("../pkg/index.js"),
        )

        val rel = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))

        val warmed = File(File(base, rel), "node_modules")
        assertTrue(File(warmed, "pkg/index.js").exists(), "deps must be pre-linked into the fresh worktree")
        assertEquals("module.exports = 1", File(warmed, "pkg/index.js").readText())
        assertTrue(
            java.nio.file.Files
                .isSymbolicLink(File(warmed, ".bin/tool").toPath()),
            "symlinks preserved",
        )
        // Hardlink, not copy: same inode.
        val srcKey =
            java.nio.file.Files
                .readAttributes(
                    File(repo, "node_modules/pkg/index.js").toPath(),
                    java.nio.file.attribute.BasicFileAttributes::class.java,
                ).fileKey()
        val dstKey =
            java.nio.file.Files
                .readAttributes(
                    File(warmed, "pkg/index.js").toPath(),
                    java.nio.file.attribute.BasicFileAttributes::class.java,
                ).fileKey()
        assertEquals(srcKey, dstKey)
    }

    /**
     * The accounting shape: no front end at the repository root, one in `frontend/`. Warming only the
     * root is why the agent there found no eslint or tsc and reported the lint step as "not runnable".
     */
    @Test
    fun `prepare warms a front end that lives in a subdirectory`() {
        val repo = initRepo("accounting")
        File(repo, "frontend").mkdirs()
        File(repo, "frontend/package.json").writeText("""{"name":"accounting-frontend"}""")
        File(repo, "frontend/node_modules/.bin").mkdirs()
        File(repo, "frontend/node_modules/.bin/eslint").writeText("#!/bin/sh")
        // The worktree only has the directory because it is committed — so commit it.
        git(repo, "add", "-A")
        git(repo, "commit", "-m", "frontend")

        val rel = manager.prepare("accounting", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))

        assertTrue(
            File(File(base, rel), "frontend/node_modules/.bin/eslint").exists(),
            "the nested front end's dependencies must reach the worktree, or the agent cannot lint",
        )
    }

    @Test
    fun `an interrupted install in the main clone is not propagated`() {
        val repo = initRepo("accounting")
        File(repo, "package.json").writeText("""{"name":"x"}""")
        // No .bin: what an OOM-killed `npm ci` leaves behind.
        File(repo, "node_modules/half-a-package").mkdirs()

        val rel = manager.prepare("accounting", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))

        assertTrue(
            !File(File(base, rel), "node_modules").exists(),
            "a broken tree must not be copied — 'no deps' is honest, 'installed but nothing runs' is not",
        )
    }

    @Test
    fun `prepare does not overwrite node_modules on reuse`() {
        val repo = initRepo("backend")
        File(repo, "package.json").writeText("""{"name":"backend"}""")
        File(repo, "node_modules/.bin").mkdirs()
        File(repo, "node_modules/a.js").writeText("clone version")
        val rel = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))
        File(File(base, rel), "node_modules/a.js").writeText("worktree version") // session mutated deps

        manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main")) // reuse

        assertEquals("worktree version", File(File(base, rel), "node_modules/a.js").readText())
    }

    @Test
    fun `prepare fresh Branch discards the old worktree local branch and origin ref and cuts from base`() {
        val repo = initRepo("backend")
        // A discarded attempt left everything behind: a worktree with junk, a local branch with a
        // commit, and a remote-tracking ref (GitHub still had the branch when prepare() fetched).
        val rel = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))
        val wt = File(base, rel)
        File(wt, "leftover.kt").writeText("bad code")
        git(wt, "add", ".")
        git(wt, "commit", "-m", "old attempt")
        val staleTip = git(wt, "rev-parse", "HEAD").trim()
        git(repo, "update-ref", "refs/remotes/origin/ACME-1-AI-x", staleTip)
        val baseTip = git(repo, "rev-parse", "main").trim()

        val again = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main", fresh = true))

        assertEquals(rel, again)
        assertEquals(baseTip, git(File(base, again), "rev-parse", "HEAD").trim(), "fresh branch must start at base")
        assertEquals("ACME-1-AI-x", git(File(base, again), "rev-parse", "--abbrev-ref", "HEAD").trim())
        assertFalse(File(File(base, again), "leftover.kt").exists(), "the old attempt's files must be gone")
        assertFalse(
            git(repo, "for-each-ref", "refs/remotes/origin/ACME-1-AI-x").contains("ACME-1-AI-x"),
            "the stale remote-tracking ref must be dropped so nothing can resurrect the attempt",
        )
    }

    @Test
    fun `release removes the worktree and registration`() {
        val repo = initRepo("backend")
        val rel = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))
        assertTrue(File(base, rel).exists())

        manager.release("backend", "ACME-1-AI-x")

        assertFalse(File(base, rel).exists())
        assertFalse(git(repo, "worktree", "list").contains("ACME-1-AI-x"))
    }

    @Test
    fun `releaseGroup removes every repo worktree of the branch`() {
        initRepo("backend")
        initRepo("accounting")
        manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))
        manager.prepare("accounting", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))

        manager.releaseGroup("ACME-1-AI-x")

        assertFalse(File(base, ".worktrees/ACME-1-AI-x").exists())
    }

    @Test
    fun `prepare recovers a broken worktree directory`() {
        initRepo("backend")
        val rel = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))
        val wt = File(base, rel)
        File(wt, ".git").delete() // simulate a crash-corrupted worktree

        val again = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))

        assertEquals(rel, again)
        assertEquals("ACME-1-AI-x", git(File(base, again), "rev-parse", "--abbrev-ref", "HEAD").trim())
    }

    @Test
    fun `prepare seeds the main clone's generated AGENTS_md into the worktree and locally ignores it`() {
        val repo = initRepo("backend")
        File(repo, "AGENTS.md").writeText("# repo guide") // untracked local aid in the main clone

        val rel = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))

        val wt = File(base, rel)
        assertTrue(File(wt, "AGENTS.md").exists(), "AGENTS.md must be available in the session worktree")
        assertEquals("# repo guide", File(wt, "AGENTS.md").readText())
        assertTrue(
            File(repo, ".git/info/exclude").readText().lineSequence().any { it.trim() == "AGENTS.md" },
            "AGENTS.md must be added to .git/info/exclude",
        )
        assertFalse(
            git(wt, "status", "--porcelain").contains("AGENTS.md"),
            "AGENTS.md must be git-ignored in the worktree (not shown as untracked)",
        )
    }

    /** A guide the repository commits is the checkout's: never copied over from the clone's branch, never ignored, never renamed. */
    @Test
    fun `a guide the repository commits is left to the checkout`() {
        val repo = initRepo("backend")
        File(repo, "CLAUDE.md").writeText("# the repository's own")
        git(repo, "add", "CLAUDE.md")
        git(repo, "commit", "-q", "-m", "guide")

        val rel = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))

        val wt = File(base, rel)
        assertEquals("# the repository's own", File(wt, "CLAUDE.md").readText())
        assertFalse(File(wt, "AGENTS.md").exists())
        assertTrue(File(repo, "CLAUDE.md").exists())
        assertFalse(
            File(repo, ".git/info/exclude")
                .takeIf { it.exists() }
                ?.readText()
                .orEmpty()
                .lineSequence()
                .any { it.trim() == "CLAUDE.md" },
            "a tracked file is not put on the exclude list",
        )
    }

    @Test
    fun `prepare fails fast when the main clone is missing`() {
        assertThrows(IllegalStateException::class.java) {
            manager.prepare("ghost", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))
        }
    }

    // ── A reused worktree follows what an agent pushed ─────────────────────────

    @Test
    fun `a reused worktree is fast-forwarded to origin when an agent pushed while it sat still`() {
        val repo = initRepo("backend")
        val rel = manager.prepare("backend", "ACME-5-AI-x", WorkspaceSpec.Branch("ACME-5-AI-x", "main"))
        val wt = File(base, rel)
        File(wt, "agent.txt").writeText("agent")
        git(wt, "add", ".")
        git(wt, "commit", "-m", "agent work")
        val agentSha = git(wt, "rev-parse", "HEAD").trim()
        // What a fetch of the agent's push records: origin/ACME-5-AI-x one commit ahead of the worktree.
        git(repo, "update-ref", "refs/remotes/origin/ACME-5-AI-x", agentSha)
        git(wt, "reset", "--hard", "HEAD~1")

        manager.prepare("backend", "ACME-5-AI-x", WorkspaceSpec.Branch("ACME-5-AI-x", "main"))

        assertEquals(agentSha, git(wt, "rev-parse", "HEAD").trim())
    }

    @Test
    fun `a worktree with commits origin does not have is left as it is`() {
        val repo = initRepo("backend")
        val rel = manager.prepare("backend", "ACME-6-AI-x", WorkspaceSpec.Branch("ACME-6-AI-x", "main"))
        val wt = File(base, rel)
        File(wt, "theirs.txt").writeText("theirs")
        git(wt, "add", ".")
        git(wt, "commit", "-m", "theirs")
        git(repo, "update-ref", "refs/remotes/origin/ACME-6-AI-x", git(wt, "rev-parse", "HEAD").trim())
        git(wt, "reset", "--hard", "HEAD~1")
        File(wt, "ours.txt").writeText("ours")
        git(wt, "add", ".")
        git(wt, "commit", "-m", "ours")
        val ours = git(wt, "rev-parse", "HEAD").trim()

        manager.prepare("backend", "ACME-6-AI-x", WorkspaceSpec.Branch("ACME-6-AI-x", "main"))

        assertEquals(ours, git(wt, "rev-parse", "HEAD").trim())
    }

    @Test
    fun `catching up after the portal changed the branch fast-forwards the worktree, once`() {
        val repo = initRepo("backend")
        val rel = manager.prepare("backend", "ACME-7-AI-x", WorkspaceSpec.Branch("ACME-7-AI-x", "main"))
        val wt = File(base, rel)
        File(wt, "research.md").writeText("edited")
        git(wt, "add", ".")
        git(wt, "commit", "-m", "edited through the API")
        val edited = git(wt, "rev-parse", "HEAD").trim()
        git(repo, "update-ref", "refs/remotes/origin/ACME-7-AI-x", edited)
        git(wt, "reset", "--hard", "HEAD~1")

        assertEquals(SessionWorkspaceManager.CatchUp.FAST_FORWARDED, manager.catchUpWithOrigin("backend", "ACME-7-AI-x"))
        assertEquals(edited, git(wt, "rev-parse", "HEAD").trim())
        assertEquals(SessionWorkspaceManager.CatchUp.UP_TO_DATE, manager.catchUpWithOrigin("backend", "ACME-7-AI-x"))
    }

    @Test
    fun `catching up leaves a worktree with commits origin lacks as it is`() {
        val repo = initRepo("backend")
        val rel = manager.prepare("backend", "ACME-8-AI-x", WorkspaceSpec.Branch("ACME-8-AI-x", "main"))
        val wt = File(base, rel)
        File(wt, "theirs.txt").writeText("theirs")
        git(wt, "add", ".")
        git(wt, "commit", "-m", "theirs")
        git(repo, "update-ref", "refs/remotes/origin/ACME-8-AI-x", git(wt, "rev-parse", "HEAD").trim())
        git(wt, "reset", "--hard", "HEAD~1")
        File(wt, "ours.txt").writeText("ours")
        git(wt, "add", ".")
        git(wt, "commit", "-m", "ours")
        val ours = git(wt, "rev-parse", "HEAD").trim()

        assertEquals(SessionWorkspaceManager.CatchUp.DIVERGED, manager.catchUpWithOrigin("backend", "ACME-8-AI-x"))
        assertEquals(ours, git(wt, "rev-parse", "HEAD").trim())
    }

    @Test
    fun `there is nothing to catch up without the branch's worktree`() {
        initRepo("backend")

        assertEquals(SessionWorkspaceManager.CatchUp.NO_WORKTREE, manager.catchUpWithOrigin("backend", "ACME-9-AI-x"))
    }

    /** Real git, slowed down, counting the most commands that ever ran in one directory at once — the fetch included. */
    private class OverlapRecordingGit : GitExecutor() {
        val mostAtOnce = ConcurrentHashMap<String, Int>()
        private val running = ConcurrentHashMap<String, AtomicInteger>()

        override fun run(
            workingDir: File,
            args: List<String>,
        ): GitResult = counted(workingDir) { super.run(workingDir, args) }

        override fun run(
            workingDir: File,
            args: List<String>,
            token: String?,
        ): GitResult = counted(workingDir) { super.run(workingDir, args, token) }

        private fun counted(
            workingDir: File,
            command: () -> GitResult,
        ): GitResult {
            val dir = workingDir.canonicalPath
            val now = running.computeIfAbsent(dir) { AtomicInteger() }.incrementAndGet()
            mostAtOnce.merge(dir, now, ::maxOf)
            try {
                Thread.sleep(40)
                return command()
            } finally {
                running.getValue(dir).decrementAndGet()
            }
        }
    }

    /** Two phase starts of different tasks prepare the same repository: the fetch and the worktree add share its clone. */
    @Test
    fun `two preparations of the same repository take turns with its main clone`() {
        val repo = initRepo("backend")
        val git = OverlapRecordingGit()
        val manager = SessionWorkspaceManager(settingsResolver, git, credentialResolver, NodeModulesProvisioner())
        val go = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first =
                pool.submit(
                    Callable { go.await().let { manager.prepare("backend", "ACME-7-AI-a", WorkspaceSpec.Branch("ACME-7-AI-a", "main")) } },
                )
            val second =
                pool.submit(
                    Callable { go.await().let { manager.prepare("backend", "ACME-8-AI-b", WorkspaceSpec.Branch("ACME-8-AI-b", "main")) } },
                )
            go.countDown()

            assertEquals(".worktrees/ACME-7-AI-a/backend", first.get(60, TimeUnit.SECONDS))
            assertEquals(".worktrees/ACME-8-AI-b/backend", second.get(60, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, git.mostAtOnce[repo.canonicalPath], "no two git commands ran in the main clone at once")
    }

    /** Real git, except that every fetch — a command run with the token — times out. */
    private class TimedOutFetchGit : GitExecutor() {
        override fun run(
            workingDir: File,
            args: List<String>,
            token: String?,
        ): GitResult =
            if ("fetch" in args) {
                GitResult(ok = false, exitCode = TIMED_OUT_EXIT_CODE, output = "git fetch timed out after 15 min in $workingDir and was stopped")
            } else {
                super.run(workingDir, args, token)
            }
    }

    /** It used to be a DEBUG line: a start cut from refs a timed-out fetch never updated looked like any other. */
    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `a fetch that timed out is a warning, and the start goes on from the refs it has`(output: CapturedOutput) {
        initRepo("backend")
        val manager = SessionWorkspaceManager(settingsResolver, TimedOutFetchGit(), credentialResolver, NodeModulesProvisioner())

        val rel = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))

        assertTrue(File(base, "$rel/README.md").exists())
        val line = output.all.lines().firstOrNull { "fetch of backend timed out" in it }
        assertTrue(line != null && "WARN" in line, output.all)
    }

    // ── The node_modules warm-up and an npm install under way in the main clone ──

    /** A main clone whose root front end is installed — what a fresh worktree is warmed from. */
    private fun installedFrontEnd(name: String): File {
        val repo = initRepo(name)
        File(repo, "package.json").writeText("""{"name":"$name"}""")
        File(repo, "node_modules/.bin").mkdirs()
        File(repo, "node_modules/pkg.js").writeText("module.exports = 1")
        return repo
    }

    private fun warmUpWait(seconds: Long) {
        `when`(settingsResolver.getLong(DeliverySettingKeys.NODE_MODULES_WARMUP_WAIT_SECONDS, 120)).thenReturn(seconds)
    }

    /** Holds [clone]'s node_modules lock on [pool] — an npm install under way — until [done] opens. */
    private fun installing(
        clone: File,
        pool: ExecutorService,
        done: CountDownLatch,
    ) {
        val holds = CountDownLatch(1)
        pool.submit {
            RepoLocks.withNodeModulesLock(clone) {
                holds.countDown()
                done.await(30, TimeUnit.SECONDS)
            }
        }
        assertTrue(holds.await(5, TimeUnit.SECONDS))
    }

    private fun awaitTrue(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "condition not met within 10 s" }
            Thread.sleep(20)
        }
    }

    /** `npm ci` deletes node_modules before it writes it again: a worktree warmed meanwhile would get half a tree. */
    @Test
    fun `a fresh worktree waits for an npm install under way in the main clone, then is warmed from what it left`() {
        val repo = installedFrontEnd("backend")
        warmUpWait(30)
        val done = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            installing(repo, pool, done)
            val prepare = pool.submit(Callable { manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main")) })
            val wt = File(base, ".worktrees/ACME-1-AI-x/backend")
            awaitTrue { File(wt, ".git").exists() }
            Thread.sleep(300)

            assertFalse(File(wt, "node_modules").exists(), "nothing is copied from a tree npm is rewriting")
            assertFalse(prepare.isDone)
            done.countDown()

            assertEquals(".worktrees/ACME-1-AI-x/backend", prepare.get(30, TimeUnit.SECONDS))
            assertTrue(File(wt, "node_modules/pkg.js").exists(), "warmed once the install is over")
        } finally {
            done.countDown()
            pool.shutdownNow()
        }
    }

    /** The wait is for the clone's node_modules, not for its git work: another start of the repository goes on meanwhile. */
    @Test
    fun `a preparation waiting for an npm install does not hold the main clone`() {
        val repo = installedFrontEnd("backend")
        warmUpWait(30)
        val done = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(3)
        try {
            installing(repo, pool, done)
            val prepare = pool.submit(Callable { manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main")) })
            awaitTrue { File(base, ".worktrees/ACME-1-AI-x/backend/.git").exists() }

            val anotherStart = pool.submit(Callable { RepoLocks.withLock(repo) { "prepared" } })

            assertEquals("prepared", anotherStart.get(5, TimeUnit.SECONDS))
            assertFalse(prepare.isDone, "the first one is still waiting for npm")
            done.countDown()
            prepare.get(30, TimeUnit.SECONDS)
        } finally {
            done.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `a fresh worktree whose wait for an npm install runs out starts without the warm-up, and says so`(output: CapturedOutput) {
        val repo = installedFrontEnd("backend")
        warmUpWait(1)
        val done = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            installing(repo, pool, done)
            val started = System.nanoTime()

            val rel = manager.prepare("backend", "ACME-1-AI-x", WorkspaceSpec.Branch("ACME-1-AI-x", "main"))

            assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(10), "it gave up at its limit")
            assertFalse(File(base, "$rel/node_modules").exists())
            assertTrue(output.all.contains("node_modules warm-up skipped"), output.all)
        } finally {
            done.countDown()
            pool.shutdownNow()
        }
    }
}
