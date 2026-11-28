package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.RepoNames
import com.synder.cruise.delivery.dto.AgentsFileInfo
import com.synder.cruise.delivery.dto.RepoAgentsFileResponse
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.shared.files.AgentFiles
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * A repository's guide for agents — its root `AGENTS.md` ([AgentsFiles]) — as the Repositories panel shows it, and its
 * generation: a headless run of an agent CLI in the repository's clone, the same invocation the pipeline uses for phases,
 * with a prompt that has it write the file. Whichever engine the project has connected runs it, Default's first
 * ([ConnectedEngines]) — it used to be Claude alone, so a project without Claude had no guide at all.
 *
 * Pressed again on a guide the portal generated, it is an update: the engine reads the file against the repository as it
 * is now and corrects it in place. A guide the repository commits is the repository's own: it is shown, never written.
 * Single-flight per repo per project, background, local file only (no git commit/push).
 */
@Service
class AgentsFileService(
    private val settings: DeliverySettingsResolver,
    private val engines: ConnectedEngines,
    private val runner: AgentCliRunner,
    private val git: GitExecutor,
    /** Keeps the generated file out of every branch of the clone ([SessionWorkspaceManager.ignoreLocally]). */
    private val workspaces: SessionWorkspaceManager,
) {
    private val reposBasePath: String
        get() = settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")
    private val executor = Executors.newSingleThreadExecutor()

    /** The clones whose guide is being written now, each with the name of the engine that writes it. */
    private val running = ConcurrentHashMap<String, String>()
    private val lastErrors = ConcurrentHashMap<String, String>()

    /** [repo]'s clone: its path is the key of its generation, and differs between projects that both have [repo]. */
    private fun cloneOf(repo: String): File = RepoNames.directory(reposBasePath, repo)

    private fun found(clone: File): AgentsFiles.Found? = AgentsFiles.find(clone) { AgentsFiles.tracked(git, clone, it) }

    fun info(repo: String): AgentsFileInfo {
        val clone = cloneOf(repo)
        val found = found(clone)
        return AgentsFileInfo(
            present = found != null,
            generating = running.containsKey(clone.path),
            error = lastErrors[clone.path],
            source = found?.source,
            fileName = found?.name,
            updatedAt = found?.let { changedAt(clone, it) }?.toString(),
            engine = running[clone.path],
        )
    }

    /** The guide's text for preview and download; null when [repo]'s clone has none. */
    fun content(repo: String): RepoAgentsFileResponse? {
        val clone = cloneOf(repo)
        val found = found(clone) ?: return null
        // The clone's own file, never a link a session left in its place (AgentFiles).
        val content = AgentFiles.readText(File(clone, found.name), clone) ?: return null
        return RepoAgentsFileResponse(repo = repo, fileName = found.name, source = found.source, content = content)
    }

    /**
     * When the guide last changed: a generated one, when the portal last wrote or updated it; a committed one, its last
     * commit on the clone's branch — the file's own time there is only when git checked it out.
     */
    private fun changedAt(
        clone: File,
        found: AgentsFiles.Found,
    ): Instant? {
        if (found.committed) {
            val committed = git.run(clone, listOf("log", "-1", "--format=%cI", "--", found.name))
            runCatching { OffsetDateTime.parse(committed.output.trim()).toInstant() }.getOrNull()?.takeIf { committed.ok }?.let { return it }
        }
        return AgentFiles.lastModified(File(clone, found.name)).takeIf { it > 0 }?.let(Instant::ofEpochMilli)
    }

    /**
     * Starts writing [repo]'s guide — generating it, or updating the one the portal generated — and answers the name of the
     * engine that runs it. Single-flight per repo per project. Throws [IllegalStateException] when a generation is already
     * active for [repo] or its guide is the repository's own, and [LocalSessionRefused] when the project has no engine it
     * may run here.
     */
    fun start(repo: String): String {
        val clone = cloneOf(repo)
        val key = clone.path
        found(clone)?.takeIf { it.committed }?.let {
            throw IllegalStateException("${it.name} is committed in $repo: it is the repository's own — change it there")
        }
        val choice = engines.pick()
        val engine = choice.engine.displayName
        if (running.putIfAbsent(key, engine) != null) {
            throw IllegalStateException("${AgentsFiles.FILE} generation already in progress for $repo")
        }
        lastErrors.remove(key)
        executor.submit(
            TenantContext.wrap {
                try {
                    generate(repo, clone, choice)
                } catch (e: Exception) {
                    logger.error(e) { "${AgentsFiles.FILE} generation failed for $repo" }
                    lastErrors[key] = e.message ?: "Generation failed"
                } finally {
                    running.remove(key)
                }
            },
        )
        return engine
    }

    /**
     * Runs in [clone], the directory [start] already locked onto — never recomputed from the live setting, which could in
     * principle have moved on while this ran.
     */
    private fun generate(
        repo: String,
        clone: File,
        choice: EngineChoice,
    ) {
        val key = clone.path
        val engine = choice.engine.displayName
        val file = File(clone, AgentsFiles.FILE)
        val update = AgentFiles.isFile(file, clone)
        val maxTurns = settings.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, DEFAULT_MAX_TURNS)
        val command = choice.engine.buildCommand(if (update) UPDATE_PROMPT else INIT_PROMPT, choice.model, maxTurns)
        val result = runner.run(clone, choice, command, TIMEOUT)
        when {
            result.timedOut -> lastErrors[key] = "$engine timed out after ${TIMEOUT.toMinutes()} min"
            !result.ok -> lastErrors[key] = "$engine exited ${result.exitCode}: ${result.output.takeLast(300)}"
            !AgentFiles.isFile(file, clone) -> lastErrors[key] = "$engine finished but ${AgentsFiles.FILE} was not created"
            else -> {
                lastErrors.remove(key)
                // An update that found nothing to correct still counts: the time says when the guide was last checked.
                file.setLastModified(System.currentTimeMillis())
                // Local, and never part of a branch: a session's `git add -A` in the clone must not pick it up.
                runCatching { workspaces.ignoreLocally(repo, AgentsFiles.FILE) }
                    .onFailure { logger.warn { "agents file: could not exclude ${AgentsFiles.FILE} in $repo: ${it.message}" } }
            }
        }
    }

    private companion object {
        const val DEFAULT_MAX_TURNS = 100 // same default AgentSessionManager uses for MAX_TURNS_PER_PHASE
        val TIMEOUT: Duration = Duration.ofMinutes(10)
        val INIT_PROMPT =
            """
            Analyze this repository and create a file named ${AgentsFiles.FILE} in the repository root.
            It should concisely document, for a coding agent: what the project is; how to build,
            test, and run it; the high-level architecture and where the key code lives; and the
            important conventions to follow. Keep it focused and skimmable. Write the file directly
            to the repository root. Change no other file, and commit nothing.
            """.trimIndent()
        val UPDATE_PROMPT =
            """
            ${AgentsFiles.FILE} in the repository root documents this repository for a coding agent: what
            the project is; how to build, test, and run it; the high-level architecture and where the
            key code lives; and the important conventions to follow. Bring it up to date with the
            repository as it is now: check what it says against the code, correct what no longer
            holds, add what is missing, and remove what is gone. Leave what is still true as it is,
            and keep the file focused and skimmable. Change no other file, and commit nothing.
            """.trimIndent()
    }
}
