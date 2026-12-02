package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.delivery.service.LocalSessionRefused
import com.synder.cruise.delivery.service.oomSacrificialCommand
import com.synder.cruise.tenancy.Tenant
import java.io.File
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/**
 * A run opened for a project: its directories made, its environment pointed at them, gone once it is closed — and, while
 * the session sandbox is on, its command in the sandbox, or no run at all where the sandbox cannot run (fail-closed).
 */
class ProjectAgentRunsTest {
    @TempDir lateinit var base: File

    private val settings = mock(DeliverySettingsResolver::class.java)
    private val selfCheck = mock(SandboxSelfCheck::class.java)
    private val claude = mock(ClaudeProcessEnvironment::class.java)

    private val available =
        SandboxStatus(
            available = true,
            reason = null,
            bwrap = "/usr/bin/bwrap",
            version = "bubblewrap 0.12.0",
            system = listOf(SystemPath.Directory("/usr"), SystemPath.Link("/bin", "usr/bin"), SystemPath.Directory("/etc")),
            tools = listOf(File("/opt/node")),
        )

    /** What a project's run opens of its organization's skills: none unless a test gives some, and how many runs let go of them. */
    private var opened = OpenedSkills.NONE
    private var released = 0

    private fun runs(
        storageKey: String,
        sandbox: String = "off",
        status: SandboxStatus = available,
    ): ProjectAgentRuns {
        val root = if (storageKey.isEmpty()) base else File(base, ".projects/$storageKey")
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(root.path)
        `when`(settings.getString(DeliverySettingKeys.SESSION_SANDBOX, "off")).thenReturn(sandbox)
        `when`(settings.reposBase(anyString())).thenReturn(base.path)
        `when`(selfCheck.status()).thenReturn(status)
        `when`(claude.sharedDirs()).thenReturn(listOf(File(base, ".claude-cli/skills")))
        val tenant = Tenant(UUID.randomUUID(), UUID.randomUUID(), storageKey)
        return ProjectAgentRuns(ProjectHome(settings) { tenant }, settings, selfCheck, claude) { _, _ -> OpenedSkills(opened.mounts) { released++ } }
    }

    /**
     * A run that must be confined — one the sandbox holds to reading — goes into the sandbox with the sessions' switch off:
     * the switch says whether every session is confined, and what the self-check found says whether one can be.
     */
    @Test
    fun `a confined run is sandboxed with the switch off, read-only where it asks, and a session's is not`() {
        val runs = runs("acme-web", sandbox = "off")
        val environment = mutableMapOf<String, String>()

        assertThat(runs.sandboxed()).isFalse()
        assertThat(runs.confinedRefusal()).isNull()
        val run = runs.openConfined(environment)
        try {
            val root = File(base, ".projects/acme-web").absoluteFile
            val command = run.command(listOf("gemini", "-p", "x"), environment, root, readOnly = ReadOnlyRun(listOf(".gemini")))

            assertThat(run.sandboxed).isTrue()
            assertThat(command.windowed(3)).contains(
                listOf("--ro-bind", root.path, root.path),
                listOf("--bind", File(root, ".home").path, File(root, ".home").path),
            )
            assertThat(command.windowed(3)).doesNotContain(listOf("--bind", root.path, root.path))
            assertThat(command.takeLast(3)).containsExactly("gemini", "-p", "x")
        } finally {
            run.close()
        }
        assertThat(runs.open(mutableMapOf()).also { it.close() }.sandboxed).describedAs("a session's run follows the switch").isFalse()
    }

    @Test
    fun `where the sandbox cannot run, a confined run is refused with what the server lacks`() {
        val runs = runs("acme-web", sandbox = "off", status = SandboxStatus(available = false, reason = "bwrap is not installed"))

        assertThat(runs.confinedRefusal()).isEqualTo("the session sandbox cannot run on this server: bwrap is not installed")
        assertThatThrownBy { runs.openConfined(mutableMapOf()) }
            .isInstanceOf(LocalSessionRefused::class.java)
            .hasMessage("the session sandbox cannot run on this server: bwrap is not installed")
        assertThat(File(base, ".projects/acme-web/.tmp").list().orEmpty()).isEmpty()
    }

