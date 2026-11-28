package com.synder.cruise.delivery.process

import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * The one bwrap command line of every sandboxed run: the namespaces first, the system read-only, a /dev and
 * a /proc of the run's own, its temporary directory as /tmp, the project's directory writable — the seed project's with every other
 * project masked — the working directory, and the command last. Never an environment variable on the command line.
 */
class SessionSandboxTest {
    private val system = listOf(SystemPath.Directory("/usr"), SystemPath.Directory("/lib"), SystemPath.Link("/bin", "usr/bin"))
    private val base = File("/home/cruise/repos")
    private val acme = File(base, ".projects/acme-web")

    private fun layout(
        rootProject: Boolean,
        workDir: File = if (rootProject) File(base, "core") else File(acme, "web"),
        readDirs: List<File> = emptyList(),
        writable: List<File> = emptyList(),
    ) = SandboxLayout(
        system = system,
        tools = listOf(File("/opt/node")),
        reposBase = base,
        projectRoot = if (rootProject) base else acme,
        rootProject = rootProject,
        temp = File(if (rootProject) base else acme, ".tmp/run-1"),
        shared = if (rootProject) emptyList() else listOf(File(base, ".claude-cli/skills")),
        workDir = workDir,
        readDirs = readDirs,
        writable = writable,
        scratch = listOf(File("/tmp")),
    )

    @Test
    fun `another organization's project sees its own directory, the server's skills read-only, and nothing else of the base`() {
        val arguments = SessionSandbox.arguments("/usr/bin/bwrap", layout(rootProject = false), listOf("claude", "-p", "a prompt"))

        assertThat(arguments).containsExactly(
            "/usr/bin/bwrap",
            "--unshare-user",
            "--unshare-pid",
            "--unshare-ipc",
            "--unshare-uts",
            "--die-with-parent",
            "--new-session",
            "--ro-bind",
            "/usr",
            "/usr",
            "--ro-bind",
            "/lib",
            "/lib",
            "--symlink",
            "usr/bin",
            "/bin",
            "--ro-bind",
            "/opt/node",
            "/opt/node",
            "--dev",
            "/dev",
            "--proc",
            "/proc",
            "--bind",
            "/home/cruise/repos/.projects/acme-web/.tmp/run-1",
            "/tmp",
            "--bind",
            "/home/cruise/repos/.projects/acme-web",
            "/home/cruise/repos/.projects/acme-web",
            "--ro-bind",
            "/home/cruise/repos/.claude-cli/skills",
            "/home/cruise/repos/.claude-cli/skills",
            "--chdir",
            "/home/cruise/repos/.projects/acme-web/web",
            "--",
            "claude",
            "-p",
            "a prompt",
        )
    }

    @Test
    fun `the seed project sees the base with an empty tmpfs over every other project's directory`() {
        val arguments = SessionSandbox.arguments("bwrap", layout(rootProject = true), listOf("claude"))

        assertThat(arguments.subList(arguments.indexOf("--dev"), arguments.size)).containsExactly(
            "--dev",
            "/dev",
            "--proc",
            "/proc",
            "--bind",
            "/home/cruise/repos/.tmp/run-1",
            "/tmp",
            "--bind",
            "/home/cruise/repos",
            "/home/cruise/repos",
            "--tmpfs",
            "/home/cruise/repos/.projects",
            "--chdir",
            "/home/cruise/repos/core",
            "--",
            "claude",
        )
        assertThat(arguments).doesNotContain("/home/cruise/repos/.claude-cli/skills")
    }

    @Test
    fun `what nothing shows yet is mounted writable - the seed project's own directories, the run's own - and the rest is not again`() {
        val arguments =
            SessionSandbox.arguments(
                "bwrap",
                layout(
                    rootProject = true,
                    workDir = File("/tmp/document-summary-1"),
                    readDirs = listOf(File(base, ".sources/ACME-1")),
                    writable = listOf(base, File("/srv/claude"), File("/"), File("/home/cruise")),
                ),
                listOf("claude"),
            )

        val tail = arguments.subList(arguments.indexOf("--tmpfs") + 2, arguments.size)
        assertThat(tail).containsExactly(
            "--bind",
            "/srv/claude",
            "/srv/claude",
            "--bind",
            "/tmp/document-summary-1",
            "/tmp/document-summary-1",
            "--chdir",
            "/tmp/document-summary-1",
            "--",
            "claude",
        )
    }

