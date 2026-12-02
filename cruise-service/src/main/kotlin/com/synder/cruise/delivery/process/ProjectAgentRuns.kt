package com.synder.cruise.delivery.process

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.SessionSandboxSetting
import com.synder.cruise.delivery.engine.ClaudeProcessEnvironment
import com.synder.cruise.delivery.service.LocalSessionRefused
import com.synder.cruise.skills.domain.RunSkills
import java.io.File
import org.springframework.stereotype.Component

/**
 * The portal's [AgentRuns]: every run of the open project gets its home and caches ([ProjectHome.apply]); a project's run
 * gets a temporary directory of its own as `TMPDIR`. The root project's runs are left as they were — the server's HOME, the
 * container's `/tmp` — apart from the Gradle home, which is the directory its builds used already.
 *
 * While `delivery.session-sandbox` is on, every run goes into the session sandbox ([SessionSandbox]), the root project's too, with
 * its temporary directory as `TMPDIR` and `/tmp`, and Gradle's daemon registry inside it: a build finds no daemon of
 * another run, whose sandbox would take it down mid-build. On is fail-closed: where the self-check found bwrap unable to
 * run ([SandboxSelfCheck]), every run is refused with its reason — none starts unsandboxed.
 *
 * Every run of a project — whatever its launcher and engine — opens its organization's skills here ([RunSkillsOpener]):
 * its project's skill links made, and the collections they lead through held for it until [AgentRun.close].
 */
@Component
class ProjectAgentRuns(
    private val home: ProjectHome,
    private val settings: DeliverySettingsResolver,
    private val selfCheck: SandboxSelfCheck,
    /** The server's Claude skills, agents and commands a project's sandbox shows read-only ([ClaudeProcessEnvironment.sharedDirs]). */
    private val claude: ClaudeProcessEnvironment,
    /** A project's run's skills of its organization's library, which its sandbox shows read-only — no other organization's. */
    private val runSkillsOpener: RunSkillsOpener = RunSkillsOpener.NONE,
) : AgentRuns {
    override fun refusal(): String? = if (SessionSandboxSetting.isOn(settings)) unavailable(selfCheck.status()) else null

    override fun sandboxed(): Boolean = SessionSandboxSetting.isOn(settings)

    override fun open(environment: MutableMap<String, String>): AgentRun = open(environment, null)

    override fun open(
        environment: MutableMap<String, String>,
        skills: RunSkills?,
    ): AgentRun = openIn(environment, if (SessionSandboxSetting.isOn(settings)) selfCheck.status() else null, skills = skills)

    /** Whether or not the switch is on: what the self-check found is what decides ([SandboxSelfCheck]). */
    override fun confinedRefusal(): String? =
        selfCheck.status().takeUnless { it.available }?.let { "the session sandbox cannot run on this server: ${it.reason}" }

    override fun openConfined(environment: MutableMap<String, String>): AgentRun = openConfined(environment, null)

    override fun openConfined(
        environment: MutableMap<String, String>,
        skills: RunSkills?,
    ): AgentRun = openIn(environment, selfCheck.status(), confinedRefusal(), skills)

    /**
     * A run in [sandbox] — refused with [refusal], or with the switch's own sentence, where the sandbox cannot run — or outside
     * any, its skills from [skills] when the launcher read them for it.
     */
    private fun openIn(
        environment: MutableMap<String, String>,
        sandbox: SandboxStatus?,
        refusal: String? = sandbox?.let(::unavailable),
        skills: RunSkills? = null,
    ): AgentRun {
        refusal?.let { throw LocalSessionRefused(it) }
        val root = home.root().absoluteFile
        val rootProject = home.isRootProject()
        // The base only matters to the sandbox's layout: read only for one.
        val base = if (rootProject || sandbox == null) root else File(settings.reposBase(root.path)).absoluteFile
        return openAt(environment, root, base, rootProject, sandbox, withSkills = !rootProject, given = skills)
    }

    /**
     * [open] for the project at [root] under the repositories' [base] — the root project's when [rootProject] — in [sandbox] when one is
     * given: what every run of a project gets, and what the self-check's deep probe runs as ([SandboxProbe]). [withSkills]: the run
     * gets its organization's skills ([RunSkillsOpener]), from [given] when its launcher read them for it — a project's run does,
     * the root project's and a check's do not.
     */
    fun openAt(
        environment: MutableMap<String, String>,
        root: File,
        base: File,
        rootProject: Boolean,
        sandbox: SandboxStatus?,
        withSkills: Boolean = false,
        given: RunSkills? = null,
    ): AgentRun {
        val temp = if (rootProject && sandbox == null) null else ProjectHome.openTempIn(root)
        var opened = OpenedSkills.NONE
        try {
            ProjectHome.applyAt(environment, root, rootProject, temp, exportTemp = temp != null)
            if (withSkills) opened = runSkillsOpener.open(root, given)
            if (sandbox == null || temp == null) return AgentRun(temp, root, skills = opened)
            environment[GRADLE_OPTS] = listOfNotNull(environment[GRADLE_OPTS]?.takeIf { it.isNotBlank() }, registryOf(temp)).joinToString(" ")
            val layout =
                SandboxLayout(
                    system = sandbox.system,
                    tools = sandbox.tools,
                    reposBase = base,
                    projectRoot = root,
                    rootProject = rootProject,
                    temp = temp,
                    shared = if (rootProject) claude.sharedDirs() + claude.seedFiles() else claude.sharedDirs(),
                    skills = opened.mounts,
                    workDir = root,
                    noNestedUserns = sandbox.noNestedUserns,
                )
            return AgentRun(temp, root, SandboxConfinement(requireNotNull(sandbox.bwrap), layout), opened)
        } catch (e: Exception) {
            opened.close()
            temp?.let { ProjectHome.deleteTree(it, root) }
            throw e
        }
    }

    companion object {
        private const val GRADLE_OPTS = "GRADLE_OPTS"

        /** Why a sandboxed run cannot start, as its log and the card say it; null when [status] says the sandbox runs. */
        fun unavailable(status: SandboxStatus): String? =
            if (status.available) {
                null
            } else {
                "The session sandbox is on, but it cannot run on this server: ${status.reason}. Nothing runs unsandboxed: fix the " +
                    "server, or switch it off in Platform admin → Platform settings → Execution & paths → Session sandbox."
            }

        /** Gradle's daemon registry inside the run's [temp]: the run's builds find no daemon of another run. */
        private fun registryOf(temp: File): String = "-Dorg.gradle.daemon.registry.base=${File(temp, "gradle-daemons").absolutePath}"
    }
}