    /** A read-only run that was opened outside any sandbox is refused: nothing else would hold it to reading. */
    @Test
    fun `a read-only run outside the sandbox is refused, never started`() {
        val environment = mutableMapOf<String, String>()
        val run = runs("acme-web", sandbox = "off").open(environment)
        try {
            assertThatThrownBy { run.command(listOf("gemini"), environment, base, readOnly = ReadOnlyRun(listOf(".gemini"))) }
                .isInstanceOf(LocalSessionRefused::class.java)
                .hasMessage(AgentRun.READ_ONLY_NEEDS_SANDBOX)
        } finally {
            run.close()
        }
    }

    @Test
    fun `a project's run has a temporary directory of its own as TMPDIR, deleted when it is closed`() {
        val environment = mutableMapOf<String, String>()

        val run = runs("acme-web").open(environment)

        val temp = requireNotNull(run.temp)
        assertThat(temp).isDirectory()
        assertThat(temp.parentFile).isEqualTo(File(base, ".projects/acme-web/.tmp"))
        assertThat(environment["TMPDIR"]).isEqualTo(temp.absolutePath)
        assertThat(environment["HOME"]).isEqualTo(File(base, ".projects/acme-web/.home").absolutePath)
        assertThat(run.sandboxed).isFalse()
        assertThat(run.command(listOf("claude", "-p", "x"), environment, temp)).isEqualTo(oomSacrificialCommand(listOf("claude", "-p", "x")))
        verify(selfCheck, never()).status()

        run.close()
        run.close()

        assertThat(temp).doesNotExist()
    }

    @Test
    fun `the seed project's run outside the sandbox makes no temporary directory and keeps its HOME`() {
        val environment = mutableMapOf("HOME" to base.absolutePath)

        val run = runs("").open(environment)

        assertThat(run.temp).isNull()
        assertThat(environment).doesNotContainKey("TMPDIR")
        assertThat(environment["HOME"]).isEqualTo(base.absolutePath)
        assertThat(File(base, ".tmp")).doesNotExist()
        run.close()
    }

    @Test
    fun `with the sandbox on, a project's run goes into it - its own directory, the server's skills read-only, its tmp as tmp`() {
        val environment = mutableMapOf("GRADLE_OPTS" to "-Xmx64m")
        val root = File(base, ".projects/acme-web").absoluteFile
        val worktree = File(root, ".worktrees/ACME-1/web")

        val run = runs("acme-web", sandbox = "on").open(environment)
        val command = run.command(listOf("claude", "-p", "x"), environment, worktree, listOf(File(root, ".sources/ACME-1")))

        val temp = requireNotNull(run.temp).absolutePath
        assertThat(run.sandboxed).isTrue()
        assertThat(environment["TMPDIR"]).isEqualTo(temp)
        assertThat(environment["GRADLE_OPTS"]).isEqualTo("-Xmx64m -Dorg.gradle.daemon.registry.base=$temp/gradle-daemons")
        assertThat(command.subList(0, 4)).isEqualTo(oomSacrificialCommand(emptyList()))
        assertThat(command.drop(4)).isEqualTo(
            listOf("/usr/bin/bwrap") + SessionSandbox.ISOLATION +
                listOf(
                    "--ro-bind",
                    "/usr",
                    "/usr",
                    "--symlink",
                    "usr/bin",
                    "/bin",
                    "--ro-bind",
                    "/etc",
                    "/etc",
                    "--ro-bind",
                    "/opt/node",
                    "/opt/node",
                    "--dev",
                    "/dev",
                    "--proc",
                    "/proc",
                    "--bind",
                    temp,
                    "/tmp",
                    "--bind",
                    root.path,
                    root.path,
                    "--ro-bind",
                    "${base.absolutePath}/.claude-cli/skills",
                    "${base.absolutePath}/.claude-cli/skills",
                    "--chdir",
                    worktree.path,
                    "--",
                    "claude",
                    "-p",
                    "x",
                ),
        )
    }

