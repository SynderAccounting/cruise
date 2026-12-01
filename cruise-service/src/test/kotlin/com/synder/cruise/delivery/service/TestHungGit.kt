package com.synder.cruise.delivery.service

import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Makes [dir] a git repository on [branch] — one commit, [files] written in its working tree — whose index is a named pipe.
 * Every git command that reads the index (`add`, `status`, `commit`, `merge`) opens it and waits there for a writer that
 * never comes: a git that hangs, the way one stuck on a dead mount does. `rev-parse` reads no index and still answers.
 */
internal fun hungGitRepository(
    dir: File,
    branch: String,
    vararg files: String,
): File {
    setUpCommand(dir, "git", "init", "-q", "-b", branch)
    setUpCommand(dir, "git", "-c", "user.name=Test", "-c", "user.email=test@acme.example", "commit", "-q", "--allow-empty", "-m", "start")
    files.forEach { path -> File(dir, path).apply { parentFile.mkdirs() }.writeText("text\n") }
    val index = File(dir, ".git/index")
    index.delete()
    setUpCommand(dir, "mkfifo", index.absolutePath)
    return dir
}

/** A [GitExecutor] whose every command may run for [timeout] at most: `delivery.git-timeout-minutes` counts in minutes. */
internal fun gitExecutorTimingOutAfter(timeout: Duration): GitExecutor =
    object : GitExecutor() {
        override fun timeout(): Duration = timeout
    }

/** Runs [command] in [dir] for a test's setup, reading no git configuration of the machine; fails the test when it fails. */
private fun setUpCommand(
    dir: File,
    vararg command: String,
) {
    val process =
        ProcessBuilder(*command)
            .directory(dir)
            .redirectErrorStream(true)
            .also { it.environment() += mapOf("GIT_CONFIG_NOSYSTEM" to "1", "GIT_CONFIG_GLOBAL" to "/dev/null") }
            .start()
    val output = process.inputStream.bufferedReader().readText()
    check(process.waitFor(SET_UP_SECONDS, TimeUnit.SECONDS) && process.exitValue() == 0) { "${command.joinToString(" ")} failed: $output" }
}

private const val SET_UP_SECONDS = 30L
