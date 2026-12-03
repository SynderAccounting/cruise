package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.SessionTimeLimit
import com.synder.cruise.delivery.domain.ClaudePauseKind
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeCreditPauses
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.process.AgentProcessLauncher
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.delivery.snapshot.KeptEngineNote
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.shared.process.ChildProcesses
import com.synder.cruise.shared.process.ProcessTree
import com.synder.cruise.tenancy.TenantContext
import jakarta.annotation.PreDestroy
import java.io.File
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/** oom_score_adj given to agent processes: 0 = as likely as the portal to be OOM-killed, 1000 = certain. */
private const val AGENT_OOM_SCORE_ADJ = 800

/**
 * Wraps an agent's argv so a build that outgrows the container's memory cgroup kills the agent tree, not the portal.
 * Raising oom_score_adj needs no privilege and children inherit it. `exec` keeps the CLI on the PID the manager holds;
 * without /proc (a developer's Mac) the command runs unwrapped.
 */
internal fun oomSacrificialCommand(command: List<String>): List<String> =
    listOf(
        "/bin/sh",
        "-c",
        "if [ -w /proc/self/oom_score_adj ]; then echo $AGENT_OOM_SCORE_ADJ > /proc/self/oom_score_adj 2>/dev/null; fi; exec \"\$@\"",
        "agent-session",
    ) + command