    /**
     * A project's skills link into its organization's library, and its sandbox shows read-only the collections they lead to,
     * each as the revision the run opened with at the collection's link — those alone, never the library whole — held until
     * the run closes; the seed project's run, whose Claude directory is the server's, gets none.
     */
    @Test
    fun `with the sandbox on, a project's run shows its collections at the revisions it opened with, and the seed project's run none`() {
        val library = File(base, ".projects/.org-acme/.cruise-skills").absoluteFile
        val link = File(library, "8d3e7c1a-0000-4000-8000-000000000001")
        val revision = File(library, "8d3e7c1a-0000-4000-8000-000000000001.a1b2c3d4e5f6")
        opened = OpenedSkills(listOf(ReadOnlyMount(revision, link))) {}
        val environment = mutableMapOf<String, String>()
        val root = File(base, ".projects/acme-web").absoluteFile

        val run = runs("acme-web", sandbox = "on").open(environment)
        val command = run.command(listOf("claude"), environment, root)

        assertThat(command.windowed(3)).contains(listOf("--ro-bind", revision.path, link.path))
        assertThat(command.windowed(3)).doesNotContain(listOf("--bind", revision.path, link.path))
        assertThat(command).describedAs("the library itself is not shown").doesNotContain(library.path)
        assertThat(released).isZero()
        run.close()
        run.close()
        assertThat(released).describedAs("let go of once, when the run closes").isEqualTo(1)
        val seed = runs("", sandbox = "on").open(mutableMapOf())
        assertThat(seed.command(listOf("claude"), mutableMapOf(), File(base, "core")).joinToString(" ")).doesNotContain(library.path)
        seed.close()
        assertThat(released).describedAs("the seed project's run opens none").isEqualTo(1)
    }

    @Test
    fun `with the sandbox on, the seed project's run sees the base with every other project masked, and gets a TMPDIR`() {
        val environment = mutableMapOf("HOME" to base.absolutePath, "CLAUDE_CONFIG_DIR" to "${base.absolutePath}/.claude-cli")

        val run = runs("", sandbox = "on").open(environment)
        val command = run.command(listOf("claude"), environment, File(base, "core"))

        val temp = requireNotNull(run.temp)
        assertThat(temp.parentFile).isEqualTo(File(base, ".tmp"))
        assertThat(environment["TMPDIR"]).isEqualTo(temp.absolutePath)
        assertThat(environment["HOME"]).describedAs("Backend's HOME stays the base").isEqualTo(base.absolutePath)
        val tail = command.drop(command.indexOf("--bind"))
        assertThat(tail).isEqualTo(
            listOf(
                "--bind",
                temp.absolutePath,
                "/tmp",
                "--bind",
                base.absolutePath,
                base.absolutePath,
                "--tmpfs",
                "${base.absolutePath}/.projects",
                "--ro-bind",
                "${base.absolutePath}/.claude-cli/skills",
                "${base.absolutePath}/.claude-cli/skills",
                "--chdir",
                File(base, "core").absolutePath,
                "--",
                "claude",
            ),
        )
    }

    /** On is fail-closed: where bwrap cannot run, no run starts — never one outside the sandbox — and nothing is left. */
    @Test
    fun `with the sandbox on and unable to run here, every run is refused with bwrap's reason and nothing is made`() {
        val broken = SandboxStatus(available = false, reason = "bwrap: No permissions to create a new namespace (exit code 1)")
        val runs = runs("acme-web", sandbox = "on", status = broken)

        val refusal = runs.refusal()

        assertThat(refusal).startsWith("The session sandbox is on, but it cannot run on this server: bwrap: No permissions")
        assertThatThrownBy { runs.open(mutableMapOf()) }.isInstanceOf(LocalSessionRefused::class.java).hasMessage(refusal)
        assertThat(File(base, ".projects/acme-web/.tmp")).doesNotExist()
    }

    @Test
    fun `with the sandbox off nothing is refused, whatever the self-check found`() {
        val runs = runs("acme-web", status = SandboxStatus(available = false, reason = "bwrap is not installed"))

        assertThat(runs.refusal()).isNull()
        assertThat(runs.open(mutableMapOf()).sandboxed).isFalse()
    }
}
