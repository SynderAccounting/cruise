package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.SessionSandboxSetting
import com.synder.cruise.delivery.service.oomSacrificialCommand
import com.synder.cruise.delivery.service.runBounded
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import mu.KotlinLogging
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Whether bwrap can run in this container, and what every sandbox shows of it. At the portal's start —
 * and again on a platform admin's Check again — it finds bwrap on PATH, asks its version, finds the read-only paths the
 * sandboxes need and runs one sandbox as a session would be: an empty project of its own, every namespace, the system
 * read-only. Its line in the log says how it went ("Session sandbox: available …" or "Session sandbox: not available:
 * <bwrap's own words>"), whatever the setting: the environment bwrap may run in — the seccomp profile, user namespaces,
 * a masked /proc — is the container's, and differs from server to server.
 *
 * The read-only paths are found, never assumed: the system's `/usr`, `/lib`, `/bin`, `/sbin`, `/etc` and `/lib64` (each a
 * directory or a link, as the image has it), and the tools that live outside them — the JDK the portal runs on, npm's
 * global prefix, the directory of each agent CLI and of node, npm, git, gh and java, where PATH and their links lead. A
 * path the sandbox must never show is left out, and said: `/app`, `/home`, `/root`, `/proc`, `/sys`, `/dev`, `/tmp`, `/run`,
 * the repositories' base, anything inside them or holding the base.
 */
