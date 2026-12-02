package com.synder.cruise.skills

import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * "GitHub" for the skills' integration tests: git repositories on disk under [root], one folder per repository name, which
 * the portal's clones are pointed at.
 */
class GitHubOnDisk(
    private val root: File,
) {
    /** Where git clones repository [repo] from. */
    fun addressOf(repo: String): String = "file://${File(root, repo).absolutePath}"

    /** A repository [name] with [files] in one commit; the commit's id. */
    fun repository(
        name: String,
        files: Map<String, String>,
    ): String {
        val dir = File(root, name).apply { mkdirs() }
        git(dir, "init", "-q", "-b", "main")
        return commit(name, add = files)
    }

    /** A commit of repository [name] adding [add] and deleting the files or folders [remove]; its id. */
    fun commit(
        name: String,
        add: Map<String, String> = emptyMap(),
        remove: List<String> = emptyList(),
    ): String {
        val dir = File(root, name)
        remove.forEach { File(dir, it).deleteRecursively() }
        add.forEach { (path, text) ->
            File(dir, path).apply { parentFile.mkdirs() }.writeText(text)
            if (text.startsWith("#!")) File(dir, path).setExecutable(true)
        }
        git(dir, "add", "-A")
        git(dir, "-c", "user.name=Test", "-c", "user.email=test@acme.example", "commit", "-q", "-m", "skills ${Instant.now()}")
        return git(dir, "rev-parse", "HEAD").trim()
    }

    /** Tags repository [name]'s head [tag]. */
    fun tag(
        name: String,
        tag: String,
    ) {
        git(File(root, name), "tag", tag)
    }

    /** "garrytan/gstack": investigate, qa (a script), plain (no description) and a setup script; its commit. */
    fun gstack(): String =
        repository(
            "gstack",
            mapOf(
                "investigate/SKILL.md" to skillText("investigate"),
                "qa/SKILL.md" to skillText("qa"),
                "qa/bin/run" to "#!/bin/sh\n",
                "plain/SKILL.md" to "---\nname: plain\n---\n",
                "setup" to "#!/bin/sh\n",
            ),
        )

    private fun git(
        dir: File,
        vararg args: String,
    ): String {
        val process =
            ProcessBuilder(listOf("git") + args)
                .directory(dir)
                .redirectErrorStream(true)
                .apply { environment()["GIT_CONFIG_NOSYSTEM"] = "1" }
                .apply { environment()["GIT_CONFIG_GLOBAL"] = "/dev/null" }
                .start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0) { "git ${args.joinToString(" ")} failed: $output" }
        return output
    }

    companion object {
        /** A `SKILL.md` naming skill [name], with a description. */
        fun skillText(name: String) = "---\nname: $name\ndescription: What $name does.\n---\n# $name\n"
    }
}
