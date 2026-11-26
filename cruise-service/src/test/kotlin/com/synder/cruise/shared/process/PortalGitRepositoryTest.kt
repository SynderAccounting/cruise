package com.synder.cruise.shared.process

import com.synder.cruise.delivery.service.GitExecutor
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * The portal's git runs only in the repository a directory's own `.git` belongs to (second security review). A session can
 * write a worktree's `.git` file, and `gitdir: …/another-project/repo/.git` had the portal's git — outside any sandbox — log,
 * commit and push in another project's repository. Real repositories, made by real git.
 */
class PortalGitRepositoryTest {
    @TempDir lateinit var base: File

    private fun git(
        dir: File,
        vararg args: String,
    ) {
        val process =
            ProcessBuilder(listOf("git", "-c", "user.email=a@acme.example", "-c", "user.name=A") + args)
                .directory(dir)
                .redirectErrorStream(true)
                .start()
        process.inputStream.readAllBytes()
        check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0) { "git ${args.joinToString(" ")} failed" }
    }

    /** A clone with one commit named [message] and, with [worktree], a worktree beside it. */
    private fun clone(
        name: String,
        message: String,
        worktree: String? = null,
    ): File {
        val repo = File(base, name).apply { mkdirs() }
        git(repo, "init", "-q", "-b", "main")
        git(repo, "commit", "-q", "--allow-empty", "-m", message)
        if (worktree != null) git(repo, "worktree", "add", "-q", File(base, worktree).absolutePath, "-b", "task-$worktree")
        return repo
    }

    @Test
    fun `a clone and a worktree as git makes them are the directory's own`() {
        val web = clone("web", "web commit", worktree = "web-task")

        assertThat(PortalGit.repositoryProblem(web)).isNull()
        assertThat(PortalGit.repositoryProblem(File(base, "web-task"))).isNull()
        assertThat(PortalGit.repositoryProblem(File(base, "web-task/docs").apply { mkdirs() })).describedAs("inside it").isNull()
    }

    @Test
    fun `a worktree pointed at another project's clone is refused, and the portal's git does not run there`() {
        clone("web", "web commit", worktree = "web-task")
        val other = clone("other", "the other project's commit")
        val task = File(base, "web-task")
        File(task, ".git").writeText("gitdir: ${File(other, ".git").absolutePath}\n")

        assertThat(PortalGit.repositoryProblem(task)).contains("no worktree of a clone")
        val result = GitExecutor().run(task, listOf("log", "--oneline", "-1"), null)
        assertThat(result.ok).isFalse()
        assertThat(result.output).contains("git was not run").doesNotContain("the other project's commit")
    }

    @Test
    fun `a worktree pointed at another clone's worktree entry is refused, since that entry names its own worktree`() {
        clone("web", "web commit", worktree = "web-task")
        clone("other", "the other project's commit", worktree = "other-task")
        val task = File(base, "web-task")
        File(task, ".git").writeText("gitdir: ${File(base, "other/.git/worktrees/other-task").absolutePath}\n")

        assertThat(PortalGit.repositoryProblem(task)).contains("not of this worktree")
    }

    @Test
    fun `a dot-git that is a link is refused`() {
        val other = clone("other", "the other project's commit")
        val linked = File(base, "linked").apply { mkdirs() }
        Files.createSymbolicLink(File(linked, ".git").toPath(), File(other, ".git").toPath())

        assertThat(PortalGit.repositoryProblem(linked)).contains("is a link")
    }
}