@Component
class SandboxSelfCheck(
    private val settings: DeliverySettingsResolver,
) {
    private val last = AtomicReference<SandboxStatus?>()
    private val lock = Any()

    /** First among the start's passes: its line leads the log, and the deep check after it reads what it found. */
    @Order(0)
    @EventListener(ApplicationReadyEvent::class)
    fun onStartup() {
        val status = check()
        val enabled = runCatching { SessionSandboxSetting.isOn(settings) }.getOrDefault(false)
        if (status.available || !enabled) logger.info { status.line(enabled) } else logger.warn { status.line(enabled) }
    }

    /** What the last check found; checks now when none has run yet. */
    fun status(): SandboxStatus = last.get() ?: synchronized(lock) { last.get() ?: check() }

    /** Checks again now: finds bwrap and the paths, and runs a probe sandbox. Never throws. */
    fun check(): SandboxStatus =
        synchronized(lock) {
            val status =
                try {
                    probe()
                } catch (e: Exception) {
                    SandboxStatus(available = false, reason = "the self-check failed: ${e.javaClass.simpleName}: ${e.message}")
                }
            last.set(status)
            status
        }

    private fun probe(): SandboxStatus {
        val path = System.getenv("PATH").orEmpty()
        val bwrap =
            which("bwrap", path)
                ?: return SandboxStatus(
                    available = false,
                    reason = "bwrap is not installed: no bwrap on PATH (the image needs the bubblewrap package)",
                )
        val version = runBounded(listOf(bwrap.path, "--version"), File("/"), COMMAND_TIMEOUT, closeInput = true)
        val system = systemPaths()
        val base = File(settings.reposBase(DEFAULT_BASE)).absoluteFile
        val (tools, notMounted) = selectTools(toolCandidates(path), system.map { it.path }, base)
        val found =
            SandboxStatus(
                available = false,
                reason = null,
                bwrap = bwrap.path,
                version =
                    version.output
                        .trim()
                        .lines()
                        .firstOrNull()
                        ?.takeIf { version.exitCode == 0 },
                system = system,
                tools = tools,
                notMounted = notMounted,
            )
        // bubblewrap 0.8 and later can forbid a user namespace inside the sandbox: used where this one takes it and runs with it.
        val help = runBounded(listOf(bwrap.path, "--help"), File("/"), COMMAND_TIMEOUT, closeInput = true).output
        val takesIt = SessionSandbox.NO_NESTED_USERNS.all { it in help }
        if (takesIt) {
            val refusal = runProbe(bwrap.path, system, tools, noNestedUserns = true) ?: return found.copy(available = true, noNestedUserns = true)
            val plain = runProbe(bwrap.path, system, tools, noNestedUserns = false)
            return found.copy(available = plain == null, reason = plain, nestedUsernsNote = "bwrap could not forbid them here: $refusal")
        }
        val refusal = runProbe(bwrap.path, system, tools, noNestedUserns = false)
        return found.copy(available = refusal == null, reason = refusal, nestedUsernsNote = "this bwrap cannot forbid them (0.8 or later can)")
    }

    /** Runs one sandbox as a project's session would run; null when it ran, else why not in bwrap's words. */
    private fun runProbe(
        bwrap: String,
        system: List<SystemPath>,
        tools: List<File>,
        noNestedUserns: Boolean,
    ): String? {
        val dir = Files.createTempDirectory("cruise-sandbox-check-").toFile()
        try {
            val root = File(dir, "project").apply { mkdirs() }
            val temp = File(dir, "tmp").apply { mkdirs() }
            val layout =
                SandboxLayout(
                    system,
                    tools,
                    reposBase = dir,
                    projectRoot = root,
                    rootProject = false,
                    temp = temp,
                    workDir = root,
                    noNestedUserns = noNestedUserns,
                )
            val command = SessionSandbox.arguments(bwrap, layout, listOf("/bin/sh", "-c", "test -w . && echo $PROBE_MARK"))
            val run = runBounded(oomSacrificialCommand(command), root, COMMAND_TIMEOUT, environment = mapOf("HOME" to root.path), closeInput = true)
            if (run.exitCode == 0 && run.output.contains(PROBE_MARK)) return null
            val said =
                run.output
                    .lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .take(MAX_LINES)
                    .joinToString(" / ")
                    .take(MAX_REASON)
            return when {
                run.timedOut -> "the probe sandbox did not finish in ${COMMAND_TIMEOUT.toSeconds()} s"
                said.isEmpty() -> "the probe sandbox ended with exit code ${run.exitCode} and said nothing"
                else -> "$said (exit code ${run.exitCode})"
            }
        } finally {
            ProjectHome.deleteTree(dir, dir.parentFile)
        }
    }

    /** Every path a sandbox may need read-only beyond the system's, as PATH and the binaries' links say. */
    private fun toolCandidates(path: String): List<File> {
        val candidates = mutableListOf<File>()
        System.getProperty("java.home")?.let { candidates += File(it) }
        System.getenv("JAVA_HOME")?.takeIf { it.isNotBlank() }?.let { candidates += File(it) }
        val binaries =
            listOf(
                settings.getString(DeliverySettingKeys.CLAUDE_BINARY, "claude"),
                settings.getString(DeliverySettingKeys.CODEX_BINARY, "codex"),
                settings.getString(DeliverySettingKeys.GEMINI_BINARY, "gemini"),
            ) + COMMON_TOOLS
        for (name in binaries.distinct()) {
            val found = which(name, path) ?: continue
            candidates += found.absoluteFile.parentFile
            runCatching {
                found
                    .toPath()
                    .toRealPath()
                    .parent
                    ?.toFile()
            }.getOrNull()?.let { candidates += it }
        }
        which("npm", path)?.let { npm ->
            val prefix = runCatching { runBounded(listOf(npm.path, "prefix", "-g"), File("/"), COMMAND_TIMEOUT, closeInput = true) }.getOrNull()
            prefix
                ?.takeIf { it.exitCode == 0 }
                ?.output
                ?.trim()
                ?.lines()
                ?.lastOrNull()
                ?.takeIf { it.startsWith("/") }
                ?.let { candidates += listOf(File(it, "lib/node_modules"), File(it, "bin")).filter(File::isDirectory) }
        }
        candidates +=
            path
                .split(File.pathSeparatorChar)
                .filter { it.startsWith("/") }
                .map(::File)
                .filter(File::isDirectory)
        return candidates
    }

    companion object {
        /** What the probe sandbox prints when it ran. */
        private const val PROBE_MARK = "cruise-sandbox-ok"

        private val COMMAND_TIMEOUT: Duration = Duration.ofSeconds(20)
        private const val MAX_LINES = 3
        private const val MAX_REASON = 500
        private const val DEFAULT_BASE = "/opt/repos"

        /** The tools every session runs besides the agent CLIs. */
        private val COMMON_TOOLS = listOf("node", "npm", "npx", "git", "gh", "java", "bash")

        /** The system's top-level directories every sandbox shows read-only, where the image has them. */
        val SYSTEM_DIRECTORIES = listOf("/usr", "/lib", "/bin", "/sbin", "/etc", "/lib64")

        /** Never shown read-only as a tool: the portal's jar, the homes, the kernel's and the container's own, its /tmp. */
        val NEVER_SHOWN = listOf("/app", "/home", "/root", "/proc", "/sys", "/dev", "/tmp", "/run", "/var/run", "/var/tmp")

        /** [SYSTEM_DIRECTORIES] as this system has them: a directory, or a link made the same inside; one missing is left out. */
        fun systemPaths(directories: List<String> = SYSTEM_DIRECTORIES): List<SystemPath> =
            directories.mapNotNull { dir ->
                val path = Path.of(dir)
                when {
                    Files.isSymbolicLink(path) -> SystemPath.Link(dir, Files.readSymbolicLink(path).toString())
                    Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) -> SystemPath.Directory(dir)
                    else -> null
                }
            }

        /**
         * Of [candidates], the paths a sandbox shows read-only besides [system]: none inside another, none [system] shows
         * already — and none of [NEVER_SHOWN], the repositories' [base], anything inside them or holding the base, which are
         * answered apart with why. A candidate is judged by its path and by where its links lead.
         */
        fun selectTools(
            candidates: List<File>,
            system: List<String>,
            base: File,
        ): Pair<List<File>, Map<String, String>> {
            val basePath = base.absoluteFile.normalize().path
            val refused = linkedMapOf<String, String>()
            val chosen = mutableListOf<String>()
            for (candidate in candidates) {
                val path = candidate.absoluteFile.normalize().path
                val real = runCatching { candidate.toPath().toRealPath().toString() }.getOrDefault(path)
                val why = refusal(path, basePath) ?: refusal(real, basePath)
                when {
                    why != null -> refused.putIfAbsent(path, why)
                    SessionSandbox.covered(path, system) || SessionSandbox.covered(path, chosen) -> Unit
                    else -> {
                        chosen.removeAll { SessionSandbox.covered(it, listOf(path)) }
                        chosen += path
                    }
                }
            }
            return chosen.sorted().map(::File) to refused
        }

        /** Why [path] is never shown read-only as a tool; null when it may be. */
        private fun refusal(
            path: String,
            base: String,
        ): String? =
            when {
                path == "/" -> "the whole file system"
                SessionSandbox.covered(path, listOf(base)) -> "inside the repositories' base"
                SessionSandbox.covered(base, listOf(path)) -> "holds the repositories' base"
                else -> NEVER_SHOWN.firstOrNull { SessionSandbox.covered(path, listOf(it)) }?.let { "under $it" }
            }

        /** [name] as PATH finds it — itself when it names a path — or null when it is not there. */
        fun which(
            name: String,
            path: String,
        ): File? {
            if (name.contains('/')) return File(name).takeIf { it.isFile && it.canExecute() }
            return path
                .split(File.pathSeparatorChar)
                .filter { it.isNotEmpty() }
                .map { File(it, name) }
                .firstOrNull { it.isFile && it.canExecute() }
        }
    }
}
