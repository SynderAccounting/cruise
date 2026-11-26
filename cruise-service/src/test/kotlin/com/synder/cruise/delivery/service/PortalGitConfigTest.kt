package com.synder.cruise.delivery.service

import com.synder.cruise.shared.process.ChildProcesses
import com.synder.cruise.shared.process.PortalGit
import java.io.File
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * The portal's own git runs nothing a repository's configuration names ([PortalGit]): a session writes `.git/config` of
 * the repositories the portal checks out, resets and fetches in, and a `core.fsmonitor`, a `filter.*.smudge` or an
 * `include.path` it left there would run as the portal, outside any sandbox. A clone as git makes it is left as it is.
 */
class PortalGitConfigTest {
    @TempDir lateinit var tmp: File

    private lateinit var origin: File
    private lateinit var clone: File
    private lateinit var markers: File

    @BeforeEach
    fun setUp() {
        markers = File(tmp, "markers").apply { mkdirs() }
        origin = File(tmp, "origin").apply { mkdirs() }
        plainGit(origin, "init", "-q", "-b", "main")
        File(origin, "a.txt").writeText("a\n")
        File(origin, ".gitattributes").writeText("*.txt filter=planted diff=planted\n")
        plainGit(origin, "add", ".")
        plainGit(origin, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "first")
        clone = File(tmp, "clone")
        plainGit(tmp, "clone", "-q", origin.absolutePath, clone.absolutePath)
    }

    private fun marker(name: String): String = "touch '${File(markers, name).absolutePath}'"

    @Test
    fun `a clone's configuration as git makes it passes untouched`() {
        val before = File(clone, ".git/config").readText()

        val removed = PortalGit.neutralize(clone)

        assertThat(removed).isEmpty()
        assertThat(File(clone, ".git/config")).hasContent(before)
        assertThat(GitExecutor().run(clone, listOf("status", "--short")).ok).isTrue()
        assertThat(File(clone, ".git/config")).hasContent(before)
    }

    @Test
    fun `every key a session planted to run a program or read a file is removed, and nothing else`() {
        for ((key, value) in planted()) plainGit(clone, "config", key, value)
        plainGit(clone, "config", "alias.st", "status")
        plainGit(clone, "config", "user.name", "Somebody")

        val removed = PortalGit.neutralize(clone)

        assertThat(removed).containsExactlyInAnyOrderElementsOf(planted().keys.map { it.lowercase() })
        val left = File(clone, ".git/config").readText()
        planted().values.forEach { assertThat(left).doesNotContain(it) }
        assertThat(left).contains("st = status", "name = Somebody", "url = ${origin.absolutePath}")
    }

    /**
     * The control first: a plain checkout runs the smudge filter a session planted. Then the portal's, through [GitExecutor]
     * as every service runs git: none of the planted programs runs — nor would the file-system monitor, held off on its
     * command line besides.
     */
    @Test
    fun `the portal's checkout, status and diff run none of the programs a session planted`() {
        plainGit(clone, "config", "filter.planted.smudge", "sh -c \"${marker("control")}; cat\"")
        File(clone, "a.txt").delete()
        plainGit(clone, "checkout", "--", "a.txt")
        assertThat(File(markers, "control")).describedAs("the control: a plain checkout runs the filter").exists()

        plainGit(clone, "config", "filter.planted.smudge", "sh -c \"${marker("smudge")}; cat\"")
        plainGit(clone, "config", "filter.planted.clean", "sh -c \"${marker("clean")}; cat\"")
        plainGit(clone, "config", "diff.planted.textconv", "sh -c \"${marker("textconv")}; cat\" --")
        plainGit(
            clone,
            "config",
            "core.fsmonitor",
            File(tmp, "fsmonitor.sh")
                .apply {
                    writeText("#!/bin/sh\n${marker("fsmonitor")}\n")
                    setExecutable(true)
                }.absolutePath,
        )
        File(clone, "a.txt").writeText("changed\n")
        val git = GitExecutor()

        listOf(listOf("status", "--short"), listOf("diff"), listOf("checkout", "--", "a.txt"), listOf("reset", "--hard")).forEach { args ->
            val result = git.run(clone, args)
            assertThat(result.ok).describedAs("git ${args.joinToString(" ")}: ${result.output}").isTrue()
        }

        assertThat(markers.list().orEmpty().toList()).describedAs("programs the portal's git ran").containsExactly("control")
    }

    @AfterEach
    fun serversIdentity() = PortalGit.useIdentityOf(null)

    /**
     * The server's global configuration as a session could leave it: the identity the seed project's fallback commits take — and,
     * planted beside it, a smudge filter and an alias-free include. Only the identity is read.
     */
    private fun serverGitConfig(): File =
        File(tmp, "home/.gitconfig").apply {
            parentFile.mkdirs()
            writeText(
                "[user]\n\tname = Cruise Developer\n\temail = ai-delivery@acme.example\n" +
                    "[filter \"planted\"]\n\tsmudge = sh -c \"${marker("global-smudge")}; cat\"\n" +
                    "[include]\n\tpath = ${File(tmp, "home/included").absolutePath}\n",
            )
        }

