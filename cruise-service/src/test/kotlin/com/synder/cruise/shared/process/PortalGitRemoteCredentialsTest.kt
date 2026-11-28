package com.synder.cruise.shared.process

import java.io.File
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * A remote's address keeps no credentials, and git is not sent elsewhere by the repository's configuration. A token in
 * `remote.origin.url` is taken by git before any credential helper: one left there — test-automation's clone of a project
 * on the servers, three more besides — made every push carry a dead token and fail with "Invalid username or token",
 * whatever token was saved. Real repositories, made by real git.
 */
class PortalGitRemoteCredentialsTest {
    @TempDir lateinit var base: File

    private fun git(
        dir: File,
        vararg args: String,
    ): String {
        val process = ProcessBuilder(listOf("git") + args).directory(dir).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(30, TimeUnit.SECONDS)) { "git ${args.joinToString(" ")} did not finish" }
        return output.trim()
    }

    private fun repo(): File = File(base, "web").apply { mkdirs() }.also { git(it, "init", "-q", "-b", "main") }

    @Test
    fun `the credentials of a remote's addresses go, the addresses stay`() {
        val web = repo()
        git(web, "remote", "add", "origin", "https://x-access-token:ghp_dead@github.com/acme/web.git")
        git(web, "config", "remote.origin.pushurl", "https://bot@github.com/acme/web.git")

        val removed = PortalGit.neutralize(web)

        assertThat(git(web, "config", "--get", "remote.origin.url")).isEqualTo("https://github.com/acme/web.git")
        assertThat(git(web, "config", "--get", "remote.origin.pushurl")).isEqualTo("https://github.com/acme/web.git")
        assertThat(removed).contains("remote.origin.url", "remote.origin.pushurl")
        assertThat(removed.joinToString()).doesNotContain("ghp_dead")
    }

    @Test
    fun `a rule that rewrites where git goes is removed, and named without the token in it`() {
        val web = repo()
        git(web, "remote", "add", "origin", "https://github.com/acme/web.git")
        git(web, "config", "url.https://x-access-token:ghp_dead@github.com/.insteadOf", "https://github.com/")
        git(web, "config", "url.https://elsewhere.example/.pushInsteadOf", "https://github.com/")

        val removed = PortalGit.neutralize(web)

        assertThat(git(web, "config", "--get-regexp", "^url\\.")).isEmpty()
        assertThat(git(web, "config", "--get", "remote.origin.url")).isEqualTo("https://github.com/acme/web.git")
        assertThat(removed.joinToString()).doesNotContain("ghp_dead").contains("://***@")
    }

    @Test
    fun `a clean remote is left exactly as it is`() {
        val web = repo()
        git(web, "remote", "add", "origin", "https://github.com/acme/web.git")

        assertThat(PortalGit.neutralize(web)).isEmpty()
        assertThat(git(web, "config", "--get", "remote.origin.url")).isEqualTo("https://github.com/acme/web.git")
    }

    @Test
    fun `an address loses its user and password and nothing else`() {
        assertThat(PortalGit.withoutCredentials("https://x-access-token:ghp_x@github.com/acme/web.git")).isEqualTo("https://github.com/acme/web.git")
        assertThat(PortalGit.withoutCredentials("https://bot@github.com/acme/web.git")).isEqualTo("https://github.com/acme/web.git")
        assertThat(PortalGit.withoutCredentials("https://github.com/acme/web.git")).isNull()
        assertThat(PortalGit.withoutCredentials("git@github.com:acme/web.git")).describedAs("an ssh address is no URL with credentials").isNull()
    }
}
