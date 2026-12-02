package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.service.LocalSessionRefused
import com.synder.cruise.delivery.service.oomSacrificialCommand
import com.synder.cruise.shared.files.AgentFiles
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One run of an agent CLI, opened by [AgentRuns.open]: the command to start, the run's temporary directory to delete once
 * its process is over, and what it holds of its organization's skills to let go of then ([close], which any number of
 * endings may call).
 */
class AgentRun internal constructor(
    /** The run's temporary directory, deleted by [close]; null when it has none. */
    val temp: File?,
    /** The project's directory [temp] is in: what its delete never leaves ([ProjectHome.deleteTree]). */
    private val root: File?,
    /** The sandbox the run's command goes into; null when it runs unsandboxed. */
    private val confinement: SandboxConfinement? = null,
    /** What the run holds of its organization's library of skills, let go of by [close]. */
    private val skills: OpenedSkills = OpenedSkills.NONE,
) {
    private val closed = AtomicBoolean(false)

    /** Whether the run's command goes into the session sandbox. */
    val sandboxed: Boolean get() = confinement != null

    /** Why the run may not find the skills its prompt names ([OpenedSkills.problem]); null when it has them. */
    val skillsProblem: String? get() = skills.problem

    /**
     * What to start for [command]: in the sandbox when the run has one, and wrapped so the kernel kills the run's processes
     * before the portal ([oomSacrificialCommand]). The wrapper stays outside the sandbox: its `sh` raises its own
     * `oom_score_adj` in the container, then becomes bwrap, and every process of the sandbox inherits the score.
     * [environment] is the process's whole environment by then — the root project's HOME, Claude config and Gradle home are mounted
     * writable when they lie outside its directory — [workDir] its working directory, [readDirs] what it may read besides.
     *
     * With [readOnly] the run may change nothing of its project: the project's directory is mounted read-only, and only
     * its CLI's own files and its temporary directory stay writable. That is the sandbox's to hold, so a run that is not
     * sandboxed is refused ([LocalSessionRefused]) rather than started with nothing between it and the repositories.
     */
    fun command(
        command: List<String>,
        environment: Map<String, String>,
        workDir: File,
        readDirs: List<File> = emptyList(),
        readOnly: ReadOnlyRun? = null,
    ): List<String> {
        val sandbox = confinement
        if (sandbox == null) {
            if (readOnly != null) throw LocalSessionRefused(READ_ONLY_NEEDS_SANDBOX)
            return oomSacrificialCommand(command)
        }
        val writable = if (sandbox.layout.rootProject) WRITABLE.mapNotNull { environment[it] }.filter { it.startsWith("/") } else emptyList()
        val layout = sandbox.layout.copy(workDir = workDir, readDirs = readDirs, writable = writable.map(::File))
        if (readOnly == null) return oomSacrificialCommand(SessionSandbox.arguments(sandbox.bwrap, layout, command))
        val kept = keptWritable(readOnly, environment, sandbox.layout)
        return oomSacrificialCommand(SessionSandbox.arguments(sandbox.bwrap, layout.copy(readOnlyProject = true, keptWritable = kept), command))
    }

    /**
     * What a read-only run still writes: its temporary directory at its own path — its `TMPDIR` — and its CLI's own files.
     * A project with a home of its own keeps the whole home; the project whose HOME is its directory, or holds it, keeps
     * only the CLI's own directories there, made now when missing, with no link followed on the way.
     */
    private fun keptWritable(
        readOnly: ReadOnlyRun,
        environment: Map<String, String>,
        layout: SandboxLayout,
    ): List<File> {
        val home =
            environment["HOME"]?.takeIf { it.startsWith("/") }?.let { File(it).absoluteFile.normalize() }
                ?: throw LocalSessionRefused("A read-only run needs a HOME for its CLI's own files, and has none")
        val project = layout.projectRoot.absoluteFile.normalize()
        // A directory a session could have turned into a link — to a repository, say — is refused, never mounted writable.
        val real = { dir: File, root: File ->
            try {
                AgentFiles.ensureDir(dir, root)
            } catch (e: IOException) {
                throw LocalSessionRefused("A read-only run cannot keep $dir for its CLI's own files: ${e.message}")
            }
        }
        val state =
            when {
                // HOME is the project's directory, or holds it: only the CLI's own directories there stay writable.
                SessionSandbox.covered(project.path, listOf(home.path)) -> readOnly.state.map { real(File(home, it), home) }
                // The project's own home, inside its directory: nothing of the repositories is there.
                SessionSandbox.covered(home.path, listOf(project.path)) -> listOf(real(home, project))
                else -> listOf(home)
            }
        return state + layout.temp
    }

    /** Deletes the run's temporary directory and lets go of its skills, once; never throws. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            if (temp != null && root != null) ProjectHome.deleteTree(temp, root)
        } finally {
            skills.close()
        }
    }

    companion object {
        /** The root project's own directories outside the base it writes today, mounted writable in its sandbox. */
        private val WRITABLE = listOf("HOME", "CLAUDE_CONFIG_DIR", ProjectHome.GRADLE_USER_HOME)

        /** Why a run that may change nothing does not start outside the sandbox: nothing else holds it to reading. */
        const val READ_ONLY_NEEDS_SANDBOX =
            "This run may only read the repositories, and the session sandbox is what holds it to that: it was not started in one."
    }
}
