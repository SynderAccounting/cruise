package com.synder.cruise.delivery.service

import java.io.File
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Exercises the real `git clone` path against a local file:// remote (no token). */
class GitExecutorCloneTest {
    @TempDir
    lateinit var tmp: File

    private val git = GitExecutor()

    @Test
    fun `clone copies a local repo into the target dir`() {
        val src = File(tmp, "src")
        src.mkdirs()
        setupGit(src, "init", "-q")
        setupGit(src, "-c", "user.email=t@t", "-c", "user.name=t", "commit", "--allow-empty", "-m", "init")

        val target = File(tmp, "clones/repoA")
        val result = git.clone("file://${src.absolutePath}", target, token = null)

        assertTrue(result.ok, "clone failed: ${result.output}")
        assertTrue(File(target, ".git").exists(), "expected a .git dir in the clone")
    }

    private fun setupGit(
        dir: File,
        vararg args: String,
    ) {
        val p =
            ProcessBuilder(listOf("git") + args.toList())
                .directory(dir)
                .redirectErrorStream(true)
                .start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "setup git ${args.joinToString(" ")} failed: $out" }
    }
}
