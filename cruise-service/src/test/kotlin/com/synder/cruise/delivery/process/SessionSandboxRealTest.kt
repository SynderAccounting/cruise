package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.service.oomSacrificialCommand
import java.io.File
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * The sandbox for real — only where bwrap runs: a Linux with bwrap installed and user namespaces allowed. Anywhere else
 * (a Mac, a CI runner whose AppArmor holds user namespaces back) it is skipped; `scripts/check-session-sandbox.sh` is
 * what checks a server.
 */
class SessionSandboxRealTest {
    @TempDir lateinit var base: File

    private companion object {
        /**
         * What a run with every permission of its CLI might try on a project shown read-only — %1$s the project's directory,
         * %2$s its home, %3$s its temporary directory: each write, a remount, and a remount from a namespace of its own.
         */
        const val READ_ONLY_ATTEMPTS =
            "cat README; echo; (echo changed > README) 2>/dev/null || echo no-overwrite; touch new 2>/dev/null || echo no-new-file; " +
                "rm -f README 2>/dev/null; test -e README && echo no-delete; mkdir %1\$s/x 2>/dev/null || echo no-new-dir; " +
                "touch %2\$s/state && echo home-rw; touch /tmp/t && echo tmp-rw; touch %3\$s/t2 && echo tmpdir-rw; " +
                "(mount -o remount,rw %1\$s 2>/dev/null && echo REMOUNTED) || echo no-remount; " +
                "(unshare -Urm sh -c 'mount -o remount,rw %1\$s && echo NESTED-RW' 2>/dev/null | grep NESTED-RW) || echo no-nested-remount"
    }

