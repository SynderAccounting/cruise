package com.synder.cruise.skills.service

import com.synder.cruise.delivery.service.GitExecutor
import com.synder.cruise.delivery.service.GitResult
import com.synder.cruise.delivery.service.ProcessWatch
import com.synder.cruise.delivery.service.readable
import java.io.File
import java.time.Duration
import org.springframework.stereotype.Component

/**
 * git as the skills library runs it against a public GitHub repository, through [GitExecutor] — its address checks, no hook
 * run: a shallow copy of its default branch, or of the branch, tag or commit a [GitPin] names ([clone]), held to [limits]
 * while git writes it — stopped the moment it is past them, not once it has filled the disk — and to a time limit; and the
 * commit a copy would take now ([newestCommit]), read without copying anything. Each throws [CollectionProblem] saying why
 * it cannot, naming no folder of the server.
 *
 * git runs with a HOME and a configuration home of its own, empty, in the staging directory, so no `.netrc` or other file
 * of the server's user is read; and a copy checks out no symbolic link — one is written as the plain file of its target.
 */
@Component
class RepositoryGit(
    private val git: GitExecutor,
    private val limits: CollectionLimits = CollectionLimits(),
) {
    /** Where git reaches a repository: GitHub. A test hands it a repository of its own and puts this one back. */
    @Volatile
    internal var cloneAddress: (GitHubSkillRepository) -> String = { it.cloneUrl }

    /**
     * Copies [repository] into [dir], a folder not made yet, within [timeout]: its default branch, or what [pin] names — a
     * pinned commit must be the one copied. The commit copied.
     */
    fun clone(
        repository: GitHubSkillRepository,
        dir: File,
        timeout: Duration,
        pin: GitPin? = null,
    ): String {
        val stage = dir.absoluteFile.parentFile
        val watch = ProcessWatch(WATCH_EVERY) { CollectionTree.pastLimits(dir.toPath(), limits, REPOSITORY) }
        val steps = Steps(repository, timeout, watch, stage)
        val address = cloneAddress(repository)
        if (pin == null) {
            steps.run(stage, NO_LINKS + listOf("clone", "--depth=1", "--single-branch", "--no-tags", address, dir.absolutePath))
        } else {
            steps.run(stage, listOf("init", "-q", "--template=", dir.absolutePath))
            val wanted = if (pin is GitPin.Commit) pin.id else (pin as GitPin.Ref).name
            steps.run(dir, listOf("fetch", "-q", "--depth=1", "--no-tags", address, wanted))
            steps.run(dir, NO_LINKS + listOf("-c", "advice.detachedHead=false", "checkout", "-q", "FETCH_HEAD"))
        }
        val head = git.run(dir, listOf("rev-parse", "HEAD"))
        val commit =
            head.output.trim().takeIf { head.ok && COMMIT.matches(it) }
                ?: throw CollectionProblem("The commit cloned from ${repository.address} could not be read")
        if (pin is GitPin.Commit && commit != pin.id) throw CollectionProblem("${repository.address} gave commit $commit, not ${pin.id}")
        return commit
    }

    /**
     * The commit a copy of [repository] would take now — its default branch's head, or what [pin] names — read within
     * [timeout], git working in [workDir], a staging directory. A pinned commit is that commit: nothing is read.
     */
    fun newestCommit(
        repository: GitHubSkillRepository,
        workDir: File,
        timeout: Duration,
        pin: GitPin? = null,
    ): String {
        if (pin is GitPin.Commit) return pin.id
        val name = (pin as GitPin.Ref?)?.name
        val patterns = if (name == null) listOf(HEAD) else listOf(name, "$name^{}")
        val read = git.run(workDir, listOf("ls-remote", cloneAddress(repository)) + patterns, timeout, environment = homeIn(workDir))
        if (read.timedOut) throw CollectionProblem("${repository.address} did not answer within ${timeout.readable()}: check again later")
        if (!read.ok) {
            val said = said(read.output, workDir)
            throw CollectionProblem("${repository.address} could not be read ($said): only a public repository can be checked")
        }
        val refs =
            read.output
                .lineSequence()
                .map { it.trim().split('\t') }
                .filter { it.size == 2 && COMMIT.matches(it[0]) }
                .associate { it[1] to it[0] }
        val wanted = if (name == null) listOf(HEAD) else listOf("refs/tags/$name^{}", "refs/tags/$name", "refs/heads/$name", name)
        return wanted.firstNotNullOfOrNull { refs[it] }
            ?: throw CollectionProblem("${repository.address} has no ${name ?: "default branch"} to read")
    }

    /** The git commands of one copy of [repository] into [stage], all of them within [timeout] and held to [watch]. */
    private inner class Steps(
        private val repository: GitHubSkillRepository,
        private val timeout: Duration,
        private val watch: ProcessWatch,
        private val stage: File,
    ) {
        private val deadline = System.nanoTime() + timeout.toNanos()
        private val home = homeIn(stage)

        /** Runs git [args] in [workDir] in the time left; throws [CollectionProblem] saying why it failed. */
        fun run(
            workDir: File,
            args: List<String>,
        ) {
            val left = Duration.ofNanos(deadline - System.nanoTime())
            val ran =
                if (left.isNegative || left.isZero) {
                    GitResult(ok = false, exitCode = -1, output = "", timedOut = true)
                } else {
                    git.run(workDir, args, left, watch = watch, environment = home)
                }
            ran.stoppedBy?.let { throw CollectionProblem(it) }
            if (ran.timedOut) {
                throw CollectionProblem(
                    "${repository.address} could not be cloned within ${timeout.readable()}: try again later, or install a smaller repository",
                )
            }
            if (!ran.ok) {
                throw CollectionProblem(
                    "${repository.address} could not be cloned (${said(ran.output, stage)}): only a public repository can be installed",
                )
            }
        }
    }

    companion object {
        /** How often a clone's files are measured against the collection's limits while git writes them. */
        private val WATCH_EVERY: Duration = Duration.ofMillis(250)

        /** A checkout writes a symbolic link as the plain file of its target, never as a link. */
        private val NO_LINKS = listOf("-c", "core.symlinks=false")

        private const val REPOSITORY = "The repository"
        private const val HEAD = "HEAD"
        private const val HOME = ".home"
        private const val SAID = 300

        /** A commit's id: SHA-1, or SHA-256 in a repository that uses it. */
        val COMMIT = Regex("^[0-9a-f]{40}(?:[0-9a-f]{24})?$")

        /** An empty HOME, and configuration home, for git in [stage]: no file of the server's user is read. */
        private fun homeIn(stage: File): Map<String, String> {
            val home = File(stage, HOME).apply { mkdirs() }.absolutePath
            return mapOf("HOME" to home, "XDG_CONFIG_HOME" to home)
        }

        /** What git said last, on one line: its error, without the progress before it, and without the folder of [stage]. */
        private fun said(
            output: String,
            stage: File,
        ): String =
            output
                .replace(stage.absolutePath, "the staging folder")
                .lines()
                .map { it.trim() }
                .lastOrNull { it.isNotEmpty() }
                ?.take(SAID)
                ?: "git said nothing"
    }
}