    /** A layout of another organization's project: its own directory, under the base's projects. */
    private fun ofProject(
        workDir: File = File(acme, "web"),
        readDirs: List<File> = emptyList(),
    ) = layout(false, workDir, readDirs)

    /** A layout of the project whose directory is the base. */
    private fun ofTheBase(
        workDir: File = File(base, "core"),
        readDirs: List<File> = emptyList(),
    ) = layout(true, workDir, readDirs)

    /**
     * The second line behind the checks that keep a foreign path from being named at all: whatever a launcher hands the
     * sandbox, a run is shown its own project and nothing else of the server.
     */
    @Test
    fun `a run reads inside its own project only - another project's directory, the seed project's, the server's are refused`() {
        val strangers =
            listOf(
                File(base, ".projects/globex-web/core"),
                File(base, "core"),
                File(base, ".projects/acme-web/../globex-web/core"),
                File("/srv/snapshots/ACME-1"),
                File("/etc"),
                File("/app"),
                base,
            )
        for (stranger in strangers) {
            assertThatThrownBy {
                SessionSandbox.arguments(
                    "bwrap",
                    ofProject(readDirs = listOf(File(acme, "api"), stranger)),
                    listOf("claude"),
                )
            }.describedAs(stranger.path)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageStartingWith("A sandboxed run reads inside its project's directory only: ")
                .hasMessageEndingWith(" is outside it")
        }
        // Its own directories are its to read, and need no mount: the project's directory shows them.
        val own =
            SessionSandbox.arguments(
                "bwrap",
                ofProject(readDirs = listOf(File(acme, "api"), File(acme, ".sources/ACME-1"))),
                listOf("claude"),
            )
        assertThat(own).doesNotContain("${acme.path}/api", "${acme.path}/.sources/ACME-1")
    }

