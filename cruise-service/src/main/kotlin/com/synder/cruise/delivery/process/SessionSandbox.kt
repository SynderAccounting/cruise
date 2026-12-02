package com.synder.cruise.delivery.process

import java.io.File

/**
 * The bwrap command line every sandboxed agent run starts with; one builder for all launchers.
 *
 * - New user, PID, IPC and UTS namespaces, so the run sees only its own processes and they all die with the first one
 *   or when the portal stops it (`--die-with-parent`, a build's Gradle daemon included). `--new-session`, so nothing
 *   can push input into the portal's terminal. No nested user namespace where bwrap can forbid one
 *   ([NO_NESTED_USERNS]). The network stays the container's (git, gh, npm and the model API need it), so the portal's
 *   own port, the database host and a cloud metadata address stay reachable until a network step closes them.
 * - An empty root with the system read-only ([SandboxLayout.system], [SandboxLayout.tools]); never `/app` (the
 *   portal's jar), `/home`, `/root` or the container's `/proc`.
 * - `/tmp` is the run's temporary directory on disk: a tmpfs would hold a build's files in memory the portal shares.
 * - The project's directory writable at its own path. The root project's is the base, with an empty tmpfs over
 *   `.projects/` (where every other project lives) and the server's Claude files read-only over it. Any other project
 *   sees its own directory alone, plus the skills, agents and commands its `.claude-cli` links to, read-only: the
 *   server's, and the collections of its own organization's library its phases use, under `.projects/`, each as the
 *   revision the run opened with ([SandboxLayout.skills]) — never another organization's.
 * - For a run that may change nothing ([SandboxLayout.readOnlyProject]) the directory is read-only with only
 *   [SandboxLayout.keptWritable] writable over it; the run holds no capability to undo that mount, and a namespace of
 *   its own would find it locked read-only.
 * - The environment is the one the launcher built ([com.synder.cruise.shared.process.ChildProcesses], minus the
 *   portal's secrets, plus the run's credentials). bwrap passes it on and adds nothing, so no `--setenv` puts a token
 *   on a command line, which `ps` shows to anyone.
 */
object SessionSandbox {
    val ISOLATION: List<String> =
        listOf("--unshare-user", "--unshare-pid", "--unshare-ipc", "--unshare-uts", "--die-with-parent", "--new-session")

    /** Forbids a nested user namespace, so an agent cannot undo the sandbox with one (bubblewrap 0.8+; see [SandboxSelfCheck]). */
    val NO_NESTED_USERNS: List<String> = listOf("--disable-userns", "--assert-userns-disabled")

    const val PROJECTS_DIR = ".projects"

    fun arguments(
        bwrap: String,
        layout: SandboxLayout,
        command: List<String>,
    ): List<String> {
        requireOwn(layout)
        return mounts(bwrap, layout, command)
    }

    /**
     * A run starts and reads inside its own project (or a directory the portal made for it, [SandboxLayout.scratch]).
     * Another project's directory or anything else on the server is refused, naming the path. This is the second line
     * behind the checks that keep such a path from being named at all.
     */
    private fun requireOwn(layout: SandboxLayout) {
        // The base itself for the root project, whose directory holds every other project's under [PROJECTS_DIR]: never its own.
        val own = pathOf(layout.projectRoot)
        val others = listOf("$own/$PROJECTS_DIR")
        val inside = { dir: String -> covered(dir, listOf(own)) && !covered(dir, others) }
        val work = pathOf(layout.workDir)
        require(inside(work) || covered(work, layout.scratch.map(::pathOf))) {
            "A sandboxed run starts inside its project's directory: $work is outside it"
        }
        val strangers = layout.readDirs.map(::pathOf).filterNot(inside)
        require(strangers.isEmpty()) {
            val are = if (strangers.size == 1) "is" else "are"
            "A sandboxed run reads inside its project's directory only: ${strangers.joinToString()} $are outside it"
        }
    }

