package com.synder.cruise.delivery.service

import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The credential helper itself, run by a real shell as git runs it (`sh -c '<helper> "$@"' helper get`, the request on its
 * standard input): it hands the token to the hosts `GITHUB_TOKEN_HOSTS` lists alone, and to any host without the variable.
 */
class GitCredentialsHelperTest {
    private fun ask(
        host: String,
        hosts: String?,
    ): String {
        val snippet = GitCredentials.HELPER.removePrefix("!")
        val process =
            ProcessBuilder("sh", "-c", "$snippet \"$@\"", "helper", "get")
                .apply {
                    environment()["GITHUB_TOKEN"] = "ghp_secret"
                    if (hosts == null) environment().remove("GITHUB_TOKEN_HOSTS") else environment()["GITHUB_TOKEN_HOSTS"] = hosts
                }.start()
        process.outputStream.use { it.write("protocol=https\nhost=$host\npath=acme/web.git\n\n".toByteArray()) }
        process.waitFor(10, TimeUnit.SECONDS)
        return process.inputStream.bufferedReader().readText()
    }

    @Test
    fun `a listed host gets the token, in any case`() {
        assertThat(ask("github.com", "github.com api.github.com")).contains("username=x-access-token").contains("password=ghp_secret")
        assertThat(ask("GitHub.com", "github.com api.github.com")).contains("password=ghp_secret")
    }

    @Test
    fun `any other host gets nothing`() {
        assertThat(ask("git.acme.example", "github.com api.github.com")).isEmpty()
        assertThat(ask("github.com.acme.example", "github.com")).isEmpty()
    }

    @Test
    fun `without the variable every host is answered, as before`() {
        assertThat(ask("git.acme.example", null)).contains("password=ghp_secret")
    }
}
