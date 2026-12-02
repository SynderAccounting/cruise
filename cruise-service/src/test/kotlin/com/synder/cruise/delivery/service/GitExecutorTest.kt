package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import java.io.File
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class GitExecutorTest {
    private val git = GitExecutor()

    @Test
    fun `a token reaches git as a credential helper reading git's own environment`() {
        val env = GitCredentials.environment("tok123")

        assertEquals("tok123", env["GITHUB_TOKEN"])
        assertEquals("2", env["GIT_CONFIG_COUNT"])
        // An empty helper first: it drops whatever ~/.gitconfig configured, so the stored credential cannot win.
        assertEquals("credential.helper", env["GIT_CONFIG_KEY_0"])
        assertEquals("", env["GIT_CONFIG_VALUE_0"])
        assertEquals("credential.helper", env["GIT_CONFIG_KEY_1"])
        assertEquals(GitCredentials.HELPER, env["GIT_CONFIG_VALUE_1"])
        assertEquals("0", env["GIT_TERMINAL_PROMPT"])
        assertTrue(env.filterKeys { it != "GITHUB_TOKEN" }.values.none { "tok123" in it }, "only GITHUB_TOKEN carries it: $env")
    }

    @Test
    fun `no token hands git no credentials`() {
        assertTrue(GitCredentials.environment(null).isEmpty())
        assertTrue(GitCredentials.environment("   ").isEmpty())
    }

    /**
     * A process's command line is readable by every process on the host (/proc/<pid>/cmdline, `ps`) — a concurrent agent
     * session included. The alias asks `ps` for the command line of the git that runs it: the token must not be on it.
     */
    @Test
    fun `the token is not on the command line of the git that carries it`(
        @TempDir dir: File,
    ) {
        val result = git.run(dir, listOf("-c", "alias.cmdline=!ps -o args= -p \$PPID", "cmdline"), "tok-secret-123")

        assertTrue(result.ok, result.output)
        assertTrue(result.output.contains("git"), result.output)
        assertFalse(result.output.contains("Authorization"), result.output)
        assertFalse(result.output.contains("tok-secret-123"), result.output)
    }

    /** End to end through a real git: whatever in it asks for a GitHub credential is answered with the token. */
    @Test
    fun `git answers a credential request with the token, from the helper`(
        @TempDir dir: File,
    ) {
        val ask = "alias.ask=!printf 'protocol=https\\nhost=github.com\\n\\n' | git credential fill"

        val result = git.run(dir, listOf("-c", ask, "ask"), "tok123")

        assertTrue(result.ok, result.output)
        assertTrue(result.output.contains("username=x-access-token"), result.output)
        assertTrue(result.output.contains("password=tok123"), result.output)
    }

    @Test
    fun `scrub masks the authorization header`() {
        val scrubbed = git.scrub("remote: Authorization: Basic eHh4Onl5eXk= denied")
        assertTrue(scrubbed.contains("Authorization: Basic ***"))
        assertFalse(scrubbed.contains("eHh4"))
    }

    @Test
    fun `a command that ends in time answers with its output and exit code`(
        @TempDir dir: File,
    ) {
        val result = git.run(dir, listOf("--version"))

        assertTrue(result.ok)
        assertEquals(0, result.exitCode)
        assertTrue(result.output.startsWith("git version"), result.output)
    }

    /**
     * A fetch that hangs used to hold a phase start forever: nothing ever gave up on it. The shell alias stands in for it —
     * git runs it in a child process, so the test also shows the whole process tree goes, not just git.
     */
    @Test
    fun `a command that outlives its timeout is killed, child processes included, and reported as failed`(
        @TempDir dir: File,
    ) {
        val started = System.nanoTime()

        val result = git.run(dir, listOf("-c", "alias.hang=!echo fetching; sleep 30", "hang"), Duration.ofMillis(500))

        val tookMs = Duration.ofNanos(System.nanoTime() - started).toMillis()
        assertTrue(tookMs < 10_000, "gave up after the timeout rather than waiting for the command (${tookMs}ms)")
        assertFalse(result.ok)
        assertTrue(result.timedOut)
        assertTrue(result.output.contains("git hang timed out after"), result.output)
    }

    /**
     * A clone can fill the disk long before its time limit. A watch looks at what the command wrote while it runs: the first
     * reason it gives stops the command and every process it started, and the answer carries the reason.
     */
    @Test
    fun `a command its watch objects to is stopped while it runs, with the watch's reason`(
        @TempDir dir: File,
    ) {
        val started = System.nanoTime()
        val watch = ProcessWatch(Duration.ofMillis(50)) { if (dir.list().orEmpty().size > 20) "it wrote more than 20 files" else null }

        val result =
            git.run(
                dir,
                listOf("-c", "alias.grow=!i=0; while true; do i=\$((i+1)); : > file-\$i; sleep 0.01; done", "grow"),
                Duration.ofSeconds(30),
                watch = watch,
            )

        val tookMs = Duration.ofNanos(System.nanoTime() - started).toMillis()
        assertTrue(tookMs < 10_000, "stopped by its watch, not at its time limit (${tookMs}ms)")
        assertFalse(result.ok)
        assertFalse(result.timedOut)
        assertEquals("it wrote more than 20 files", result.stoppedBy)
        assertTrue(result.output.startsWith("git grow was stopped in ${dir.absolutePath}: it wrote more than 20 files"), result.output)
        val written = dir.list().orEmpty().size
        Thread.sleep(300)
        assertEquals(written, dir.list().orEmpty().size, "nothing writes once it is stopped")
    }

    @Test
    fun `a command its watch never objects to ends as it would without one`(
        @TempDir dir: File,
    ) {
        val result = git.run(dir, listOf("--version"), Duration.ofSeconds(30), watch = ProcessWatch(Duration.ofMillis(10)) { null })

        assertTrue(result.ok, result.output)
        assertEquals(null, result.stoppedBy)
        assertTrue(result.output.startsWith("git version"), result.output)
    }

    /**
     * A git killed mid-command can leave index.lock, a ref's .lock or a locked worktree behind, and the next command in that
     * repository fails on it. The portal deletes none of them — a lock held by a git still running is not stale — so the
     * message has to say where to look, and what for.
     */
    @Test
    fun `a command stopped at its time limit names the repository and the locks it may have left`(
        @TempDir dir: File,
    ) {
        val result = git.run(dir, listOf("-c", "alias.hang=!sleep 30", "hang"), Duration.ofMillis(300))

        assertFalse(result.ok)
        assertTrue(result.output.startsWith("git hang timed out after 300 ms in ${dir.absolutePath} and was stopped"), result.output)
        assertTrue(result.output.contains("index.lock"), result.output)
        assertTrue(result.output.contains("git worktree unlock"), result.output)
        assertTrue(result.output.length < 500, "it fits the refresh's error column: ${result.output.length}")
    }

    @Test
    fun `the timeout is the delivery setting, 15 minutes when nothing is set`() {
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getLong(DeliverySettingKeys.GIT_TIMEOUT_MINUTES, 15)).thenReturn(4)

        assertEquals(Duration.ofMinutes(4), GitExecutor(settings).timeout())
        assertEquals(Duration.ofMinutes(15), GitExecutor().timeout())
    }

    /** Zero would stop every git command the moment it started. */
    @Test
    fun `a timeout of zero or less counts as unset`() {
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getLong(DeliverySettingKeys.GIT_TIMEOUT_MINUTES, 15)).thenReturn(0)

        assertEquals(Duration.ofMinutes(15), GitExecutor(settings).timeout())
    }
}
