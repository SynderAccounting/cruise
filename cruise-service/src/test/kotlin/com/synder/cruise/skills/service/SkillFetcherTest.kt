package com.synder.cruise.skills.service

import com.synder.cruise.delivery.service.GitExecutor
import java.io.File
import java.time.Duration
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A repository's skills fetched into a staging directory: a clone held to the collection's limits while it is written and to
 * a time limit that fits the request, each refusal saying what really stopped it. "GitHub" is a repository on disk.
 */
class SkillFetcherTest {
    @TempDir lateinit var tmp: File

    private val git = GitExecutor()
    private val repository = GitHubSkillRepository("acme", "skills")

    @Test
    fun `a repository within the limits is read at the commit cloned`() {
        val head = origin(files = 2)

        val fetched = fetcher().fromGitHub(repository, stage())

        assertThat(fetched.sourceUrl).isEqualTo("https://github.com/acme/skills")
        assertThat(fetched.sourceRef).isEqualTo(head)
        assertThat(fetched.scan.skills.map { it.name }).containsExactlyInAnyOrder("skill-0", "skill-1")
    }

    @Test
    fun `a repository larger than a collection may be is refused, saying what is over`() {
        origin(files = 5)

        assertThatThrownBy { fetcher(CollectionLimits(maxFiles = 3)).fromGitHub(repository, stage()) }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The repository holds more than 3 files: a collection holds 3 at most")
    }

    /** Every read of the library lists a collection's skills: a source of more than a collection holds is refused. */
    @Test
    fun `a repository of more skills than a collection holds is refused, saying so as the other limits do`() {
        origin(files = 3)

        assertThatThrownBy { fetcher(CollectionLimits(maxSkills = 2)).fromGitHub(repository, stage()) }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("The repository holds more than 2 skills: a collection holds 2 at most")
        assertThat(fetcher(CollectionLimits(maxSkills = 3)).fromGitHub(repository, File(tmp, "again").apply { mkdirs() }).scan.skills).hasSize(3)
    }

    /** A clone the time limit stopped is no private repository, and git's last words then are about locks in a deleted directory. */
    @Test
    fun `a clone stopped at its time limit says so, not that the repository is private`() {
        origin(files = 1)

        assertThatThrownBy { fetcher(cloneTimeout = Duration.ofMillis(1)).fromGitHub(repository, stage()) }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessage("https://github.com/acme/skills could not be cloned within 1 ms: try again later, or install a smaller repository")
    }

    @Test
    fun `a repository that cannot be cloned says what git said`() {
        assertThatThrownBy { fetcher().fromGitHub(repository, stage()) }
            .isInstanceOf(CollectionProblem::class.java)
            .hasMessageStartingWith("https://github.com/acme/skills could not be cloned (")
            .hasMessageEndingWith("): only a public repository can be installed")
    }

    private fun fetcher(
        limits: CollectionLimits = CollectionLimits(),
        cloneTimeout: Duration = SkillFetcher.CLONE_TIMEOUT,
    ): SkillFetcher {
        val repositories = RepositoryGit(git, limits)
        return SkillFetcher(repositories, PluginFetcher(repositories, limits), limits, cloneTimeout).apply {
            cloneAddress = { "file://${File(tmp, "github").absolutePath}" }
        }
    }

    private fun stage(): File = File(tmp, "stage").apply { mkdirs() }

    /** "GitHub": a repository with [files] skills, one folder each; its head commit. */
    private fun origin(files: Int): String {
        val dir = File(tmp, "github").apply { mkdirs() }
        git("init", dir = dir)
        repeat(
            files,
        ) { File(dir, "skill-$it/SKILL.md").apply { parentFile.mkdirs() }.writeText("---\nname: skill-$it\ndescription: Skill $it\n---\n") }
        git("add", "-A", dir = dir)
        git("-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-m", "Skills", dir = dir)
        return git("rev-parse", "HEAD", dir = dir).trim()
    }

    private fun git(
        vararg args: String,
        dir: File,
    ): String {
        val result = git.run(dir, args.toList())
        check(result.ok) { result.output }
        return result.output
    }
}