    private fun mounts(
        bwrap: String,
        layout: SandboxLayout,
        command: List<String>,
    ): List<String> =
        buildList {
            add(bwrap)
            addAll(ISOLATION)
            if (layout.noNestedUserns) addAll(NO_NESTED_USERNS)
            val shown = mutableListOf<String>()
            for (path in layout.system) {
                when (path) {
                    is SystemPath.Directory -> mount("--ro-bind", path.path, path.path)
                    is SystemPath.Link -> mount("--symlink", path.target, path.path)
                }
                shown += path.path
            }
            for (tool in layout.tools.map(::pathOf)) {
                mount("--ro-bind", tool, tool)
                shown += tool
            }
            mount("--dev", "/dev")
            mount("--proc", "/proc")
            // First of the writable mounts: a project directory under /tmp (a test's) is mounted over it, not under it.
            mount("--bind", pathOf(layout.temp), "/tmp")
            val project = if (layout.readOnlyProject) "--ro-bind" else "--bind"
            if (layout.rootProject) {
                val base = pathOf(layout.reposBase)
                mount(project, base, base)
                // Over a read-only base the mount point cannot be made; with no `.projects/` there is nothing to mask.
                if (!layout.readOnlyProject || File(base, PROJECTS_DIR).isDirectory) mount("--tmpfs", "$base/$PROJECTS_DIR")
                shown += base
            } else {
                val root = pathOf(layout.projectRoot)
                mount(project, root, root)
                shown += root
                for (dir in layout.shared.map(::pathOf)) {
                    mount("--ro-bind", dir, dir)
                    shown += dir
                }
                for (skills in layout.skills) {
                    mount("--ro-bind", pathOf(skills.source), pathOf(skills.target))
                    shown += pathOf(skills.target)
                }
            }
            // A directory more is mounted only where nothing shows it yet and never over the base, the project or the
            // system. What a run reads besides its working directory is inside its project, already shown ([requireOwn]).
            val above = listOf(pathOf(layout.reposBase), pathOf(layout.projectRoot)) + layout.system.map { it.path }
            val mayMount = { dir: String -> !covered(dir, shown) && dir != "/" && above.none { covered(it, listOf(dir)) } }
            if (layout.readOnlyProject) {
                // Only what the CLI keeps for itself is writable, over the read-only directory or beside it where HOME
                // lies outside; a working directory outside is read-only too.
                for (dir in layout.keptWritable.map(::pathOf).distinct()) {
                    require(dir != "/" && above.none { covered(it, listOf(dir)) }) {
                        "A read-only run keeps a directory of its own writable, never its project's or the system's: $dir"
                    }
                    mount("--bind", dir, dir)
                    shown += dir
                }
                pathOf(layout.workDir).takeIf(mayMount)?.let {
                    mount("--ro-bind", it, it)
                    shown += it
                }
            } else {
                for (dir in (layout.writable.map(::pathOf) + pathOf(layout.workDir)).filter(mayMount).distinct()) {
                    mount("--bind", dir, dir)
                    shown += dir
                }
            }
            if (layout.rootProject) {
                // Last of all, over the writable base and anything mounted after it: the root project's sessions must not
                // rewrite what every other project's sandbox reads.
                for (path in layout.shared.map(::pathOf)) mount("--ro-bind", path, path)
            }
            mount("--chdir", pathOf(layout.workDir))
            add("--")
            addAll(command)
        }

    internal fun covered(
        path: String,
        mounts: Collection<String>,
    ): Boolean = mounts.any { mount -> path == mount || path.startsWith(if (mount.endsWith("/")) mount else "$mount/") }

    private fun MutableList<String>.mount(
        option: String,
        vararg values: String,
    ) {
        add(option)
        addAll(values)
    }

    private fun pathOf(file: File): String = file.absoluteFile.normalize().path
}
