package com.synder.cruise.skills.service

import com.synder.cruise.delivery.service.GitExecutor
import java.io.File
import java.nio.file.Files
import java.time.Duration
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A repository copied at its default branch, a tag or a commit, and the commit a copy would take now read without copying:
 * a tag as the commit it names, a commit pin as itself. "GitHub" is a repository on disk with two commits, the first tagged.
 */
class RepositoryGitTest {
    @TempDir lateinit var tmp: File

    private val git = GitExecutor()
    private val repository = GitHubSkillRepository("acme", "kit")
    private val repositories = RepositoryGit(git).apply { cloneAddress = { "file://${File(tmp, "origin").absolutePath}" } }
    private lateinit var first: String
    private lateinit var second: String

    @BeforeEach
    fun setUp() {
        val origin = File(tmp, "origin").apply { mkdirs() }
        run(origin, "init", "-q", "-b", "main")
        first = commit(origin, "one")
        run(origin, "-c", "user.name=Test", "-c", "user.email=test@example.com", "tag", "-a", "v1", "-m", "First")
        second = commit(origin, "two")
    }

    @Test
    fun `a copy takes the default branch, a tag or a pinned commit`() {
        assertThat(repositories.clone(repository, File(tmp, "head"), TIMEOUT)).isEqualTo(second)
        assertThat(repositories.clone(repository, File(tmp, "tag"), TIMEOUT, GitPin.Ref("v1"))).isEqualTo(first)
        assertThat(File(tmp, "tag/file.txt").readText()).isEqualTo("one")
        assertThat(repositories.clone(repository, File(tmp, "commit"), TIMEOUT, GitPin.Commit(first))).isEqualTo(first)
        assertThatThrownBy { repositories.clone(repository, File(tmp, "nowhere"), TIMEOUT, GitPin.Commit("f".repeat(40))) }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessageStartingWith("https://github.com/acme/kit could not be cloned (")
    }

    @Test
    fun `the newest commit is read without copying, a tag as the commit it names`() {
        val work = File(tmp, "work").apply { mkdirs() }

        assertThat(repositories.newestCommit(repository, work, TIMEOUT)).isEqualTo(second)
        assertThat(repositories.newestCommit(repository, work, TIMEOUT, GitPin.Ref("v1"))).isEqualTo(first)
        assertThat(repositories.newestCommit(repository, work, TIMEOUT, GitPin.Ref("main"))).isEqualTo(second)
        assertThat(repositories.newestCommit(repository, work, TIMEOUT, GitPin.Commit("a".repeat(40)))).isEqualTo("a".repeat(40))
        assertThat(work.list().orEmpty()).describedAs("nothing copied: only git's own empty home").containsOnly(".home")
        assertThat(File(work, ".home").list().orEmpty()).isEmpty()
        assertThatThrownBy { repositories.newestCommit(repository, work, TIMEOUT, GitPin.Ref("v9")) }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("https://github.com/acme/kit has no v9 to read")
    }

    /** A link in a repository could point anywhere on the server: a copy writes it as a plain file, at the default branch and pinned alike. */
    @Test
    fun `a copy checks out no symbolic link`() {
        val origin = File(tmp, "origin")
        Files.createSymbolicLink(File(origin, "passwd").toPath(), File("/etc/passwd").toPath())
        val linked = commit(origin, "three")

        repositories.clone(repository, File(tmp, "head"), TIMEOUT)
        repositories.clone(repository, File(tmp, "pinned"), TIMEOUT, GitPin.Commit(linked))

        for (copy in listOf("head", "pinned")) {
            val file = File(tmp, "$copy/passwd").toPath()
            assertThat(Files.isSymbolicLink(file)).describedAs(copy).isFalse()
            assertThat(Files.readString(file)).isEqualTo("/etc/passwd")
        }
    }

    private fun commit(
        dir: File,
        text: String,
    ): String {
        File(dir, "file.txt").writeText(text)
        run(dir, "add", "-A")
        run(dir, "-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-q", "-m", text)
        return run(dir, "rev-parse", "HEAD").trim()
    }

    private fun run(
        dir: File,
        vararg args: String,
    ): String {
        val result = git.run(dir, args.toList())
        check(result.ok) { result.output }
        return result.output
    }

    private companion object {
        val TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}