    private fun status(): SandboxStatus {
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getString(anyString(), anyString())).thenAnswer { it.getArgument(1) }
        `when`(settings.reposBase(anyString())).thenReturn(base.path)
        return SandboxSelfCheck(settings).check()
    }

    private fun run(
        layout: SandboxLayout,
        script: String,
    ): Pair<Int, String> {
        val bwrap = requireNotNull(status().bwrap)
        val process =
            ProcessBuilder(oomSacrificialCommand(SessionSandbox.arguments(bwrap, layout, listOf("/bin/sh", "-c", script))))
                .directory(layout.workDir)
                .redirectErrorStream(true)
                .start()
        process.outputStream.close()
        val output = process.inputStream.bufferedReader().readText()
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue()
        return process.exitValue() to output
    }

    @Test
    fun `a project's sandbox shows its own directory alone, its own processes, a read-only system and the oom score`() {
        val status = status()
        assumeTrue(status.available, "bwrap cannot run here: ${status.reason}")
        val a = File(base, ".projects/a").apply { mkdirs() }
        File(base, ".projects/b/secret.txt").apply { parentFile.mkdirs() }.writeText("b's")
        File(base, "core/README").apply { parentFile.mkdirs() }.writeText("backend's")
        val temp = File(a, ".tmp/run").apply { mkdirs() }
        val layout =
            SandboxLayout(status.system, status.tools, reposBase = base, projectRoot = a, rootProject = false, temp = temp, workDir = a)

        val (exit, output) =
            run(
                layout,
                "test ! -e ${base.path}/.projects/b && echo no-b; test ! -e ${base.path}/core && echo no-core; " +
                    "touch /usr/x 2>/dev/null || echo usr-ro; touch ./mine && echo a-rw; touch /tmp/t && test -e ${temp.path}/t && echo tmp-own; " +
                    "echo pids=$(ls /proc | grep -c '^[0-9]'); cat /proc/self/oom_score_adj",
            )

        assertThat(exit).isEqualTo(0)
        assertThat(output.lines()).contains("no-b", "no-core", "usr-ro", "a-rw", "tmp-own", "800")
        assertThat(
            output
                .lines()
                .first { it.startsWith("pids=") }
                .removePrefix("pids=")
                .toInt(),
        ).isLessThan(10)
    }

    @Test
    fun `the seed project's sandbox shows the base, with every other project masked`() {
        val status = status()
        assumeTrue(status.available, "bwrap cannot run here: ${status.reason}")
        File(base, ".projects/b/secret.txt").apply { parentFile.mkdirs() }.writeText("b's")
        val core = File(base, "core").apply { mkdirs() }
        val temp = File(base, ".tmp/run").apply { mkdirs() }
        val layout =
            SandboxLayout(status.system, status.tools, reposBase = base, projectRoot = base, rootProject = true, temp = temp, workDir = core)

        val (exit, output) = run(layout, "ls -A ${base.path}/.projects | wc -l; touch ${base.path}/core/x && echo core-rw")

        assertThat(exit).isEqualTo(0)
        assertThat(output.lines().map { it.trim() }).contains("0", "core-rw")
        assertThat(File(base, ".projects/b/secret.txt")).hasContent("b's")
    }

    /**
     * A run that may change nothing of its project — a chat's turn on Codex or Gemini, whose CLI is started with every
     * permission: the kernel refuses each write in the project's directory, a remount, and a namespace of its own that
     * would undo it; the CLI's own files and the run's temporary directory are still written.
     */
    @Test
    fun `a read-only run changes nothing of its project, whatever it tries, and still writes its own files`() {
        val status = status()
        assumeTrue(status.available, "bwrap cannot run here: ${status.reason}")
        val a = File(base, ".projects/a").apply { mkdirs() }
        val repo = File(a, "repo").apply { mkdirs() }
        File(repo, "README").writeText("as it was")
        val home = File(a, ".home").apply { mkdirs() }
        val temp = File(a, ".tmp/run").apply { mkdirs() }
        val layout =
            SandboxLayout(
                status.system,
                status.tools,
                reposBase = base,
                projectRoot = a,
                rootProject = false,
                temp = temp,
                workDir = repo,
                noNestedUserns = status.noNestedUserns,
                readOnlyProject = true,
                keptWritable = listOf(home, temp),
            )

        val (exit, output) = run(layout, READ_ONLY_ATTEMPTS.format(a.path, home.path, temp.path))

        assertThat(exit).describedAs(output).isEqualTo(0)
        assertThat(output.lines())
            .contains(
                "as it was",
                "no-overwrite",
                "no-new-file",
                "no-delete",
                "no-new-dir",
                "home-rw",
                "tmp-rw",
                "tmpdir-rw",
                "no-remount",
                "no-nested-remount",
            ).doesNotContain("REMOUNTED", "NESTED-RW")
        assertThat(File(repo, "README")).hasContent("as it was")
        assertThat(repo.list()).containsExactly("README")
        assertThat(File(home, "state")).exists()
    }

    /** The same through the portal's own launcher path, for the project whose HOME is its directory: only its CLI's own directory is written. */
    @Test
    fun `the seed project's read-only run writes its CLI's directory alone`() {
        val status = status()
        assumeTrue(status.available, "bwrap cannot run here: ${status.reason}")
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getString(anyString(), anyString())).thenAnswer { it.getArgument(1) }
        `when`(settings.reposBase(anyString())).thenReturn(base.path)
        val selfCheck = mock(SandboxSelfCheck::class.java)
        `when`(selfCheck.status()).thenReturn(status)
        val claude = mock(com.synder.cruise.delivery.engine.ClaudeProcessEnvironment::class.java)
        val runs = ProjectAgentRuns(ProjectHome(settings) { null }, settings, selfCheck, claude)
        val core = File(base, "core").apply { mkdirs() }
        File(core, "README").writeText("as it was")
        File(base, ".projects/b/secret.txt").apply { parentFile.mkdirs() }.writeText("b's")
        // The seed project's HOME is the server's: here, the base itself.
        val environment = mutableMapOf("HOME" to base.path, "PATH" to System.getenv("PATH"))
        val run = runs.openAt(environment, base, base, rootProject = true, sandbox = status)
        try {
            val command =
                run.command(
                    listOf(
                        "/bin/sh",
                        "-c",
                        "(echo changed > README) 2>/dev/null || echo no-overwrite; touch ${base.path}/new 2>/dev/null || echo no-new-file; " +
                            "touch ${base.path}/.codex/session && echo cli-rw; touch /tmp/t && echo tmp-rw; ls -A ${base.path}/.projects | wc -l",
                    ),
                    environment,
                    core,
                    readOnly = ReadOnlyRun(listOf(".codex")),
                )
            val process = ProcessBuilder(command).directory(core).redirectErrorStream(true).start()
            process.outputStream.close()
            val output = process.inputStream.bufferedReader().readText()
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue()

            assertThat(output.lines().map { it.trim() }).describedAs(output).contains("no-overwrite", "no-new-file", "cli-rw", "tmp-rw", "0")
            assertThat(File(core, "README")).hasContent("as it was")
            assertThat(File(base, "new")).doesNotExist()
            assertThat(File(base, ".codex/session")).exists()
        } finally {
            run.close()
        }
    }

    /**
     * The portal's own deep check ([SandboxProbe]) for real: a run as a project and one as the seed project, through the launchers'
     * own environment and [ProjectAgentRuns] — every property passes where bwrap runs.
     */
    @Test
    fun `the deep check passes every property through the portal's own launcher path`() {
        val status = status()
        assumeTrue(status.available, "bwrap cannot run here: ${status.reason}")
        val settings = mock(DeliverySettingsResolver::class.java)
        `when`(settings.getString(anyString(), anyString())).thenAnswer { it.getArgument(1) }
        `when`(settings.reposBase(anyString())).thenReturn(base.path)
        val selfCheck = mock(SandboxSelfCheck::class.java)
        `when`(selfCheck.status()).thenReturn(status)
        val claude = mock(com.synder.cruise.delivery.engine.ClaudeProcessEnvironment::class.java)
        File(base, ".claude-cli/skills").mkdirs()
        `when`(claude.sharedDirs()).thenReturn(listOf(File(base, ".claude-cli/skills")))
        `when`(claude.seedFiles()).thenReturn(listOf(File(base, ".claude-cli/settings.json").apply { writeText("{}") }))
        val runs = ProjectAgentRuns(ProjectHome(settings) { null }, settings, selfCheck, claude)

        val report = SandboxProbe(runs, selfCheck, settings, claude).run(status)

        val expected = if (status.noNestedUserns) report.checks else report.checks.filterNot { it.name.startsWith("no user namespace") }
        assertThat(expected).allSatisfy { assertThat(it.passed).describedAs("${it.name}: ${it.detail}").isTrue() }
        assertThat(report.checks).hasSizeGreaterThan(14)
        assertThat(File(base, SandboxProbe.CHECK_DIR)).doesNotExist()
    }
}