@Component
class AgentSessionManager(
    private val taskWriter: DeliveryTaskWriter,
    private val wsPublisher: WebSocketEventPublisher,
    private val credentialResolver: CredentialResolver,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val engineSelector: EngineSelector,
    private val phaseTimeline: PhaseTimeline,
    private val buildEnvironment: AgentBuildEnvironment,
    private val taskLog: TaskLog,
    /** Whether the project may run sessions on this server at all; read again at launch. */
    private val localSessions: LocalSessionPolicy,
    private val gradleDaemons: GradleDaemons = GradleDaemons(),
    /** The project home, caches and temp directory every session runs with ([AgentRuns]). */
    private val runs: AgentRuns = AgentRuns.UNCONFINED,
    private val organizationLimits: OrganizationSessionLimits = OrganizationSessionLimits.NONE,
    /** Adds to a refusal when the task keeps an engine other than its project's ([KeptEngineNote]); none in tests. */
    private val keptEngineNote: KeptEngineNote? = null,
) {
    /** Visible for tests. Added to under [slots] only, so a slot check and its claim are one step. */
    internal val activeSessions = ConcurrentHashMap<UUID, AgentSession>()

    /** Guards the slot count: [activeSessions] and [reservations] change together under it. */
    private val slots = Any()

    /** Slots held by keys whose session has not started yet; counted with [activeSessions]. Guarded by [slots]. */
    private val reservations = HashMap<UUID, SlotReservation>()

    private val wallClock =
        ScheduledThreadPoolExecutor(1) { work -> Thread(work, "session-wall-clock").apply { isDaemon = true } }.apply {
            // A cancelled deadline leaves the queue instead of waiting out its hours there.
            removeOnCancelPolicy = true
        }

    /** Length of a minute of `delivery.session-max-minutes`; a test shortens it. */
    internal var minute: Duration = Duration.ofMinutes(1)

    /**
     * Starts an agent session for a delivery task phase: status RUNNING -> WAITING_APPROVAL/FAILED, phase timing, task log,
     * live WS updates; [onComplete] runs only on success. [cleanup] runs once on every terminal path.
     *
     * [phaseKey] names the phase the session runs for. Its end writes onto the task only while the task is still RUNNING
     * in that phase: a Stop, a watchdog, a full rework or a move made meanwhile stands.
     *
     * [reserved]: take over the slot [reserveSlot] holds for [taskId]; refused when that reservation is gone. Without it the
     * session needs a free slot of its own, and a task whose start is being prepared gets none.
     *
     * A session ended by Claude's limit costs no failed attempt ([TaskSessionSink.onLimitReached]): a side session's task gets
     * back [returnStatus]; the phase's own run goes back to the front of the queue.
     *
     * [pinned]: the engine choice the run's record was stamped with ([SessionLaunch]); null resolves its own.
     */
    fun startSession(
        taskId: UUID,
        prompt: String,
        workingDir: String?,
        phaseKey: String,
        cleanup: ((SessionOutcome) -> Unit)? = null,
        reserved: Boolean = false,
        readDirs: List<String> = emptyList(),
        returnStatus: PhaseStatus? = null,
        pinned: SessionLaunch? = null,
        onComplete: ((UUID, Boolean) -> Unit)? = null,
    ): Boolean =
        launch(
            TaskSessionSink(taskId, workingDir, returnStatus = returnStatus, phase = DeliveryPhase.entries.find { it.name == phaseKey }),
            prompt,
            phaseKey,
            cleanup,
            reserved,
            carrySlot = true,
            readOnly = false,
            readDirs,
            pinned,
        ) { key, success ->
            if (success) onComplete?.invoke(key, true)
        }

    /**
     * Starts a session driving an arbitrary [SessionSink] (e.g. a QA bug fix). [onDone] runs on EVERY outcome, after the slot
     * is released, so a caller can drain a queue even when a session fails. [cleanup] runs once on every terminal path,
     * including watchdog aborts; if this returns false it never runs and the caller owns any pre-provisioned resources.
     * [pinned]: as for [startSession].
     */
    fun startSessionWithSink(
        sink: SessionSink,
        prompt: String,
        phaseKey: String,
        cleanup: ((SessionOutcome) -> Unit)? = null,
        readDirs: List<String> = emptyList(),
        pinned: SessionLaunch? = null,
        onDone: ((UUID, Boolean) -> Unit)? = null,
    ): Boolean = launch(sink, prompt, phaseKey, cleanup, reserved = false, carrySlot = false, readOnly = false, readDirs, pinned, onDone = onDone)

    /**
     * [startSessionWithSink] for a run that must not write (QA hand-over, [readOnlyChoice]): the engine's read-only command,
     * or, for an engine the sandbox holds to reading, its normal command in a read-only project with no GitHub credential.
     * [pinned]: as for [startSession].
     */
    fun startReadOnlySessionWithSink(
        sink: SessionSink,
        prompt: String,
        phaseKey: String,
        readDirs: List<String>,
        cleanup: ((SessionOutcome) -> Unit)? = null,
        pinned: SessionLaunch? = null,
        onDone: ((UUID, Boolean) -> Unit)? = null,
    ): Boolean = launch(sink, prompt, phaseKey, cleanup, reserved = false, carrySlot = false, readOnly = true, readDirs, pinned, onDone)

    /**
     * Sink of a session that runs on a task without being its phase's work (e.g. merging the base branch). It writes the log
     * and moves the phase clock but never the task's status; the caller restores that from its own onDone.
     */
    fun sideSessionSink(
        taskId: UUID,
        workingDir: String?,
    ): SessionSink = TaskSessionSink(taskId, workingDir, drivesStatus = false)

    /**
     * The id ([com.synder.cruise.delivery.engine.EngineId.id]) of the engine that would run task [taskId]'s [phaseKey], for
     * engine-aware prompts.
     */
    fun engineIdFor(
        taskId: UUID,
        phaseKey: String,
    ): String = engineSelector.resolve(taskId, phaseKey).engine.id

    /**
     * Engine id for [phaseKey] on a task starting now ([EngineSelector.resolveLive]); for prompts rendered on no task, such as
     * the Prompts page preview.
     */
    fun liveEngineIdFor(phaseKey: String): String = engineSelector.resolveLive(phaseKey).engine.id

    /**
     * Engine a read-only session of task [taskId]'s [phaseKey] runs on ([EngineSelector.resolveReadOnly]): the phase's own
     * when its CLI reads only by itself or the sandbox can hold it to reading here; Claude otherwise.
     */
    fun readOnlyChoice(
        taskId: UUID,
        phaseKey: String,
    ): EngineChoice = engineSelector.resolveReadOnly(taskId, phaseKey, confinable = runs.confinedRefusal() == null)

    /**
     * Whether a read-only session reads by shell in a sandbox-mounted project (Codex, Gemini) rather than by read tools
     * (Claude); shapes what its prompt says about reading.
     */
    fun readOnlyReadsByShell(
        taskId: UUID,
        phaseKey: String,
    ): Boolean = readOnlyChoice(taskId, phaseKey).engine.readOnlyBySandbox

    /**
     * Why a session of task [taskId]'s [phaseKey] ([readOnly] or not) would be refused at launch on the engine the task keeps
     * ([LocalSessionPolicy.agentRefusal], [LocalSessionPolicy.engineRefusal]); null when it may start. Asked before preparing a
     * workspace or counting an attempt, and by side actions that answer 409 with it ([checkLaunch]). Appends [keptEngineNote]
     * when the task keeps another engine than its project's.
     */
    fun launchRefusal(
        taskId: UUID,
        phaseKey: String,
        readOnly: Boolean = false,
    ): String? {
        val choice = if (readOnly) readOnlyChoice(taskId, phaseKey) else engineSelector.resolve(taskId, phaseKey)
        val refusal =
            localSessions.agentRefusal(claude = choice.engine.id == ClaudeEngine.ID) ?: localSessions.engineRefusal(choice) ?: return null
        return withKeptNote(readOnlyRefusal(taskId, phaseKey, readOnly, choice, refusal), taskId, phaseKey, readOnly)
    }

    /**
     * [refusal] of a read-only session on [choice]. When the phase's own engine could not be held to reading here and Claude,
     * run instead, cannot either, the reason starts with what the server lacks, not with a Claude credential.
     */
    private fun readOnlyRefusal(
        taskId: UUID,
        phaseKey: String,
        readOnly: Boolean,
        choice: EngineChoice,
        refusal: String,
    ): String {
        if (!readOnly) return refusal
        val own = engineSelector.resolve(taskId, phaseKey).engine
        val unconfined = runs.confinedRefusal()?.takeIf { own.readOnlyBySandbox && own.id != choice.engine.id } ?: return refusal
        return "A session on ${own.displayName} that may only read needs the session sandbox, and $unconfined. " +
            "Claude would run it instead, but: $refusal"
    }

    /**
     * Sentence a refusal adds when the engine and model task [taskId] keeps are not its project's now ([KeptEngineNote]);
     * null when they are the same.
     */
    fun keptEngineNote(
        taskId: UUID,
        phaseKey: String,
        readOnly: Boolean = false,
    ): String? = keptEngineNote?.of(taskId, phaseKey, readOnly, confinable = runs.confinedRefusal() == null)

    /** [refusal] with [keptEngineNote]'s sentence after it, when there is one. */
    private fun withKeptNote(
        refusal: String,
        taskId: UUID,
        phaseKey: String,
        readOnly: Boolean = false,
    ): String = keptEngineNote(taskId, phaseKey, readOnly)?.let { "$refusal $it" } ?: refusal

    /**
     * Why task [taskId]'s [phaseKey] may not run on the engine and method it keeps (Codex or Gemini by subscription where the
     * platform disallows it, [LocalSessionPolicy.engineRefusal]); null when it may. For starts that ask the gate apart;
     * the launch asks again.
     */
    fun engineRefusal(
        taskId: UUID,
        phaseKey: String,
    ): String? = localSessions.engineRefusal(engineSelector.resolve(taskId, phaseKey))?.let { withKeptNote(it, taskId, phaseKey) }

    /** Throws [LocalSessionRefused] — a 409 — with [launchRefusal]'s sentence when there is one. */
    fun checkLaunch(
        taskId: UUID,
        phaseKey: String,
        readOnly: Boolean = false,
    ) {
        launchRefusal(taskId, phaseKey, readOnly)?.let { throw LocalSessionRefused(it) }
    }

    /**
     * Claims the session's slot first (the one [reserved] for its key, or a free one) and gives it back on every path that
     * ends without a session. A started session moves from the claim into [activeSessions] in one step.
     *
     * [carrySlot]: a session that ends well keeps its slot until [onDone] has run (see [endSession]), because a task's
     * completion starts its next session. A sink's onDone runs on every outcome and needs the slot free.
     */
    private fun launch(
        sink: SessionSink,
        prompt: String,
        phaseKey: String,
        cleanup: ((SessionOutcome) -> Unit)?,
        reserved: Boolean,
        carrySlot: Boolean,
        readOnly: Boolean,
        readDirs: List<String> = emptyList(),
        pinned: SessionLaunch?,
        onDone: ((UUID, Boolean) -> Unit)?,
    ): Boolean {
        val claim = claimSlot(sink.key, reserved) ?: return false
        var started = false
        try {
            started = launchIn(claim, sink, prompt, phaseKey, cleanup, carrySlot, onDone, readOnly, readDirs, pinned)
            return started
        } finally {
            if (!started) releaseSlot(claim)
        }
    }

    /**
     * The slot a launch for [key] runs in: its reservation when [reserved], else a free one under the server's and the
     * organization's ([TenantContext]) limits. Null, with the reason logged, when there is none; the caller writes nothing on the task.
     */
    private fun claimSlot(
        key: UUID,
        reserved: Boolean,
    ): SlotReservation? {
        // Read before the lock so a claim never waits on the database while holding it.
        val limit = sessionLimit()
        val organization = currentOrganization()
        val organizationLimit = organization?.let(organizationLimits::of)
        synchronized(slots) {
            if (activeSessions.containsKey(key)) {
                logger.warn { "Session already running for $key" }
                return null
            }
            val held = reservations[key]
            if (reserved) {
                if (held == null) logger.warn { "No session slot is reserved for $key any more — its start was given up" }
                return held
            }
            if (held != null) {
                logger.warn { "A start is being prepared for $key — not starting a second session under it" }
                return null
            }
            refusal(organization, organizationLimit, limit)?.let { full ->
                logger.warn { "No free session slot — ${full.reason}. Cannot start session for $key" }
                return null
            }
            return SlotReservation(key, organization).also { reservations[key] = it }
        }
    }

    private fun launchIn(
        claim: SlotReservation,
        sink: SessionSink,
        prompt: String,
        phaseKey: String,
        cleanup: ((SessionOutcome) -> Unit)?,
        carrySlot: Boolean,
        onDone: ((UUID, Boolean) -> Unit)?,
        readOnly: Boolean,
        readDirs: List<String>,
        pin: SessionLaunch?,
    ): Boolean {
        // One choice per launch: the pinned one, else the project's engine now (every executor launch comes pinned).
        val choice =
            pin?.choice ?: if (readOnly) {
                engineSelector.resolveReadOnlyLive(phaseKey, confinable = runs.confinedRefusal() == null)
            } else {
                engineSelector.resolveLive(phaseKey)
            }
        // A read-only run of an engine that cannot read only by itself: the sandbox mount holds it to reading.
        val confined = readOnly && !choice.engine.supportsReadOnly
        // Every session passes the local-session gate here: a project archived or switched off since the start, or a sandbox
        // that cannot run here, starts nothing.
        (localSessions.agentRefusal(claude = choice.engine.id == ClaudeEngine.ID) ?: localSessions.engineRefusal(choice))?.let { reason ->
            logger.warn { "Not starting a session for ${sink.key}: $reason" }
            sink.appendLog("ERROR: $reason\n")
            sink.onStartFailure()
            return false
        }
        // Fail fast on API-key auth with no key configured. Not for Claude: ClaudeCredentials judges its credential.
        if (choice.authMethod == AuthMethod.API_KEY && choice.engine.id != ClaudeEngine.ID) {
            choice.engine.apiKeyEnvVar?.let { key ->
                if (credentialResolver.resolveOrNull(key) == null) {
                    sink.appendLog("ERROR: ${choice.engine.displayName} selected with API-key auth but $key is not configured.")
                    sink.onStartFailure()
                    return false
                }
            }
        }

        val reposBasePath = deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")
        val cwd = if (sink.workingDir != null) File("$reposBasePath/${sink.workingDir}") else File(reposBasePath)
        if (!cwd.exists()) {
            if (sink.workingDir != null) {
                // A named working dir comes from workspace preparation and must exist; an empty dir would run the agent in a void.
                logger.error { "Working dir $cwd does not exist — refusing to start session for ${sink.key}" }
                sink.appendLog("ERROR: working directory ${sink.workingDir} does not exist — was the workspace prepared?")
                sink.onStartFailure()
                return false
            }
            cwd.mkdirs() // repos-base-path root only
        }
        // A read dir (e.g. a deleted task-sources snapshot) can vanish while the start is prepared, and the CLI refuses it:
        // leave it out and say so in the log.
        val readable = readDirs.filter { File(it).isDirectory }
        (readDirs - readable.toSet()).forEach { gone ->
            logger.warn { "Read dir $gone does not exist — left out of the session for ${sink.key}" }
            sink.appendLog("WARNING: $gone is gone — this session cannot read it.\n")
        }

        val maxTurns = deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)
        val command =
            if (readOnly && !confined) {
                checkNotNull(choice.engine.buildReadOnlyCommand(prompt, choice.model, maxTurns, readable)) {
                    "${choice.engine.displayName} cannot run read-only"
                }
            } else {
                choice.engine.buildCommand(prompt, choice.model, maxTurns, readable)
            }

        logger.info { "Starting ${choice.engine.displayName} session for ${sink.key} (model=${choice.model ?: "default"}) in ${cwd.absolutePath}" }
        logger.debug { "Command: ${command.take(4).joinToString(" ")} -p <prompt>" }

        // The portal's environment minus its secrets (ChildProcesses), then the project's home, caches and temp directory
        // (AgentRuns), then this session's credentials (the engine's, and the GitHub token) so the agent's `git push` / `gh` authenticate.
        val processBuilder =
            ChildProcesses
                .builder(command)
                .directory(cwd)
                .redirectErrorStream(true)
        val run =
            try {
                // A confined run goes into the sandbox whether or not the sessions' switch is on: nothing else holds it. Its skills
                // are the reading its prompt was written with, when the launch carries one.
                if (confined) runs.openConfined(processBuilder.environment(), pin?.skills) else runs.open(processBuilder.environment(), pin?.skills)
            } catch (e: Exception) {
                logger.error { "Could not prepare the session for ${sink.key}: ${e.message}" }
                sink.appendLog("ERROR: the session could not be prepared: ${e.message}\n")
                sink.onStartFailure()
                return false
            }
        // Until the session is registered a failed launch gives the run's directory back; after that its cleanup does.
        var registered = false
        try {
            // The managed GRADLE_USER_HOME has to win over an inherited one.
            val gradleHome = buildEnvironment.apply(processBuilder.environment())
            // A read-only run gets no GitHub token.
            credentialResolver.resolveOrNull(IntegrationKeys.GITHUB_TOKEN)?.takeUnless { readOnly }?.let { token ->
                // `gh` reads GH_TOKEN but git does not: with no helper, a plain HTTPS `git push` falls back to whatever the
                // container's HOME holds (one credential shared by every task, or none). So a per-process helper reads the token
                // from this process's environment, and nothing may block on a prompt: a refused credential must fail the push
                // out loud, not stall until the idle watchdog finds it.
                processBuilder.environment().putAll(GitCredentials.environment(token))
                processBuilder.environment()["GH_TOKEN"] = token
            }
            // One identity for author and committer: the task owner when they hold a token, else the portal account. A split
            // shows on GitHub as "X authored and Y committed", which this project bans.
            TaskGitHubIdentityService.currentAuthor()?.let { author ->
                processBuilder.environment()["GIT_AUTHOR_NAME"] = author.name
                processBuilder.environment()["GIT_AUTHOR_EMAIL"] = author.email
                processBuilder.environment()["GIT_COMMITTER_NAME"] = author.name
                processBuilder.environment()["GIT_COMMITTER_EMAIL"] = author.email
            }
            // Engine auth (API keys, or Claude's project subscription and config dir); one that cannot be built fails the start.
            try {
                choice.engine.injectAuthEnv(processBuilder.environment(), credentialResolver, choice.authMethod)
            } catch (e: Exception) {
                logger.error { "Could not prepare the ${choice.engine.displayName} session for ${sink.key}: ${e.message}" }
                sink.appendLog("ERROR: ${choice.engine.displayName} could not start: ${e.message}")
                sink.onStartFailure()
                return false
            }
            // What the output says about the sign-in: a Claude subscription's credit running out (ClaudeCreditWatch).
            val watch = choice.engine.watch(processBuilder.environment(), sink.taskId)

            val process =
                try {
                    processBuilder.command(run.command(command, processBuilder.environment(), cwd, readable.map(::File), confined))
                    // On the launcher's thread: started on this phase-start thread, the sandboxed run would die with it.
                    AgentProcessLauncher.start(processBuilder)
                } catch (e: Exception) {
                    logger.error { "Failed to start ${choice.engine.displayName} process: ${e.message}" }
                    sink.appendLog("ERROR: Failed to start ${choice.engine.displayName} CLI: ${e.message}")
                    sink.onStartFailure()
                    return false
                }

            process.outputStream.close()
            // The wall clock: a session that never stops printing is never idle, and the idle watchdog would never stop it.
            val tenant = TenantContext.snapshot()
            val deadline =
                SessionTimeLimit.of(deliverySettingsResolver, minute)?.let { limit ->
                    val stop = Runnable { TenantContext.runAs(tenant) { stopAtWallClock(sink, process, limit) } }
                    wallClock.schedule(stop, limit.toMillis(), TimeUnit.MILLISECONDS)
                }

            sink.onStart()
            // Its log is written in pieces from here on (SessionLogBuffer); the card still gets every line as it comes.
            val output = SessionLogBuffer(sink::appendLog)
            output.add("--- ${choice.engine.displayName} session started ---\n")
            if (run.sandboxed) output.add("--- in the session sandbox${if (confined) ", its project read-only" else ""} ---\n")
            // The prompt was written before the run opened: a run that did not get its skills says so where its reader looks.
            run.skillsProblem?.let { output.add("WARNING: $it\n") }

            val aborting = AtomicBoolean(false)
            val cleanupRunner =
                CleanupRunner { outcome ->
                    try {
                        cleanup?.invoke(outcome)
                    } finally {
                        run.close()
                    }
                }
            // The reader works for the task's project as the start did (or as nobody), not under "no tenant set".
            val thread =
                Thread {
                    TenantContext.runAs(tenant) {
                        // Whether the run recorded a pause for Claude's limit.
                        var limitReached = false
                        try {
                            val reader = process.inputStream.bufferedReader()
                            val format = choice.engine.outputFormat()
                            val answers = choice.engine.answerReader()
                            val logged = { formatted: String ->
                                if (formatted.isNotEmpty()) {
                                    val chunk = "$formatted\n"
                                    output.add(chunk)
                                    sink.wsChannelId?.let { wsPublisher.publishDeliveryUpdate(it, chunk) }
                                }
                            }
                            // Who hears the model the CLI reports, until told once.
                            var reportedTo = pin?.onReportedModel
                            while (true) {
                                // About to wait for more: the output paused, so what came goes to the log now.
                                if (!runCatching(reader::ready).getOrDefault(false)) output.flush()
                                val rawLine = reader.readLine() ?: break
                                reportedTo?.let { listener ->
                                    reportedModel(choice, rawLine, listener)?.let { reportedTo = null }
                                }
                                answers.line(rawLine)?.let(sink::onResultText)
                                watch?.line(rawLine)?.let { sentence ->
                                    limitReached = true
                                    val chunk = "\n--- $sentence ---\n"
                                    output.add(chunk)
                                    sink.wsChannelId?.let { wsPublisher.publishDeliveryUpdate(it, chunk) }
                                }
                                logged(format.line(rawLine))
                            }
                            // A line the run never finished.
                            logged(format.end())

                            val exitCode = process.waitFor()
                            if (aborting.get()) {
                                logger.info { "${choice.engine.displayName} session for ${sink.key} aborted — skipping terminal callbacks" }
                                if (releaseSlotIfOwned(sink.key, process)) cleanupRunner.runOnce(SessionOutcome.ABORTED)
                                return@Thread
                            }
                            val success = exitCode == 0
                            watch?.ended(failed = !success)
                            output.add("\n--- ${choice.engine.displayName} session ended (exit code: $exitCode) ---")
                            // All of its log is written before the session's end is.
                            output.close()
                            // Claude's limit, not the work, ended it: no failed attempt.
                            if (!success && limitReached) sink.onLimitReached(watch?.pausedKind) else sink.onFinish(success)
                            logger.info { "${choice.engine.displayName} session for ${sink.key} ended with exit code $exitCode" }

                            // Free the slot BEFORE the callback, which may start the next session at once. Remove the entry only if
                            // it still points at this process; cleanup fires only if we removed it (see releaseSlotIfOwned). A task's
                            // session that ended well keeps the slot through its completion ([carrySlot]): the start it ends in takes
                            // this slot over instead of finding another start in it.
                            val ended = endSession(sink.key, process, carry = carrySlot && success)
                            if (ended.owned) cleanupRunner.runOnce(if (success) SessionOutcome.SUCCESS else SessionOutcome.FAILURE)
                            try {
                                invokeDone(onDone, sink.key, success)
                            } finally {
                                ended.carried?.let(::releaseSlot)
                            }
                        } catch (e: InterruptedException) {
                            if (aborting.get()) {
                                if (releaseSlotIfOwned(sink.key, process)) cleanupRunner.runOnce(SessionOutcome.ABORTED)
                                return@Thread
                            }
                            output.add("\n--- ${choice.engine.displayName} session interrupted ---")
                            output.close()
                            sink.onFinish(false)
                            logger.info { "${choice.engine.displayName} session for ${sink.key} interrupted" }
                            if (releaseSlotIfOwned(sink.key, process)) cleanupRunner.runOnce(SessionOutcome.FAILURE)
                            invokeDone(onDone, sink.key, false)
                        } catch (e: Exception) {
                            if (aborting.get()) {
                                if (releaseSlotIfOwned(sink.key, process)) cleanupRunner.runOnce(SessionOutcome.ABORTED)
                                return@Thread
                            }
                            output.add("\n--- Error: ${e.message} ---")
                            output.close()
                            sink.onFinish(false)
                            logger.error { "${choice.engine.displayName} session error for ${sink.key}: ${e.message}" }
                            if (releaseSlotIfOwned(sink.key, process)) cleanupRunner.runOnce(SessionOutcome.FAILURE)
                            invokeDone(onDone, sink.key, false)
                        } finally {
                            deadline?.cancel(false)
                            // Whatever ended the reader, nothing it read stays unwritten.
                            output.close()
                        }
                    }
                }.apply {
                    name = "agent-session-${sink.key}"
                    isDaemon = true
                }

            // Register BEFORE starting the thread so the reader and stop/abort always find the session (an instant-exit process
            // would otherwise leak its slot and dodge cleanup). The claim it replaces goes in the same step: counted once.
            synchronized(slots) {
                reservations.remove(sink.key, claim)
                activeSessions[sink.key] =
                    AgentSession(
                        sink.key,
                        process,
                        thread,
                        onDone,
                        aborting,
                        cleanupRunner,
                        deadline = deadline,
                        projectId = tenant.tenant?.projectId,
                        gradleHome = gradleHome,
                        sandboxed = run.sandboxed,
                        // The claim's organization, not the thread's: a carried slot stays its own.
                        orgId = claim.orgId,
                        output = output,
                    )
            }
            registered = true
            thread.start()
            return true
        } finally {
            if (!registered) run.close()
        }
    }

    /**
     * The model [rawLine] says the run is on, told to [listener]; null if it says none. A failure is logged and taken for
     * no answer: a run's record never stops the run.
     */
    private fun reportedModel(
        choice: EngineChoice,
        rawLine: String,
        listener: (String) -> Unit,
    ): String? =
        try {
            choice.engine.reportedModel(rawLine)?.also(listener)
        } catch (e: Exception) {
            logger.warn { "Could not record the model ${choice.engine.displayName} reported: ${e.message}" }
            null
        }

    private fun invokeDone(
        onDone: ((UUID, Boolean) -> Unit)?,
        key: UUID,
        success: Boolean,
    ) {
        try {
            onDone?.invoke(key, success)
        } catch (e: Exception) {
            logger.warn { "Lifecycle onDone failed for $key: ${e.message}" }
        }
    }

    /** Task-backed sink; without [drivesStatus] it is a [sideSessionSink]: everything but the status. */
    private inner class TaskSessionSink(
        override val taskId: UUID,
        override val workingDir: String?,
        private val drivesStatus: Boolean = true,
        /** Status a side session borrowed, given back when Claude's limit ends it; null for the phase's own run. */
        private val returnStatus: PhaseStatus? = null,
        /** The phase the session runs for; null when its key names none, and then its end asks only that the task is RUNNING. */
        private val phase: DeliveryPhase? = null,
    ) : SessionSink {
        override val key: UUID = taskId
        override val wsChannelId: String = taskId.toString()

        override fun onStart() {
            if (drivesStatus) updateStatus(taskId, PhaseStatus.RUNNING)
            phaseTimeline.markStarted(taskId)
        }

        override fun onStartFailure() {
            if (drivesStatus) updateStatus(taskId, PhaseStatus.FAILED)
        }

        override fun appendLog(text: String) = this@AgentSessionManager.appendLog(taskId, text)

        /**
         * The session's end: WAITING_APPROVAL or FAILED, and the phase's finish on its clock, written in one step on the task
         * as it is then and only while it is still RUNNING in the session's phase ([endsHere]). A Stop, a watchdog, a full
         * rework or a move that came first stands: written over, a stopped phase would read as work to approve and the
         * completion that follows would hand it on, and a phase the task moved to would have its run ended and its clock
         * stopped by a session that was not its own.
         */
        override fun onFinish(success: Boolean) {
            if (!drivesStatus) return phaseTimeline.markCompleted(taskId)
            val status = if (success) PhaseStatus.WAITING_APPROVAL else PhaseStatus.FAILED
            val ended =
                try {
                    taskWriter.update(taskId) { fresh ->
                        if (!endsHere(fresh)) return@update false
                        fresh.phaseStatus = status
                        phaseTimeline.stampCompleted(fresh)
                        true
                    } == true
                } catch (e: Exception) {
                    logger.warn { "Failed to update status for $taskId: ${e.message}" }
                    return
                }
            if (!ended) logger.info { "Session for $taskId ended after its task left ${phase ?: "its phase"} or stopped running — left as it is" }
        }

        /**
         * Claude's limit ended the run: the task waits for its subscription, with no attempt counted. A side session gives back
         * the borrowed status; the phase's own run goes back to the front of the queue ([DeliveryQueueService.waitForSubscription]).
         * Only while the task is still RUNNING in the session's phase ([endsHere]), and so is the phase's clock stopped. A sink
         * that leaves status to its caller ends as any failed session.
         */
        override fun onLimitReached(kind: ClaudePauseKind?) {
            if (!drivesStatus) return onFinish(false)
            val waits =
                try {
                    taskWriter.update(taskId) { fresh ->
                        if (!endsHere(fresh)) return@update false
                        val borrowed = returnStatus
                        if (borrowed != null) fresh.phaseStatus = borrowed else DeliveryQueueService.waitForSubscription(fresh)
                        phaseTimeline.stampCompleted(fresh)
                        true
                    } == true
                } catch (e: Exception) {
                    logger.warn { "Failed to put $taskId back to wait for its Claude subscription: ${e.message}" }
                    false
                }
            if (waits) appendLog(taskId, "\n--- ${ClaudeCreditPauses.limitReached(kind)} ---\n")
        }

        /** Whether [fresh] is still RUNNING in the phase this session runs for: what the session's end may write onto. */
        private fun endsHere(fresh: DeliveryTask): Boolean = fresh.phaseStatus == PhaseStatus.RUNNING && (phase == null || fresh.phase == phase)
    }

    /**
     * Stops [sink]'s session if it is still [process] at its wall clock ([limit], `delivery.session-max-minutes`): logs the
     * reason and kills the CLI and its process tree; reused Gradle daemons are stopped apart ([stopGradleDaemonsIfIdle]).
     * Not an abort: it ends as a failed session does and nothing restarts it by itself. A session that ended or was
     * aborted meanwhile is left alone.
     */
    private fun stopAtWallClock(
        sink: SessionSink,
        process: Process,
        limit: Duration,
    ) {
        val session = activeSessions[sink.key]?.takeIf { it.process === process } ?: return
        if (session.aborting.get() || !process.isAlive) return
        logger.warn { "Session for ${sink.key} ran for ${limit.readable()}, its wall clock — stopping it and every process it started" }
        val line = "\n--- ${wallClockLine(limit)} ---\n"
        // After what the session printed so far, as the reader writes it: the session ends right after, and its end writes it all.
        session.output?.add(line) ?: sink.appendLog(line)
        sink.wsChannelId?.let { wsPublisher.publishDeliveryUpdate(it, line) }
        ProcessTree.kill(process)
        stopGradleDaemonsIfIdle(session, "the wall clock of ${sink.key}")
    }

    /**
     * Stops the Gradle daemons of [stopped]'s project ([GradleDaemons]) once no other session of it runs, now or when the stop
     * comes to run. They are not in the process tree: the `./gradlew` client exits and the daemon is re-parented to the
     * portal's JVM, where later builds reuse it. Managed Gradle home only. Best effort.
     */
    private fun stopGradleDaemonsIfIdle(
        stopped: AgentSession,
        why: String,
    ) {
        // A sandboxed session's daemons were in its PID namespace, and went with it.
        if (stopped.sandboxed) return
        val home = stopped.gradleHome ?: return
        val idle = { activeSessions.values.none { it !== stopped && it.projectId == stopped.projectId && it.process.isAlive } }
        if (!idle()) return
        gradleDaemons.stopLater(home, why, idle)
    }

    /**
     * Force-kills a session and suppresses its terminal callbacks via [AgentSession.aborting], so the caller decides the next
     * state. The one way the portal kills a session: one left to end on its own would write FAILED and stop the phase clock
     * after its replacement had started. Returns false if no live session was found.
     */
    fun abortSession(key: UUID): Boolean {
        val session = activeSessions[key] ?: return false
        logger.info { "Aborting agent session for $key" }
        session.aborting.set(true)
        val owned = activeSessions.remove(key, session)
        session.deadline?.cancel(false)
        // The CLI and the processes in its tree (build client, npm, shell) outlive a CLI-only kill; a reused daemon is stopped apart.
        ProcessTree.kill(session.process)
        // What it printed is in its log before the caller writes why it stopped; a line its reader still reads goes as it comes.
        session.output?.close()
        stopGradleDaemonsIfIdle(session, "the abort of $key")
        session.thread.interrupt()
        // Fire ABORTED only if we removed the entry; if the reader finished first, its outcome stands.
        if (owned) session.cleanup.runOnce(SessionOutcome.ABORTED)
        return true
    }

    fun isSessionActive(taskId: UUID): Boolean = activeSessions.containsKey(taskId)

    @PreDestroy
    fun shutDown() {
        wallClock.shutdownNow()
    }

    /**
     * Removes this process's session from the slot map; true if WE removed it. Whoever removes it (this or [abortSession])
     * owns the terminal [SessionOutcome]; the loser stays silent, so a race never records two outcomes.
     */
    private fun releaseSlotIfOwned(
        taskId: UUID,
        process: Process,
    ): Boolean {
        val current = activeSessions[taskId] ?: return false
        return current.process === process && activeSessions.remove(taskId, current)
    }

    /** What ending a session did: whether it was this process's to remove, and the slot it kept for its completion. */
    private class SessionEnd(
        val owned: Boolean,
        val carried: SlotReservation?,
    )

    /**
     * [releaseSlotIfOwned], keeping the slot when [carry]: a reservation for [key] replaces the session in the same step, for
     * the completion to start the task's next session in ([reserveSlot]); still the session's organization's. None when the
     * key already holds one.
     */
    private fun endSession(
        key: UUID,
        process: Process,
        carry: Boolean,
    ): SessionEnd =
        synchronized(slots) {
            val organization = activeSessions[key]?.orgId
            if (!releaseSlotIfOwned(key, process)) return SessionEnd(owned = false, carried = null)
            val carried =
                if (carry && !reservations.containsKey(key)) SlotReservation(key, organization).also { reservations[key] = it } else null
            SessionEnd(owned = true, carried = carried)
        }

    /** The slots in use: live sessions and reservations together — what every "is there a free slot" check reads. */
    fun getActiveSessionCount(): Int = synchronized(slots) { slotsInUse() }

    /** The slots organization [orgId] holds now: its live sessions and its reservations together — what its own limit counts. */
    fun activeSessionCount(orgId: UUID): Int = synchronized(slots) { slotsInUseBy(orgId) }

    /** `delivery.max-concurrent-sessions`: how many slots there are. */
    fun sessionLimit(): Int = deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)

    /**
     * Why a start of the current thread's organization ([TenantContext]) would find no free slot (its own limit, or the
     * server's); null when it would. Asked by what starts work of its own accord ([DeliveryQueueService.processQueue],
     * [DeliveryStartupReconciler]) and to explain a failed launch ([JiraHandoverService]); the claim decides.
     */
    fun slotRefusal(): NoFreeSessionSlot? {
        val limit = sessionLimit()
        val organization = currentOrganization()
        val organizationLimit = organization?.let(organizationLimits::of)
        return synchronized(slots) { refusal(organization, organizationLimit, limit) }
    }

    /**
     * Whether the current organization holds as many slots as its own limit allows; false with none (the server's limit
     * is asked apart).
     */
    fun organizationFull(): Boolean = slotRefusal()?.organization == true

    /**
     * Holds a slot for [key] until its session starts ([startSession] with `reserved`) or [releaseSlot]. Throws
     * [NoFreeSessionSlot], taking nothing, when no slot is free for the current organization ([TenantContext]).
     *
     * A key that already holds a slot needs no second one: Retry & continue reserves before it kills the session it replaces,
     * and the autopilot's next phase takes over the carried slot. An existing reservation is replaced (its old holder's
     * [releaseSlot] does nothing): one start per task is prepared at a time, so an older one is a leftover.
     */
    fun reserveSlot(key: UUID): SlotReservation {
        val limit = sessionLimit()
        val organization = currentOrganization()
        val organizationLimit = organization?.let(organizationLimits::of)
        synchronized(slots) {
            if (holdsSlot(key)) {
                val held = reservations[key]?.orgId ?: activeSessions[key]?.orgId
                return SlotReservation(key, held).also { reservations[key] = it }
            }
            refusal(organization, organizationLimit, limit)?.let { throw it }
            return SlotReservation(key, organization).also { reservations[key] = it }
        }
    }

    /** Gives [reservation] back, unless a launch took it over or a later reservation for its key replaced it. */
    fun releaseSlot(reservation: SlotReservation) {
        synchronized(slots) { reservations.remove(reservation.key, reservation) }
    }

    /**
     * Whether [key] holds a slot: a live session or a start being prepared. Ask this, not [isSessionActive], when starting
     * sessions on a task of our own accord.
     */
    fun isBusy(key: UUID): Boolean = synchronized(slots) { holdsSlot(key) }

    private fun holdsSlot(key: UUID): Boolean = activeSessions.containsKey(key) || reservations.containsKey(key)

    /** Distinct keys: a key that holds a reservation while its old session is still being killed is one slot, not two. */
    private fun slotsInUse(): Int = (activeSessions.keys + reservations.keys).size

    /** [slotsInUse] of organization [orgId]'s alone. Guarded by [slots]. */
    private fun slotsInUseBy(orgId: UUID): Int =
        (
            activeSessions.values.filter { it.orgId == orgId }.map { it.key } +
                reservations.values.filter { it.orgId == orgId }.map { it.key }
        ).toSet().size

    /**
     * Why no new slot can be taken for [organization]: its own limit first (it stays reached when the server frees a slot),
     * then the server's. Guarded by [slots].
     */
    private fun refusal(
        organization: UUID?,
        organizationLimit: Int?,
        limit: Int,
    ): NoFreeSessionSlot? =
        when {
            organization != null && organizationLimit != null && slotsInUseBy(organization) >= organizationLimit ->
                NoFreeSessionSlot(organizationLimit, organization = true)
            slotsInUse() >= limit -> NoFreeSessionSlot(limit)
            else -> null
        }

    /** The organization the current thread works for; none for the platform's own work, nobody's, or with no tenant set. */
    private fun currentOrganization(): UUID? = TenantContext.get()?.takeUnless { it.isPlatform }?.orgId

    /**
     * Appends a piece of output ([SessionLogBuffer]) to the task's row in one statement and stamps its activity. A load and
     * save would write the row from a copy stale the moment anything else wrote the task.
     */
    private fun appendLog(
        taskId: UUID,
        text: String,
    ) {
        try {
            taskLog.append(taskId, text, activity = true)
        } catch (e: Exception) {
            logger.warn { "Failed to append log for $taskId: ${e.message}" }
        }
    }

    private fun updateStatus(
        taskId: UUID,
        status: PhaseStatus,
    ) {
        try {
            taskWriter.update(taskId) { it.phaseStatus = status }
        } catch (e: Exception) {
            logger.warn { "Failed to update status for $taskId: ${e.message}" }
        }
    }
}

/** What a session's log says when its wall clock stopped it, [limit] after it started. */
internal fun wallClockLine(limit: Duration): String =
    "stopped: this session ran for ${limit.readable()}, the longest a session may run (Platform settings → Watchdog → " +
        "Session time limit) — it ends as failed and is not started again by itself"