    @Test
    fun `the seed project reads its own directory, and no other project's under it`() {
        assertThatThrownBy { SessionSandbox.arguments("bwrap", ofTheBase(readDirs = listOf(File(acme, "web"))), listOf("claude")) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("A sandboxed run reads inside its project's directory only: ${acme.path}/web is outside it")
        assertThatThrownBy { SessionSandbox.arguments("bwrap", ofTheBase(workDir = File(acme, "web")), listOf("claude")) }
            .hasMessage("A sandboxed run starts inside its project's directory: ${acme.path}/web is outside it")
    }

    @Test
    fun `a run starts in its project, or in a directory the portal made for it - nowhere else`() {
        for (outside in listOf(File(base, ".projects/globex-web/core"), File(base, "core"), File("/srv/work"), File("/"), File("/tmpx/run"))) {
            assertThatThrownBy { SessionSandbox.arguments("bwrap", ofProject(workDir = outside), listOf("claude")) }
                .describedAs(outside.path)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessage("A sandboxed run starts inside its project's directory: ${outside.path} is outside it")
        }
        val made = SessionSandbox.arguments("bwrap", ofProject(workDir = File("/tmp/document-summary-1")), listOf("claude"))
        assertThat(made).containsSequence("--bind", "/tmp/document-summary-1", "/tmp/document-summary-1", "--chdir", "/tmp/document-summary-1")
    }

    @Test
    fun `the environment never travels on the command line, and the portal's jar, the homes and the host's proc are never mounted`() {
        val arguments = SessionSandbox.arguments("bwrap", layout(rootProject = false), listOf("claude"))

        assertThat(arguments).doesNotContain("--setenv", "--clearenv", "--unsetenv", "--unshare-net", "--share-net")
        assertThat(arguments.windowed(3).filter { it[0] in setOf("--bind", "--ro-bind") }.map { it[1] })
            .noneMatch { it == "/app" || it == "/home" || it == "/root" || it == "/proc" || it == "/" }
    }

    @Test
    fun `a path is covered by the mount it is in, not by one that merely starts the same`() {
        assertThat(SessionSandbox.covered("/usr/lib/jvm", listOf("/usr"))).isTrue()
        assertThat(SessionSandbox.covered("/usr", listOf("/usr"))).isTrue()
        assertThat(SessionSandbox.covered("/usrlocal", listOf("/usr"))).isFalse()
        assertThat(SessionSandbox.covered("/anything", listOf("/"))).isTrue()
    }

    /**
     * The seed project's base is writable, and it holds the server's Claude skills, agents, commands and seed files every other
     * project's sandbox reads: mounted read-only over it, after everything writable — a writable directory of the seed project's that
     * holds them (its Claude config outside the base) does not make them writable again.
     */
    @Test
    fun `the seed project's shared Claude files are read-only over everything writable, mounted last`() {
        val shared = listOf(File("/srv/claude/skills"), File("/srv/claude/settings.json"))
        val arguments =
            SessionSandbox.arguments(
                "bwrap",
                layout(rootProject = true, writable = listOf(File("/srv/claude"))).copy(shared = shared),
                listOf("claude"),
            )

        assertThat(arguments.subList(arguments.indexOf("--tmpfs") + 2, arguments.size)).containsExactly(
            "--bind",
            "/srv/claude",
            "/srv/claude",
            "--ro-bind",
            "/srv/claude/skills",
            "/srv/claude/skills",
            "--ro-bind",
            "/srv/claude/settings.json",
            "/srv/claude/settings.json",
            "--chdir",
            "/home/cruise/repos/core",
            "--",
            "claude",
        )
    }

    /**
     * A run that may change nothing of its project — a chat's turn on an engine whose CLI is started with every permission:
     * the project's directory is read-only, and only what the run keeps for itself is mounted writable over it.
     */
    @Test
    fun `a read-only run's project is mounted read-only, with its CLI's own files and its tmp writable over it`() {
        val home = File(acme, ".home")
        val temp = File(acme, ".tmp/run-1")
        val arguments =
            SessionSandbox.arguments(
                "bwrap",
                layout(rootProject = false).copy(readOnlyProject = true, keptWritable = listOf(home, temp)),
                listOf("codex", "exec"),
            )

        val project = arguments.indexOf(acme.path)
        assertThat(arguments.subList(project - 1, project + 2)).containsExactly("--ro-bind", acme.path, acme.path)
        assertThat(arguments.windowed(3)).doesNotContain(listOf("--bind", acme.path, acme.path))
        assertThat(arguments.windowed(3)).contains(listOf("--bind", home.path, home.path), listOf("--bind", temp.path, temp.path))
        // Over the read-only project, so after it; and the working directory, inside the project, gets no mount of its own.
        assertThat(arguments.indexOf(home.path)).isGreaterThan(project)
        assertThat(arguments.windowed(3)).doesNotContain(listOf("--bind", "${acme.path}/web", "${acme.path}/web"))
        assertThat(arguments.takeLast(3)).containsExactly("--", "codex", "exec")
    }

    @Test
    fun `the seed project's read-only run sees the whole base read-only`() {
        val state = File(base, ".gemini")
        val arguments =
            SessionSandbox.arguments("bwrap", layout(rootProject = true).copy(readOnlyProject = true, keptWritable = listOf(state)), listOf("gemini"))

        assertThat(arguments.windowed(3)).contains(listOf("--ro-bind", base.path, base.path), listOf("--bind", state.path, state.path))
        assertThat(arguments.windowed(3)).doesNotContain(listOf("--bind", base.path, base.path))
    }

    /** What stays writable is the run's own: never the project's directory itself, the base, or the system. */
    @Test
    fun `a read-only run cannot keep its project, the base or the system writable`() {
        for (dir in listOf(acme, base, File("/"), File("/usr"))) {
            assertThatThrownBy {
                SessionSandbox.arguments(
                    "bwrap",
                    layout(rootProject = false).copy(readOnlyProject = true, keptWritable = listOf(dir)),
                    listOf("codex"),
                )
            }.describedAs(dir.path)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("never its project's or the system's")
        }
    }

    @Test
    fun `no user namespace inside, where bwrap can forbid one`() {
        val forbidding = SessionSandbox.arguments("bwrap", layout(rootProject = false).copy(noNestedUserns = true), listOf("claude"))
        val older = SessionSandbox.arguments("bwrap", layout(rootProject = false), listOf("claude"))

        assertThat(forbidding.subList(1, 9)).containsExactlyElementsOf(SessionSandbox.ISOLATION + SessionSandbox.NO_NESTED_USERNS)
        assertThat(older).doesNotContain("--disable-userns", "--assert-userns-disabled")
    }
}
