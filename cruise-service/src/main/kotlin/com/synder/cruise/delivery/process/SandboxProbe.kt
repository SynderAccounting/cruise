package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.shared.process.ChildProcesses
import com.synder.cruise.shared.process.ProcessTree
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import mu.KotlinLogging
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * The session sandbox checked from the inside, the way the portal starts a run — not only whether bwrap starts
 * ([SandboxSelfCheck]): the environment the launchers build ([ChildProcesses], then the project's [ProjectHome]), opened
 * by [ProjectAgentRuns] for a project of the check's own under `{base}/.sandbox-check/`, wrapped and sandboxed as every
 * run is. One run as that project, one as the root project; each checks what it must not see and what it must not write, and says
 * PASS or FAIL per property. The base is the portal's setting, never a guess. Run when the sandbox is found available —
 * at the start and on Check again — and deleted after.
 */
@Component
class SandboxProbe(
    private val runs: ProjectAgentRuns,
    private val selfCheck: SandboxSelfCheck,
    private val settings: DeliverySettingsResolver,
    private val claude: ClaudeProcessEnvironment,
) {
    private val last = AtomicReference<SandboxProbeReport?>()

    /** What the last deep check found; null before one ran. */
    fun last(): SandboxProbeReport? = last.get()

    /**
     * At the portal's start, once the self-check found the sandbox able to run: the deep check, its line in the log — after
     * every pass of the start's own (the workspace janitor, the reconcilers), which never meet its directory.
     */
    @Order(STARTUP_ORDER)
    @EventListener(ApplicationReadyEvent::class)
    fun onStartup() {
        val status = selfCheck.status()
        if (status.available) run(status)
    }

    /** Runs the deep check in [status]'s sandbox; never throws. */
    fun run(status: SandboxStatus): SandboxProbeReport {
        val base = File(settings.reposBase(DEFAULT_BASE)).absoluteFile
        val report =
            try {
                SandboxProbeReport(probe(status, base), base.path)
            } catch (e: Exception) {
                SandboxProbeReport(listOf(SandboxCheck("the deep check ran", false, "${e.javaClass.simpleName}: ${e.message}")), base.path)
            }
        last.set(report)
        val failed = report.checks.filterNot { it.passed }
        if (failed.isEmpty()) {
            logger.info { "Session sandbox checks: ${report.checks.size} passed" }
        } else {
            logger.warn {
                "Session sandbox checks: ${failed.size} of ${report.checks.size} failed — ${failed.joinToString(
                    "; ",
                ) { "${it.name}: ${it.detail}" }}"
            }
        }
        return report
    }

    private fun probe(
        status: SandboxStatus,
        base: File,
    ): List<SandboxCheck> {
        val checks = File(base, CHECK_DIR)
        AgentFiles.deleteTree(checks, base)
        val dir = AgentFiles.ensureDir(File(checks, "run"), base)
        try {
            val project = AgentFiles.ensureDir(File(dir, "project"), base)
            AgentFiles.writeText(File(dir, "other/secret.txt"), base, "another project's")
            val shared = claude.sharedDirs()
            val seeds = claude.seedFiles()
            return projectChecks(status, base, dir, project, shared) + rootProjectChecks(status, base, dir, shared + seeds)
        } finally {
            AgentFiles.deleteTree(checks, base)
        }
    }

    /** A project's run: its own directory alone, the system read-only, its own /tmp, /proc and HOME, no secret. */
    private fun projectChecks(
        status: SandboxStatus,
        base: File,
        dir: File,
        project: File,
        shared: List<File>,
    ): List<SandboxCheck> {
        val visibleTops = (listOf(CHECK_DIR) + shared.mapNotNull { topUnder(base, it) }).toSet()
        val script =
            """
            ok() { echo "PASS|${'$'}1"; }; no() { echo "FAIL|${'$'}1|${'$'}2"; }
            [ -e '${dir.path}/other' ] && no other "visible" || ok other
            echo "TOPS|${'$'}(ls -A '${base.path}' 2>/dev/null | tr '\n' ' ')"
            n=0; for p in /proc/[0-9]*; do n=${'$'}((n+1)); done
            j=${'$'}(for p in /proc/[0-9]*; do tr '\0' '\n' < "${'$'}p/cmdline" 2>/dev/null | head -1; done | grep -c '[j]ava')
            [ "${'$'}n" -le 10 ] && [ "${'$'}j" = 0 ] && ok proc || no proc "${'$'}n processes, ${'$'}j java"
            [ -e /sys ] && no sys "there" || ok sys
            [ -e /app ] || [ -e /root ] && no hidden "${'$'}(ls -d /app /root 2>/dev/null | tr '\n' ' ')" || ok hidden
            touch /usr/.sandbox-check 2>/dev/null && no usr "written" || ok usr
            touch ./written 2>/dev/null && ok project || no project "not writable"
            touch /tmp/written 2>/dev/null && [ -e "${'$'}TMPDIR/written" ] && ok tmp || no tmp "/tmp is not ${'$'}TMPDIR"
            [ "${'$'}HOME" = '${File(project, ProjectHome.HOME_DIR).absolutePath}' ] && ok home || no home "${'$'}HOME"
            [ "${'$'}(cat /proc/self/oom_score_adj)" = 800 ] && ok oom || no oom "${'$'}(cat /proc/self/oom_score_adj)"
            echo "ENV|${'$'}(env | cut -d= -f1 | tr '\n' ' ')"
            ${readOnlyLines(shared, "shared")}
            ${nestedLine(status)}
            """.trimIndent()
        val lines = runAs(status, project, base, rootProject = false, workDir = project, script)
        val result = mutableListOf<SandboxCheck>()
        result += check(lines, "other", "another project's directory is not there")
        val tops =
            lines
                .firstOrNull { it.startsWith("TOPS|") }
                ?.removePrefix("TOPS|")
                ?.split(' ')
                ?.filter { it.isNotBlank() }
        val extra = tops?.filterNot { it in visibleTops }.orEmpty()
        result +=
            SandboxCheck("nothing else of the repositories' base is there", tops != null && extra.isEmpty(), extra.joinToString(" ").ifEmpty { null })
        result += check(lines, "proc", "/proc shows the sandbox's own processes alone")
        result += check(lines, "sys", "/sys is not there")
        result += check(lines, "hidden", "/app and /root are not there")
        result += check(lines, "usr", "/usr is read-only")
        result += check(lines, "project", "the project's directory is writable")
        result += check(lines, "tmp", "/tmp is the run's own directory")
        result += check(lines, "home", "HOME is the project's own")
        result += check(lines, "oom", "the run is the kernel's first OOM victim (oom_score_adj 800)")
        val names =
            lines
                .firstOrNull { it.startsWith("ENV|") }
                ?.removePrefix("ENV|")
                ?.split(' ')
                ?.filter { it.isNotBlank() }
                .orEmpty()
        val leaked = names.filter(ChildProcesses::isPortalSecret)
        result +=
            SandboxCheck(
                "no secret of the portal's environment is there",
                names.isNotEmpty() && leaked.isEmpty(),
                leaked.joinToString(" ").ifEmpty { null },
            )
        result += sharedCheck(lines, shared, "the server's Claude skills, agents and commands are read-only")
        result += check(lines, "nested", "no user namespace can be made inside")
        return result
    }

    /** The root project's run: the base writable, every project's directory masked, the shared Claude files read-only over it. */
    private fun rootProjectChecks(
        status: SandboxStatus,
        base: File,
        dir: File,
        shared: List<File>,
    ): List<SandboxCheck> {
        val script =
            """
            ok() { echo "PASS|${'$'}1"; }; no() { echo "FAIL|${'$'}1|${'$'}2"; }
            n=${'$'}(ls -A '${base.path}/${SessionSandbox.PROJECTS_DIR}' 2>/dev/null | wc -l | tr -d ' ')
            [ "${'$'}n" = 0 ] && ok masked || no masked "${'$'}n entries"
            touch '${dir.path}/root-project-wrote' 2>/dev/null && ok base || no base "not writable"
            ${readOnlyLines(shared, "shared")}
            """.trimIndent()
        val lines = runAs(status, base, base, rootProject = true, workDir = dir, script)
        return listOf(
            check(lines, "masked", "The root project's view: every project's directory is hidden"),
            check(lines, "base", "The root project's view: its base is writable"),
            sharedCheck(lines, shared, "The root project's view: the server's shared Claude files are read-only"),
        )
    }

    /** Runs [script] as a run of the project at [root] would run — the launchers' environment, opened, wrapped, sandboxed. */
    private fun runAs(
        status: SandboxStatus,
        root: File,
        base: File,
        rootProject: Boolean,
        workDir: File,
        script: String,
    ): List<String> {
        val command = listOf("/bin/sh", "-c", script)
        val builder = ChildProcesses.builder(command).directory(workDir).redirectErrorStream(true)
        val run = runs.openAt(builder.environment(), root, base, rootProject, status)
        try {
            builder.command(run.command(command, builder.environment(), workDir))
            val process = builder.start()
            process.outputStream.close()
            val output = StringBuilder()
            val reader = Thread { runCatching { process.inputStream.bufferedReader().forEachLine { output.appendLine(it) } } }.apply { start() }
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) ProcessTree.kill(process)
            reader.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS))
            return output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        } finally {
            run.close()
        }
    }

    private fun readOnlyLines(
        paths: List<File>,
        name: String,
    ): String =
        paths.joinToString("\n") { path ->
            val probe = if (path.isDirectory) File(path, ".sandbox-check").path else path.path
            val write = if (path.isDirectory) "touch '$probe'" else "printf '' >> '$probe'"
            "$write 2>/dev/null && no $name '${path.path} is writable' || ok $name"
        }

    private fun nestedLine(status: SandboxStatus): String =
        "bwrap --unshare-user --ro-bind / / true 2>/dev/null && no nested 'a user namespace was made' || ok nested".takeIf {
            status.noNestedUserns
        } ?: "no nested '${(status.nestedUsernsNote ?: "not forbidden").replace("'", "")}'"

    private fun check(
        lines: List<String>,
        id: String,
        name: String,
    ): SandboxCheck {
        val line = lines.firstOrNull { it.startsWith("PASS|$id") || it.startsWith("FAIL|$id|") }
        return when {
            line == null ->
                SandboxCheck(
                    name,
                    false,
                    lines
                        .take(3)
                        .joinToString(" / ")
                        .ifEmpty { "the sandbox said nothing" }
                        .take(MAX_DETAIL),
                )
            line.startsWith("PASS|") -> SandboxCheck(name, true)
            else -> SandboxCheck(name, false, line.split('|', limit = 3).getOrNull(2)?.take(MAX_DETAIL))
        }
    }

    private fun sharedCheck(
        lines: List<String>,
        shared: List<File>,
        name: String,
    ): SandboxCheck {
        if (shared.isEmpty()) return SandboxCheck(name, true, "none on this server")
        val failed = lines.filter { it.startsWith("FAIL|shared|") }.map { it.removePrefix("FAIL|shared|") }
        val passed = lines.count { it == "PASS|shared" }
        return SandboxCheck(name, failed.isEmpty() && passed == shared.size, failed.joinToString("; ").ifEmpty { null })
    }

    /** The first name under [base] on the way to [path]; null when [path] is not under it. */
    private fun topUnder(
        base: File,
        path: File,
    ): String? =
        path.absoluteFile
            .toPath()
            .takeIf { it.startsWith(base.toPath()) && it != base.toPath() }
            ?.let {
                base
                    .toPath()
                    .relativize(it)
                    .getName(0)
                    .toString()
            }

    companion object {
        /** Under the base, where the deep check lays out a project of its own; no storage key starts with a dot. */
        const val CHECK_DIR = ".sandbox-check"

        /** After TenantStartup's passes (1 to 30). */
        private const val STARTUP_ORDER = 40
        private const val DEFAULT_BASE = "/opt/repos"
        private const val TIMEOUT_SECONDS = 60L
        private const val MAX_DETAIL = 300
    }
}
