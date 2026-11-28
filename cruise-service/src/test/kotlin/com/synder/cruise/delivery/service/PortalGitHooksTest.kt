package com.synder.cruise.delivery.service

import com.synder.cruise.shared.process.ChildProcesses
import com.synder.cruise.shared.process.PortalGit
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import kotlin.io.path.extension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * The portal's own git runs no hook of the repository's ([PortalGit]): an agent session writes in the repositories the
 * portal commits, pushes and fetches in, and a hook it left there — in `.git/hooks`, or wherever it pointed `core.hooksPath`
 * — would run as the portal, with the portal's GitHub token in its environment. Each hook here writes a marker file; the
 * control shows a plain git does run them.
 */
class PortalGitHooksTest {
    @TempDir lateinit var tmp: File

    private lateinit var repo: File
    private lateinit var remote: File
    private lateinit var markers: File

    /** The hooks the commands below would run: commit, push, ref updates (a fetch's too), checkout and merge. */
    private val hooks = listOf("pre-commit", "commit-msg", "post-commit", "pre-push", "reference-transaction", "post-checkout", "post-merge")

    @BeforeEach
    fun setUp() {
        markers = File(tmp, "markers").apply { mkdirs() }
        remote = File(tmp, "remote.git")
        repo = File(tmp, "repo").apply { mkdirs() }
        plainGit(tmp, "init", "--bare", "-q", remote.absolutePath)
        plainGit(repo, "init", "-q", "-b", "main")
        plainGit(repo, "config", "user.name", "Portal")
        plainGit(repo, "config", "user.email", "portal@acme.example")
        plainGit(repo, "remote", "add", "origin", remote.absolutePath)
        File(repo, "a.txt").writeText("a\n")
        plainGit(repo, "add", "a.txt")
        plainGit(repo, "-c", "core.hooksPath=/dev/null", "commit", "-q", "-m", "first")
        plainGit(repo, "-c", "core.hooksPath=/dev/null", "push", "-q", "origin", "main")
    }

    /** Puts every hook into [dir], each writing its own marker when it runs. */
    private fun installHooks(dir: File) {
        dir.mkdirs()
        hooks.forEach { hook ->
            File(dir, hook).apply {
                writeText("#!/bin/sh\ntouch '${File(markers, hook).absolutePath}'\nexit 0\n")
                setExecutable(true)
            }
        }
    }

    private fun fired(): List<String> = markers.list().orEmpty().sorted()

    @Test
    fun `the control - a plain git commit runs the repository's hooks`() {
        installHooks(File(repo, ".git/hooks"))
        File(repo, "b.txt").writeText("b\n")
        plainGit(repo, "add", "b.txt")

        plainGit(repo, "commit", "-q", "-m", "second")

        assertThat(fired()).contains("pre-commit", "commit-msg", "post-commit")
    }

    @Test
    fun `the portal's commit, push, fetch, worktree and pull run none of the hooks in git hooks`() {
        installHooks(File(repo, ".git/hooks"))

        runAsThePortal()

        assertThat(fired()).describedAs("hooks the portal's git ran").isEmpty()
    }

    @Test
    fun `a hooks path the repository's configuration points elsewhere is not followed either`() {
        installHooks(File(repo, ".githooks"))
        plainGit(repo, "config", "core.hooksPath", ".githooks")

        runAsThePortal()

        assertThat(fired()).describedAs("hooks the portal's git ran").isEmpty()
    }

    /** What the portal does in a task's repository, through [GitExecutor] as every service does. */
    private fun runAsThePortal() {
        val git = GitExecutor()
        File(repo, "c.txt").writeText("c\n")
        listOf(
            listOf("add", "c.txt"),
            listOf("commit", "-m", "docs: the phase document"),
            listOf("push", "origin", "main"),
            listOf("fetch", "origin"),
            listOf("worktree", "add", "-b", "task", File(tmp, "worktree").absolutePath, "main"),
            listOf("pull", "--rebase", "origin", "main"),
        ).forEach { args ->
            val result = git.run(repo, args)
            assertThat(result.ok).describedAs("git ${args.joinToString(" ")}: ${result.output}").isTrue()
        }
    }

    /**
     * Every raw `git` the application starts is [PortalGit]'s: `"git"` — or a path to it — as the first element of a command
     * anywhere else in the sources is one that runs the repository's hooks.
     */
    @Test
    fun `no source of the application starts git but through PortalGit`() {
        val root = Paths.get("src/main/kotlin")
        check(Files.isDirectory(root)) { "run from the service's directory: no $root" }
        val offenders =
            Files.walk(root).use { paths ->
                paths
                    .filter { it.extension == "kt" && !it.endsWith("PortalGit.kt") }
                    .filter { RAW_GIT.containsMatchIn(Files.readString(it)) }
                    .map { root.relativize(it).toString() }
                    .toList()
            }

        assertThat(offenders).describedAs("start git with PortalGit.command, never with a command of its own").isEmpty()
    }

    /** The guard sees each way a command can name git first — and not a `.git` path or a word that only contains it. */
    @Test
    fun `the guard knows a raw git when it sees one`() {
        val raw =
            listOf(
                """listOf("git") + args""",
                "listOf(\n    \"git\",\n    \"fetch\")",
                """mutableListOf("git", "push")""",
                """arrayOf("git", "status")""",
                """ProcessBuilder("git", "archive")""",
                """ChildProcesses.builder(listOf("/usr/bin/git", "log"))""",
                """Runtime.getRuntime().exec("/usr/local/bin/git status")""",
                """buildList { add("git"); add("fetch") }""",
                """ProcessBuilder().command("git", "gc")""",
            )
        val fine = listOf("""File(dir, ".git")""", """listOf("gitlab")""", """"git ${'$'}{args.first()} failed"""", """listOf("ls-files")""")

        raw.forEach { assertThat(RAW_GIT.containsMatchIn(it)).describedAs(it).isTrue() }
        fine.forEach { assertThat(RAW_GIT.containsMatchIn(it)).describedAs(it).isFalse() }
    }

    /** git as anyone runs it, hooks and all — for the setup and the control. */
    private fun plainGit(
        dir: File,
        vararg args: String,
    ) {
        val process =
            ChildProcesses
                .builder(listOf("git") + args)
                .directory(dir)
                .redirectErrorStream(true)
                .start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0) { "git ${args.joinToString(" ")} failed: $output" }
    }

    private companion object {
        /**
         * A command whose first element is git: `"git"` or a path ending in `/git`, opening `listOf`/`arrayOf`/a builder's
         * or `command`'s arguments, or `add`ed first — or a path to git anywhere, as `exec` takes a whole line.
         */
        val RAW_GIT =
            Regex(
                """(?:\b\w*(?:listOf|ListOf|arrayOf|ProcessBuilder|builder|command)\s*\(\s*|\badd\s*\(\s*)"(?:[^"\s]*/)?git[" ]""" +
                    """|"(?:/usr)?(?:/local)?/bin/git[" ]""",
            )
    }
}