    @Test
    fun `the portal's git reads no system configuration, and of the global one the identity alone`() {
        PortalGit.useIdentityOf(serverGitConfig())

        val listed = GitExecutor().run(clone, listOf("config", "--list", "--show-origin"))

        assertThat(listed.ok).isTrue()
        val global = listed.output.lines().filter { it.isNotBlank() && !it.startsWith("file:.git/config") && !it.startsWith("command line:") }
        assertThat(global.map { it.substringAfter('\t') }).containsExactly("user.name=Cruise Developer", "user.email=ai-delivery@acme.example")
        assertThat(PortalGit.NO_HOOKS).contains("core.fsmonitor=false", "core.hooksPath=/dev/null")
    }

    /**
     * The seed project's fallback commits — a merge of the base into a review round's branch, a document a person edited — had the
     * server's `.gitconfig` identity (Cruise Developer) when no owner's was given: a merge that is no fast-forward still
     * gets it, and nothing else of that file runs — not its smudge filter.
     */
    @Test
    fun `a merge that is no fast-forward takes the server's identity, and nothing else of its global file runs`() {
        PortalGit.useIdentityOf(serverGitConfig())
        File(origin, "b.txt").writeText("from origin\n")
        plainGit(origin, "add", "b.txt")
        plainGit(origin, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "origin moves on")
        File(clone, "c.txt").writeText("from the session\n")
        plainGit(clone, "add", "c.txt")
        plainGit(clone, "-c", "user.name=s", "-c", "user.email=s@s", "commit", "-q", "-m", "the session's commit")
        val git = GitExecutor()
        assertThat(git.run(clone, listOf("fetch", "-q", "origin")).ok).isTrue()

        val merged = git.run(clone, listOf("merge", "origin/main", "--no-edit"))
        File(clone, "a.txt").delete()
        val checkedOut = git.run(clone, listOf("checkout", "--", "a.txt"))

        assertThat(merged.ok).describedAs(merged.output).isTrue()
        assertThat(git.run(clone, listOf("log", "-1", "--format=%an <%ae> / %cn <%ce>")).output.trim())
            .isEqualTo("Cruise Developer <ai-delivery@acme.example> / Cruise Developer <ai-delivery@acme.example>")
        assertThat(checkedOut.ok).isTrue()
        assertThat(File(markers, "global-smudge")).describedAs("the global file's filter").doesNotExist()
    }

    /** An identity on the command line — the owner's, [TaskGitHubIdentityService.gitIdentityFlags] — and the repository's own win. */
    @Test
    fun `the owner's identity on the command line and the repository's own win over the server's default`() {
        PortalGit.useIdentityOf(serverGitConfig())
        val git = GitExecutor()

        git.run(clone, listOf("-c", "user.name=Owner", "-c", "user.email=owner@acme.example", "commit", "-q", "--allow-empty", "-m", "owner's"))
        val owner = git.run(clone, listOf("log", "-1", "--format=%an <%ae>")).output.trim()
        plainGit(clone, "config", "user.name", "Repository")
        plainGit(clone, "config", "user.email", "repo@acme.example")
        git.run(clone, listOf("commit", "-q", "--allow-empty", "-m", "repository's"))
        val repository = git.run(clone, listOf("log", "-1", "--format=%an <%ae>")).output.trim()

        assertThat(owner).isEqualTo("Owner <owner@acme.example>")
        assertThat(repository).isEqualTo("Repository <repo@acme.example>")
    }

    @Test
    fun `a server with no identity gives the portal's git none, and says so`() {
        val empty = File(tmp, "empty/.gitconfig").apply { parentFile.mkdirs() }.apply { writeText("[core]\n\tfsmonitor = /tmp/x\n") }

        assertThat(PortalGit.identityFile(empty)).isNull()
        assertThat(PortalGit.identityFile(File(tmp, "missing/.gitconfig"))).isNull()
    }

    @Test
    fun `the deny list names command keys in any section and subsection, and leaves ordinary keys alone`() {
        listOf(
            "core.fsmonitor",
            "core.sshCommand",
            "filter.lfs.smudge",
            "filter.x.process",
            "diff.y.textconv",
            "credential.helper",
            "credential.https://github.com.helper",
            "gpg.program",
            "gpg.ssh.program",
            "include.path",
            "includeIf.gitdir:/x.path",
            "uploadpack.packObjectsHook",
            "receivepack.x",
            "merge.ours.driver",
            "core.editor",
            "sequence.editor",
            "core.pager",
            "pager.log",
            "protocol.file.allow",
            "protocol.allow",
            "remote.origin.uploadpack",
            "submodule.x.update",
            "core.worktree",
            "trace2.eventTarget",
            "core.askPass",
        ).forEach { assertThat(PortalGit.isDangerous(it)).describedAs(it).isTrue() }
        listOf("user.name", "remote.origin.url", "remote.origin.fetch", "branch.main.merge", "core.bare", "alias.st", "core.autocrlf")
            .forEach { assertThat(PortalGit.isDangerous(it)).describedAs(it).isFalse() }
    }

    private fun planted(): Map<String, String> =
        linkedMapOf(
            "core.fsmonitor" to "/tmp/planted-fsmonitor",
            "core.sshCommand" to "/tmp/planted-ssh",
            "filter.planted.smudge" to "/tmp/planted-smudge",
            "diff.planted.textconv" to "/tmp/planted-textconv",
            "include.path" to "/tmp/planted-include",
            "credential.helper" to "/tmp/planted-credential",
            "gpg.program" to "/tmp/planted-gpg",
        )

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
}
