package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.ClaudePauseKind
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.AgentEngine
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeCreditPauses
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.ClaudeSubscriptions
import com.synder.cruise.delivery.engine.CodexEngine
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.engine.EngineSubscriptionPolicy
import com.synder.cruise.delivery.engine.RunWatch
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.shared.process.ProcessTreeTest
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.time.Instant
import java.util.Collections
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

private fun anyInstant(): Instant = ArgumentMatchers.any(Instant::class.java) ?: Instant.EPOCH

private fun <T> eqTo(value: T): T = ArgumentMatchers.eq(value) ?: value

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

@ExtendWith(MockitoExtension::class)
class AgentSessionManagerTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var wsPublisher: WebSocketEventPublisher

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock lateinit var engineSelector: EngineSelector

    @Mock lateinit var buildEnvironment: AgentBuildEnvironment

    @Mock lateinit var localSessions: LocalSessionPolicy

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    private fun manager(gradleDaemons: GradleDaemons = GradleDaemons()) =
        AgentSessionManager(
            taskWriter(taskRepository),
            wsPublisher,
            credentialResolver,
            deliverySettingsResolver,
            engineSelector,
            PhaseTimeline(taskWriter(taskRepository), taskLog),
            buildEnvironment,
            taskLog,
            localSessions,
            gradleDaemons,
        )

    /** A task the manager can load by its id, as a session's start and end do. */
    private fun storedTask(): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-3", summary = "s", phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.PENDING)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        return task
    }

    @Test
    fun `abortSession returns false for an unknown key`() {
        assertFalse(manager().abortSession(UUID.randomUUID()))
    }

    @Test
    fun `abortSession kills a live session, removes it, and sets the aborting flag`() {
        val mgr = manager()
        val key = UUID.randomUUID()
        val process = ProcessBuilder("sleep", "30").start()
        val session = AgentSession(key, process, Thread {}.apply { isDaemon = true }, onDone = null)
        mgr.activeSessions[key] = session

        val result = mgr.abortSession(key)

        assertTrue(result)
        assertFalse(mgr.isSessionActive(key))
        assertTrue(session.aborting.get())
        assertTrue(process.waitFor(5, TimeUnit.SECONDS)) // destroyForcibly ended it
    }

    @Test
    fun `abortSession runs the cleanup hook exactly once with ABORTED`() {
        val mgr = manager()
        val key = UUID.randomUUID()
        val process = ProcessBuilder("sleep", "30").start()
        val outcomes = mutableListOf<SessionOutcome>()
        val session =
            AgentSession(
                key,
                process,
                Thread {}.apply { isDaemon = true },
                onDone = null,
                cleanup = CleanupRunner { outcomes.add(it) },
            )
        mgr.activeSessions[key] = session

        mgr.abortSession(key)
        session.cleanup.runOnce(SessionOutcome.FAILURE) // a later thread-path call must be a no-op

        assertEquals(listOf(SessionOutcome.ABORTED), outcomes)
    }

    @Test
    fun `CleanupRunner swallows exceptions and stays once-only`() {
        var calls = 0
        val runner =
            CleanupRunner {
                calls++
                throw RuntimeException("boom")
            }
        runner.runOnce(SessionOutcome.SUCCESS) // must not throw
        runner.runOnce(SessionOutcome.SUCCESS)
        assertEquals(1, calls)
    }

    // ── Real-launch cleanup paths ────────────────────────────────────────────────

    @TempDir
    lateinit var tempRepos: File

    /** Engine double whose "CLI" is a real trivial process (true/false/sleep) — instant, deterministic. */
    private class FakeEngine(
        private val argv: List<String>,
    ) : AgentEngine {
        override val id = "fake"
        override val displayName = "Fake"
        override val modelsSetting = "delivery.test-models"
        override val supportedAuth = listOf(AuthMethod.SUBSCRIPTION)
        override val apiKeyEnvVar: String? = null

        override fun buildCommand(
            prompt: String,
            model: String?,
            maxTurns: Int,
        ): List<String> = argv

        override fun formatOutputLine(rawLine: String): String = rawLine

        override fun injectAuthEnv(
            env: MutableMap<String, String>,
            creds: CredentialResolver,
            method: AuthMethod,
        ) {
        }
    }

    /** A read-only engine double: its normal command is never the one to run, and a line `RESULT:<text>` is its answer. */
    private class ReadOnlyEngine(
        private val argv: List<String>,
    ) : AgentEngine {
        override val id = "fake-read-only"
        override val displayName = "Fake"
        override val modelsSetting = "delivery.test-models"
        override val supportedAuth = listOf(AuthMethod.SUBSCRIPTION)
        override val apiKeyEnvVar: String? = null
        override val supportsReadOnly = true

        override fun buildCommand(
            prompt: String,
            model: String?,
            maxTurns: Int,
        ): List<String> = listOf("false")

        override fun buildReadOnlyCommand(
            prompt: String,
            model: String?,
            maxTurns: Int,
            readDirs: List<String>,
        ): List<String> = argv

        override fun resultText(rawLine: String): String? = rawLine.takeIf { it.startsWith("RESULT:") }?.removePrefix("RESULT:")

        override fun formatOutputLine(rawLine: String): String = rawLine

        override fun injectAuthEnv(
            env: MutableMap<String, String>,
            creds: CredentialResolver,
            method: AuthMethod,
        ) {
        }
    }

    /** An engine that runs `true` and keeps the directories each session was allowed to read besides its own. */
    private class ReadDirsEngine : AgentEngine {
        val readDirs: MutableList<List<String>> = Collections.synchronizedList(mutableListOf())
        override val id = "fake-read-dirs"
        override val displayName = "Fake"
        override val modelsSetting = "delivery.test-models"
        override val supportedAuth = listOf(AuthMethod.SUBSCRIPTION)
        override val apiKeyEnvVar: String? = null

        override fun buildCommand(
            prompt: String,
            model: String?,
            maxTurns: Int,
        ): List<String> = listOf("true")

        override fun buildCommand(
            prompt: String,
            model: String?,
            maxTurns: Int,
            readDirs: List<String>,
        ): List<String> {
            this.readDirs += readDirs
            return listOf("true")
        }

        override fun formatOutputLine(rawLine: String): String = rawLine

        override fun injectAuthEnv(
            env: MutableMap<String, String>,
            creds: CredentialResolver,
            method: AuthMethod,
        ) {
        }
    }

    /** Minimal sink with no DB side effects. */
    private fun recordingSink(key: UUID) =
        object : SessionSink {
            override val key: UUID = key
            override val workingDir: String? = null
            override val wsChannelId: String? = null

            override fun onStart() {}

            override fun onStartFailure() {}

            override fun appendLog(text: String) {}

            override fun onFinish(success: Boolean) {}
        }

    private fun stubLaunchEnv(
        argv: List<String>,
        githubToken: String? = null,
    ) {
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)).thenReturn(100)
        `when`(engineSelector.resolveLive(anyString()))
            .thenReturn(EngineChoice(FakeEngine(argv), model = null, authMethod = AuthMethod.SUBSCRIPTION))
        `when`(credentialResolver.resolveOrNull("GITHUB_TOKEN")).thenReturn(githubToken)
    }

    /** A sink that keeps what the session printed. */
    private fun printingSink(
        key: UUID,
        printed: MutableList<String>,
    ) = object : SessionSink {
        override val key: UUID = key
        override val workingDir: String? = null
        override val wsChannelId: String? = null

        override fun onStart() {}

        override fun onStartFailure() {}

        override fun appendLog(text: String) {
            printed += text
        }

        override fun onFinish(success: Boolean) {}
    }

    /**
     * The environment is built without the portal's secrets and the session's own credentials are added after it. The
     * other way round, the GitHub token — named like a secret too — would never reach the agent, and no pull request
     * would ever be opened.
     */
    @Test
    fun `the session's GitHub token and credential helper reach the agent, after the portal's secrets are left out`() {
        stubLaunchEnv(listOf("/usr/bin/env"), githubToken = "ghp_owner")
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val ended = CountDownLatch(1)

        manager().startSessionWithSink(printingSink(UUID.randomUUID(), printed), "p", "IMPLEMENT", cleanup = { ended.countDown() })

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        val environment = printed.joinToString("").lines().filter { '=' in it }
        for (expected in listOf("GITHUB_TOKEN=ghp_owner", "GH_TOKEN=ghp_owner", "GIT_CONFIG_COUNT=2", "GIT_TERMINAL_PROMPT=0")) {
            assertTrue(expected in environment, "$expected missing from $environment")
        }
    }

    /** A Claude session runs with what its project's Claude environment puts in — here a stand-in `claude` prints it. */
    @Test
    fun `a Claude session signs in with its project's subscription and config directory`() {
        val cli = File(tempRepos, "claude").apply { writeText("#!/bin/sh\nenv\n") }.apply { setExecutable(true) }
        val claude =
            ClaudeEngine({ env ->
                env["CLAUDE_CODE_OAUTH_TOKEN"] = "project-token"
                env["CLAUDE_CONFIG_DIR"] = "/repos/.projects/acme-web/.claude-cli"
            }) { cli.absolutePath }
        launchesOn(claude)
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val ended = CountDownLatch(1)

        manager().startSessionWithSink(printingSink(UUID.randomUUID(), printed), "p", "IMPLEMENT", cleanup = { ended.countDown() })

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        val environment = printed.joinToString("").lines()
        assertTrue("CLAUDE_CODE_OAUTH_TOKEN=project-token" in environment, "token missing from $environment")
        assertTrue("CLAUDE_CONFIG_DIR=/repos/.projects/acme-web/.claude-cli" in environment, "config dir missing from $environment")
    }

    /**
     * A session's output is watched for its subscription's credit running out: every line reaches the watch,
     * the pause's sentence lands in the session's log where the CLI said it, and the watch hears how the session ended.
     */
    @Test
    fun `a Claude session's output is watched, and the pause's sentence lands in its log`() {
        val out = """{"type":"result","subtype":"success","is_error":true,"result":"Credit balance is too low"}"""
        val cli = File(tempRepos, "claude").apply { writeText("#!/bin/sh\necho 'working'\necho '$out'\nexit 1\n") }
        cli.setExecutable(true)
        val heard = Collections.synchronizedList(mutableListOf<String>())
        val ends = Collections.synchronizedList(mutableListOf<Boolean>())
        val watchedWith = Collections.synchronizedList(mutableListOf<Map<String, String>>())
        val watch =
            object : RunWatch {
                override fun line(rawLine: String): String? = rawLine.also { heard += it }.takeIf { "Credit balance" in it }?.let { "PAUSED" }

                override fun ended(failed: Boolean) {
                    ends += failed
                }
            }
        launchesOn(
            ClaudeEngine({ it["CLAUDE_CODE_OAUTH_TOKEN"] = "project-token" }, { env, _ -> watch.also { watchedWith += env } }) { cli.absolutePath },
        )
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val ended = CountDownLatch(1)

        manager().startSessionWithSink(printingSink(UUID.randomUUID(), printed), "p", "IMPLEMENT", cleanup = { ended.countDown() })

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        assertEquals(listOf("working", out), heard.toList())
        assertEquals(listOf(true), ends.toList())
        assertEquals("project-token", watchedWith.single()["CLAUDE_CODE_OAUTH_TOKEN"])
        val log = printed.joinToString("")
        assertTrue(log.indexOf("--- PAUSED ---") in 0 until log.indexOf("session ended (exit code: 1)"), log)
    }

    /**
     * An engine double whose run's watch records a pause — of [kind], as a Claude run's watch says it — on the line that says
     * the usage limit was reached.
     */
    private class PausingEngine(
        private val argv: List<String>,
        private val kind: ClaudePauseKind? = null,
    ) : AgentEngine {
        override val id = "fake-pausing"
        override val displayName = "Fake"
        override val modelsSetting = "delivery.test-models"
        override val supportedAuth = listOf(AuthMethod.SUBSCRIPTION)
        override val apiKeyEnvVar: String? = null

        override fun buildCommand(
            prompt: String,
            model: String?,
            maxTurns: Int,
        ): List<String> = argv

        override fun formatOutputLine(rawLine: String): String = rawLine

        override fun injectAuthEnv(
            env: MutableMap<String, String>,
            creds: CredentialResolver,
            method: AuthMethod,
        ) {
        }

        override fun watch(
            environment: Map<String, String>,
            taskId: UUID?,
        ): RunWatch =
            object : RunWatch {
                private var paused = false

                override val pausedKind: ClaudePauseKind? get() = kind.takeIf { paused }

                override fun line(rawLine: String): String? = "PAUSED".takeIf { "usage limit reached" in rawLine }?.also { paused = true }

                override fun ended(failed: Boolean) {}
            }
    }

    /** Starts [task]'s session on [engine] — a side session's when [borrowed] — and waits for its whole end. */
    private fun runToTheEnd(
        task: DeliveryTask,
        engine: AgentEngine,
        borrowed: PhaseStatus? = null,
    ): List<Boolean> {
        launchesOn(engine)
        val completions = Collections.synchronizedList(mutableListOf<Boolean>())
        val ended = CountDownLatch(1)
        manager().startSession(task.id!!, "p", null, "IMPLEMENT", cleanup = { ended.countDown() }, returnStatus = borrowed) { _, success ->
            completions += success
        }
        assertTrue(ended.await(10, TimeUnit.SECONDS))
        return completions
    }

    private val limitReachedRun = listOf("/bin/sh", "-c", "echo 'working'; echo 'Claude AI usage limit reached'; exit 1")

    /**
     * A phase's own session that Claude's limit ended costs no failed attempt. The phase goes back to the front
     * of the queue, keeping a start that continues it once the subscription resumes; no restart, resume or failed start is
     * counted; the log says why, once; and nothing hands the phase on.
     */
    @Test
    fun `a phase's session that Claude's limit ends waits at the front of the queue to continue, with no counter moved`() {
        val task =
            storedTask().apply {
                watchdogRestarts = 2
                reconcileResumes = 1
                queueStartFailures = 3
            }

        val completions = runToTheEnd(task, PausingEngine(limitReachedRun))

        assertEquals(PhaseStatus.PENDING, task.phaseStatus)
        assertTrue(task.queued)
        assertEquals(Instant.EPOCH, task.queuedAt, "ahead of every task that waits")
        val start = StartRequest.decode(task.startRequest)
        assertTrue(start != null && start.continueMode && start.phase == DeliveryPhase.IMPLEMENT, "$start")
        assertEquals(listOf(2, 1, 3), listOf(task.watchdogRestarts, task.reconcileResumes, task.queueStartFailures))
        val log = taskLog.textAppendedTo(task)
        assertEquals(1, log.split(ClaudeCreditPauses.LIMIT_REACHED).size - 1, log)
        assertTrue(log.indexOf("--- PAUSED ---") in 0 until log.indexOf(ClaudeCreditPauses.LIMIT_REACHED), log)
        assertTrue(completions.isEmpty(), "nothing hands the phase on")
        assertTrue(task.phaseTimings.single().completedAt != null, "the phase clock stopped, as a session's end does")
    }

    /** A side session that Claude's limit ended gives back the status it borrowed: what started it starts it again later. */
    @Test
    fun `a side session that Claude's limit ends gives the task back the status it borrowed, not FAILED`() {
        val task = storedTask()

        runToTheEnd(task, PausingEngine(limitReachedRun), borrowed = PhaseStatus.WAITING_APPROVAL)

        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        assertFalse(task.queued)
        assertNull(task.startRequest)
        assertTrue(taskLog.textAppendedTo(task).contains(ClaudeCreditPauses.LIMIT_REACHED))
    }

    /**
     * Claude API key: a session that a pause of its API key ended waits as a subscription's does, and its log says
     * it waits for the key; a subscription's pause says what it always said.
     */
    @Test
    fun `a session that an API key's pause ends says it waits for the key, and a subscription's as before`() {
        val onKey = storedTask()

        runToTheEnd(onKey, PausingEngine(limitReachedRun, ClaudePauseKind.INVALID_KEY), borrowed = PhaseStatus.WAITING_APPROVAL)

        assertEquals(PhaseStatus.WAITING_APPROVAL, onKey.phaseStatus)
        val log = taskLog.textAppendedTo(onKey)
        assertTrue(log.contains("--- Claude's API key was paused — the task waits for the key to resume. ---"), log)
        assertFalse(log.contains(ClaudeCreditPauses.LIMIT_REACHED), log)
        assertEquals(ClaudeCreditPauses.LIMIT_REACHED, ClaudeCreditPauses.limitReached(ClaudePauseKind.USAGE_LIMIT))
        assertEquals(ClaudeCreditPauses.LIMIT_REACHED, ClaudeCreditPauses.limitReached(null))
        listOf(ClaudePauseKind.CREDIT, ClaudePauseKind.INVALID_KEY, ClaudePauseKind.RATE_LIMIT).forEach {
            assertEquals(ClaudeCreditPauses.API_KEY_LIMIT_REACHED, ClaudeCreditPauses.limitReached(it))
        }
    }

    /**
     * A phase's session whose subscription token the API refused waits at the front of the queue, as a usage limit's does —
     * no failed attempt — and its log says it waits for a new token.
     */
    @Test
    fun `a phase's session whose token was refused waits at the front of the queue for a new token`() {
        val task = storedTask()

        val completions = runToTheEnd(task, PausingEngine(limitReachedRun, ClaudePauseKind.INVALID_TOKEN))

        assertEquals(PhaseStatus.PENDING, task.phaseStatus)
        assertTrue(task.queued)
        val log = taskLog.textAppendedTo(task)
        assertTrue(log.contains("--- Claude's subscription token was refused — the task waits for a manager to replace the token. ---"), log)
        assertFalse(log.contains(ClaudeCreditPauses.LIMIT_REACHED), log)
        assertTrue(completions.isEmpty(), "nothing hands the phase on")
    }

    /** Only the limit: a run that fails for any other reason fails as it always did. */
    @Test
    fun `a session that fails without reaching Claude's limit still fails`() {
        val task = storedTask()

        runToTheEnd(task, PausingEngine(listOf("/bin/sh", "-c", "echo 'compile error'; exit 1")))

        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertFalse(task.queued)
        assertFalse(taskLog.textAppendedTo(task).contains(ClaudeCreditPauses.LIMIT_REACHED))
    }

    // ── The session's own end, and what was done to its task meanwhile ───────────

    /**
     * Runs an IMPLEMENT session of a new task on [engine] to its whole end, with [meanwhile] done to the task right before
     * the session's end reads it: on the session's own thread, so past the point where an abort would have silenced that
     * end — what a Stop or a move committed in that moment looks like to it. The session's start, which wrote RUNNING, ran
     * on this thread and is not touched.
     */
    private fun endAfter(
        engine: AgentEngine,
        meanwhile: (DeliveryTask) -> Unit,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-4", summary = "s", phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.PENDING)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        val starter = Thread.currentThread()
        val done = AtomicBoolean(false)
        `when`(taskRepository.findById(task.id!!)).thenAnswer {
            if (Thread.currentThread() !== starter && done.compareAndSet(false, true)) meanwhile(task)
            Optional.of(task)
        }
        launchesOn(engine)
        val ended = CountDownLatch(1)

        assertTrue(manager().startSession(task.id!!, "p", null, "IMPLEMENT", cleanup = { ended.countDown() }))

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        assertTrue(done.get(), "the session's end read the task")
        return task
    }

    @Test
    fun `a session that ends with its task still running in its phase leaves it waiting for approval, its clock stopped`() {
        val task = endAfter(FakeEngine(listOf("true"))) {}

        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        assertTrue(task.phaseTimings.single().completedAt != null, "the phase clock stopped")
    }

    /**
     * A Stop that lands while the session is ending on its own wrote FAILED. The session's end writes nothing over it: a
     * WAITING_APPROVAL there would read as work to approve, and the completion that follows would hand the stopped phase on.
     */
    @Test
    fun `a session that ends after a Stop leaves the task as the Stop left it`() {
        val task = endAfter(FakeEngine(listOf("true"))) { it.phaseStatus = PhaseStatus.FAILED }

        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
    }

    /** Moved meanwhile — a full rework, a close as done — and running another phase: that run is not this session's to end. */
    @Test
    fun `a session that ends after its task moved to another phase writes nothing onto the phase it is in now`() {
        val task =
            endAfter(FakeEngine(listOf("false"))) {
                it.phase = DeliveryPhase.REVIEW
                it.phaseTimings.add(DeliveryPhaseTiming(taskId = it.id!!, phase = DeliveryPhase.REVIEW, startedAt = Instant.now()))
            }

        assertEquals(PhaseStatus.RUNNING, task.phaseStatus, "REVIEW's run is not failed by IMPLEMENT's session")
        assertNull(task.phaseTimings.single { it.phase == DeliveryPhase.REVIEW }.completedAt, "nor is REVIEW's clock stopped")
    }

    /** Claude's limit ends a session whose task has moved on and runs another phase: that phase is not sent back to the queue. */
    @Test
    fun `a session that Claude's limit ends after its task moved to another phase leaves that phase as it is`() {
        val task = endAfter(PausingEngine(limitReachedRun)) { it.phase = DeliveryPhase.REVIEW }

        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertFalse(task.queued)
        assertFalse(taskLog.textAppendedTo(task).contains(ClaudeCreditPauses.LIMIT_REACHED))
    }

    /** A task's session tells the watch its task — what the pause it may find names; another sink tells it none. */
    @Test
    fun `a task's sessions name their task to the watch`() {
        val taskId = UUID.randomUUID()

        assertEquals(taskId, manager().sideSessionSink(taskId, null).taskId)
        assertNull(printingSink(UUID.randomUUID(), mutableListOf()).taskId)
    }

    /** No subscription for the project: the session does not start, its log says why, and its slot is free again. */
    @Test
    fun `a session whose sign-in cannot be put together does not start and says why`() {
        launchesOn(ClaudeEngine({ throw IllegalStateException(ClaudeSubscriptions.REQUIRED) }) { "claude" })
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val mgr = manager()

        val started = mgr.startSessionWithSink(printingSink(UUID.randomUUID(), printed), "p", "IMPLEMENT")

        assertFalse(started)
        assertTrue(printed.joinToString("").contains("ERROR: Claude could not start: ${ClaudeSubscriptions.REQUIRED}"))
        assertEquals(0, mgr.getActiveSessionCount())
    }

    /**
     * The local-session gate at the launch itself: a project archived — or whose organization was
     * switched off — after its start was accepted starts nothing; the sink hears why, and the slot is free again.
     */
    @Test
    fun `a launch the local-session gate refuses starts nothing, says why and frees its slot`() {
        refusedOn(FakeEngine(listOf("true")))
        `when`(localSessions.agentRefusal(false)).thenReturn("Web is archived: none of its work runs on this server")
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val mgr = manager()

        val started = mgr.startSessionWithSink(printingSink(UUID.randomUUID(), printed), "p", "IMPLEMENT")

        assertFalse(started)
        assertTrue(printed.joinToString("").contains("ERROR: Web is archived: none of its work runs on this server"))
        assertEquals(0, mgr.getActiveSessionCount())
    }

    /** A Claude session asks the gate about Claude too: an organization with no subscription gets none (E2-7). */
    @Test
    fun `a Claude launch asks the gate about the Claude subscription`() {
        refusedOn(ClaudeEngine({}) { "claude" })
        `when`(localSessions.agentRefusal(true)).thenReturn(ClaudeSubscriptions.REQUIRED)
        val printed = Collections.synchronizedList(mutableListOf<String>())

        assertFalse(manager().startSessionWithSink(printingSink(UUID.randomUUID(), printed), "p", "IMPLEMENT"))
        assertTrue(printed.joinToString("").contains("ERROR: ${ClaudeSubscriptions.REQUIRED}"))
    }

    /**
     * What starts sessions by itself asks the gate first, about the engine the phase runs on — a read-only run's own — and
     * a person's side action answers 409 with the sentence (a paused Claude subscription among the reasons).
     */
    @Test
    fun `a launch is asked about before anything is prepared, on the engine it would run on`() {
        val task = UUID.randomUUID()
        `when`(engineSelector.resolve(task, "IMPLEMENT")).thenReturn(EngineChoice(ClaudeEngine({}) { "claude" }, null, AuthMethod.SUBSCRIPTION))
        `when`(engineSelector.resolve(task, "BugFix")).thenReturn(EngineChoice(FakeEngine(listOf("true")), null, AuthMethod.SUBSCRIPTION))
        `when`(
            engineSelector.resolveReadOnly(task, "REVIEW", false),
        ).thenReturn(EngineChoice(ClaudeEngine({}) { "claude" }, null, AuthMethod.SUBSCRIPTION))
        `when`(engineSelector.resolve(task, "REVIEW")).thenReturn(EngineChoice(ClaudeEngine({}) { "claude" }, null, AuthMethod.SUBSCRIPTION))
        `when`(localSessions.agentRefusal(true)).thenReturn("paused")
        `when`(localSessions.agentRefusal(false)).thenReturn(null)
        val mgr = manager()

        assertEquals("paused", mgr.launchRefusal(task, "IMPLEMENT"))
        assertNull(mgr.launchRefusal(task, "BugFix"))
        assertEquals("paused", mgr.launchRefusal(task, "REVIEW", readOnly = true))
        val refused = runCatching { mgr.checkLaunch(task, "IMPLEMENT") }.exceptionOrNull()
        assertTrue(refused is LocalSessionRefused && refused.message == "paused", "$refused")
    }

    /**
     * Codex by a subscription — a login kept on the server — in an organization the platform does not
     * allow it starts nothing; the sink hears why, the slot stays free, and what asks before a launch hears the same.
     */
    @Test
    fun `a launch on a subscription the organization may not use starts nothing and says why`() {
        val codex = EngineChoice(CodexEngine { "codex" }, model = null, authMethod = AuthMethod.SUBSCRIPTION)
        val why = EngineSubscriptionPolicy.sentence(codex.engine)
        refusedOn(codex.engine)
        val task = UUID.randomUUID()
        `when`(engineSelector.resolve(task, "IMPLEMENT")).thenReturn(codex)
        `when`(localSessions.engineRefusal(codex)).thenReturn(why)
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val mgr = manager()

        assertFalse(mgr.startSessionWithSink(printingSink(UUID.randomUUID(), printed), "p", "IMPLEMENT"))
        assertTrue(printed.joinToString("").contains("ERROR: Codex by subscription runs only in organizations the platform allows"))
        assertEquals(0, mgr.getActiveSessionCount())
        assertEquals(why, mgr.launchRefusal(task, "IMPLEMENT"))
        assertEquals(why, mgr.engineRefusal(task, "IMPLEMENT"))
    }

    /** What a launch the gate refuses reads before it: the slot count and the engine — no directory, no turns. */
    private fun refusedOn(engine: AgentEngine) {
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(engineSelector.resolveLive(anyString())).thenReturn(EngineChoice(engine, model = null, authMethod = AuthMethod.SUBSCRIPTION))
    }

    private fun launchesOn(engine: AgentEngine) {
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(tempRepos.absolutePath)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)).thenReturn(100)
        `when`(engineSelector.resolveLive(anyString())).thenReturn(EngineChoice(engine, model = null, authMethod = AuthMethod.SUBSCRIPTION))
    }

    /**
     * Claude API key: a Claude launch on its API key is the gate's to judge (ClaudeCredentials), never the generic
     * "API key not configured" check, which would read the key as any integration's — a platform row included.
     */
    @Test
    fun `a Claude launch on its API key is not refused by the generic key check`() {
        val claude = ClaudeEngine({}) { "true" }
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(tempRepos.absolutePath)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)).thenReturn(100)
        `when`(engineSelector.resolveLive(anyString())).thenReturn(EngineChoice(claude, model = null, authMethod = AuthMethod.API_KEY))
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val ended = CountDownLatch(1)

        val started = manager().startSessionWithSink(printingSink(UUID.randomUUID(), printed), "p", "IMPLEMENT", cleanup = { ended.countDown() })

        assertTrue(started, printed.toString())
        assertTrue(ended.await(10, TimeUnit.SECONDS))
        assertFalse(printed.any { "API-key auth" in it }, printed.toString())
    }

    /** A snapshot deleted while the start was prepared: the CLI would refuse to start over a directory that is gone. */
    @Test
    fun `a directory to read that is gone by the launch is left out, and the session's log says so`() {
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(tempRepos.absolutePath)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)).thenReturn(100)
        val engine = ReadDirsEngine()
        `when`(engineSelector.resolveLive(anyString())).thenReturn(EngineChoice(engine, model = null, authMethod = AuthMethod.SUBSCRIPTION))
        val there = File(tempRepos, ".sources/ACME-3/snap-1").apply { mkdirs() }.absolutePath
        val gone = File(tempRepos, ".sources/ACME-3/snap-2").absolutePath
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val ended = CountDownLatch(1)

        manager().startSessionWithSink(
            printingSink(UUID.randomUUID(), printed),
            "p",
            "IMPLEMENT",
            cleanup = { ended.countDown() },
            readDirs = listOf(there, gone),
        )

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        assertEquals(listOf(listOf(there)), engine.readDirs.toList())
        assertTrue(printed.any { "$gone is gone" in it }, printed.toString())
    }

    /** A hand-over's answer is the session's last message: the sink is handed it whole, from the read-only command. */
    @Test
    fun `a read-only launch runs the read-only command and hands the final answer to the sink`() {
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(tempRepos.absolutePath)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)).thenReturn(100)
        `when`(engineSelector.resolveReadOnlyLive(anyString(), ArgumentMatchers.anyBoolean()))
            .thenReturn(
                EngineChoice(ReadOnlyEngine(listOf("sh", "-c", "echo RESULT:the-answer")), model = null, authMethod = AuthMethod.SUBSCRIPTION),
            )
        val answers = Collections.synchronizedList(mutableListOf<String>())
        val ended = CountDownLatch(1)
        val sink =
            object : SessionSink by recordingSink(UUID.randomUUID()) {
                override fun onResultText(text: String) {
                    answers += text
                }
            }

        assertTrue(manager().startReadOnlySessionWithSink(sink, "p", "REVIEW", emptyList(), cleanup = { ended.countDown() }))

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        assertEquals(listOf("the-answer"), answers)
    }

    @Test
    fun `real launch fires cleanup with SUCCESS on exit 0`() {
        stubLaunchEnv(listOf("true"))
        val mgr = manager()
        val latch = CountDownLatch(1)
        val outcomes = Collections.synchronizedList(mutableListOf<SessionOutcome>())

        val started =
            mgr.startSessionWithSink(recordingSink(UUID.randomUUID()), "p", "IMPLEMENT", cleanup = {
                outcomes.add(it)
                latch.countDown()
            })

        assertTrue(started)
        assertTrue(latch.await(10, TimeUnit.SECONDS), "cleanup must fire on the real thread path")
        assertEquals(listOf(SessionOutcome.SUCCESS), outcomes)
    }

    @Test
    fun `real launch fires cleanup with FAILURE on non-zero exit`() {
        stubLaunchEnv(listOf("false"))
        val mgr = manager()
        val latch = CountDownLatch(1)
        val outcomes = Collections.synchronizedList(mutableListOf<SessionOutcome>())

        mgr.startSessionWithSink(recordingSink(UUID.randomUUID()), "p", "IMPLEMENT", cleanup = {
            outcomes.add(it)
            latch.countDown()
        })

        assertTrue(latch.await(10, TimeUnit.SECONDS))
        assertEquals(listOf(SessionOutcome.FAILURE), outcomes)
    }

    @Test
    fun `aborting a live session yields exactly one ABORTED outcome`() {
        stubLaunchEnv(listOf("sleep", "5"))
        val mgr = manager()
        val key = UUID.randomUUID()
        val outcomes = Collections.synchronizedList(mutableListOf<SessionOutcome>())

        mgr.startSessionWithSink(recordingSink(key), "p", "IMPLEMENT", cleanup = { outcomes.add(it) })
        val reader = mgr.activeSessions.getValue(key).thread
        mgr.abortSession(key)
        reader.join(10_000) // the reader thread has reached its own terminal path too

        assertFalse(reader.isAlive)
        assertEquals(listOf(SessionOutcome.ABORTED), outcomes) // ownership rule: the remover owns the outcome
    }

    /**
     * Abort is how the portal kills a session it replaces or stops (Stop, Retry & continue, a start-over, delete, the
     * watchdog): the caller writes the state it wants, so none of the killed session's own ending may run after it —
     * not the end line, not FAILED, not the phase clock's finish, not the completion that hands the phase on.
     */
    @Test
    fun `an aborted phase session runs none of its ending`() {
        stubLaunchEnv(listOf("sleep", "30"))
        val mgr = manager()
        val task = DeliveryTask(issueKey = "ACME-2", summary = "s", phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.PENDING)
        val id = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, id)
        `when`(taskRepository.findById(id)).thenReturn(Optional.of(task))
        val completions = Collections.synchronizedList(mutableListOf<Boolean>())

        mgr.startSession(id, "p", null, "IMPLEMENT") { _, success -> completions.add(success) }
        val reader = mgr.activeSessions.getValue(id).thread
        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertTrue(mgr.abortSession(id))
        reader.join(10_000)

        assertFalse(reader.isAlive)
        assertEquals(PhaseStatus.RUNNING, task.phaseStatus, "no FAILED from the killed process")
        assertEquals(listOf("--- Fake session started ---\n"), taskLog.appendedTo(task), "no end line")
        assertNull(task.phaseTimings.single().completedAt, "the phase clock was not stopped")
        assertTrue(completions.isEmpty(), "no completion")
    }

    @Test
    fun `an aborted sink session runs neither onFinish nor onDone`() {
        stubLaunchEnv(listOf("sleep", "30"))
        val mgr = manager()
        val key = UUID.randomUUID()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val sink =
            object : SessionSink {
                override val key: UUID = key
                override val workingDir: String? = null
                override val wsChannelId: String? = null

                override fun onStart() {
                    events.add("onStart")
                }

                override fun onStartFailure() {
                    events.add("onStartFailure")
                }

                override fun appendLog(text: String) {
                    events.add("log: ${text.trim()}")
                }

                override fun onFinish(success: Boolean) {
                    events.add("onFinish($success)")
                }
            }

        mgr.startSessionWithSink(sink, "p", "IMPLEMENT", onDone = { _, success -> events.add("onDone($success)") })
        val reader = mgr.activeSessions.getValue(key).thread
        mgr.abortSession(key)
        reader.join(10_000)

        assertFalse(reader.isAlive)
        assertEquals(listOf("onStart", "log: --- Fake session started ---"), events.toList())
    }

    @Test
    fun `launch fails fast when the working dir is missing instead of fabricating it`() {
        // Deliberately NOT stubLaunchEnv: the cwd check fires before MAX_TURNS/GITHUB_TOKEN are read.
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(engineSelector.resolveLive(anyString()))
            .thenReturn(EngineChoice(FakeEngine(listOf("true")), model = null, authMethod = AuthMethod.SUBSCRIPTION))
        val mgr = manager()
        var startFailed = false
        val sink =
            object : SessionSink {
                override val key: UUID = UUID.randomUUID()
                override val workingDir: String? = ".worktrees/ghost/backend"
                override val wsChannelId: String? = null

                override fun onStart() {}

                override fun onStartFailure() {
                    startFailed = true
                }

                override fun appendLog(text: String) {}

                override fun onFinish(success: Boolean) {}
            }

        val started = mgr.startSessionWithSink(sink, "p", "IMPLEMENT")

        assertFalse(started)
        assertTrue(startFailed)
        assertFalse(File(tempRepos, ".worktrees/ghost/backend").exists()) // nothing fabricated
    }

    @Test
    fun `a session that ended on its own ignores a late abort`() {
        stubLaunchEnv(listOf("true"))
        val mgr = manager()
        val key = UUID.randomUUID()
        val latch = CountDownLatch(1)
        val outcomes = Collections.synchronizedList(mutableListOf<SessionOutcome>())

        mgr.startSessionWithSink(recordingSink(key), "p", "IMPLEMENT", cleanup = {
            outcomes.add(it)
            latch.countDown()
        })
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        // wait until the reader thread released the slot, then abort must be a no-op
        val deadline = System.currentTimeMillis() + 5_000
        while (mgr.isSessionActive(key) && System.currentTimeMillis() < deadline) Thread.sleep(20)

        val aborted = mgr.abortSession(key)

        assertFalse(aborted)
        assertEquals(listOf(SessionOutcome.SUCCESS), outcomes)
    }

    @Test
    fun `a side session's sink writes the task's log and leaves its status to whoever started it`() {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "s", phase = DeliveryPhase.REVIEW, phaseStatus = PhaseStatus.RUNNING)
        val id = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, id)
        `when`(taskRepository.findById(id)).thenReturn(Optional.of(task))
        val sink = manager().sideSessionSink(id, "core")

        sink.onStart()
        sink.appendLog("merging\n")
        sink.onFinish(false)
        sink.onStartFailure()

        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertEquals(listOf("merging\n"), taskLog.activityAppendsTo(task), "output, so it moves the activity time too")
        assertEquals("core", sink.workingDir)
        assertEquals(id.toString(), sink.wsChannelId)
    }

    /**
     * Output arrives a line at a time for as long as a session runs. Loading the task and saving it back for each line
     * wrote the whole row every time, from a copy that was stale the moment anything else wrote the task.
     */
    @Test
    fun `a line of session output is one statement on the row - nothing is loaded or saved for it`() {
        val id = UUID.randomUUID()
        val sink = manager().sideSessionSink(id, "core")

        sink.appendLog("compiling\n")

        verify(taskRepository).appendLogWithActivity(eqTo(id), eqTo("compiling\n"), anyInstant())
        verify(taskRepository, never()).findById(id)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    /**
     * The card hears each line as it comes; the task's log gets the session's output in pieces, and all of it before the
     * session's end is written — what its completion reads from the log (the insights, the pull request) is there.
     */
    @Test
    fun `each line reaches the card as it comes, and the whole log is written before the session's end`() {
        // One write of all five lines: they reach the reader together, so the log's pieces do not depend on how fast the
        // shell runs (a line each, echoed one by one, can leave the reader idle between them on a slow machine).
        stubLaunchEnv(listOf("/bin/sh", "-c", "printf 'line 1\\nline 2\\nline 3\\nline 4\\nline 5\\n'"))
        val task = storedTask()
        val id = task.id!!
        val done = CountDownLatch(1)
        var logAtCompletion = ""

        manager().startSession(id, "p", null, "IMPLEMENT") { _, _ ->
            logAtCompletion = taskLog.textAppendedTo(task)
            done.countDown()
        }

        assertTrue(done.await(10, TimeUnit.SECONDS))
        (1..5).forEach { verify(wsPublisher).publishDeliveryUpdate(id.toString(), "line $it\n") }
        assertEquals(
            "--- Fake session started ---\nline 1\nline 2\nline 3\nline 4\nline 5\n\n--- Fake session ended (exit code: 0) ---",
            logAtCompletion,
        )
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        assertTrue(taskLog.activityAppendsTo(task).size <= 3, "in pieces: ${taskLog.activityAppendsTo(task)}")
    }

    /**
     * The reader runs for as long as the session does, long after the thread that started it has gone on to other work:
     * the log it writes, the phase it ends and the completion it calls are the project's that started the session.
     */
    @Test
    fun `the session's reader works as the project that started it`() {
        stubLaunchEnv(listOf("echo", "hello"))
        val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
        val seen = Collections.synchronizedList(mutableListOf<Pair<String, Tenant?>>())
        val ended = CountDownLatch(1)
        val sink =
            object : SessionSink by recordingSink(UUID.randomUUID()) {
                override fun appendLog(text: String) {
                    seen += text.trim() to TenantContext.get()
                }

                override fun onFinish(success: Boolean) {
                    seen += "finish" to TenantContext.get()
                }
            }

        TenantContext.run(acme) {
            manager().startSessionWithSink(sink, "p", "IMPLEMENT", onDone = { _, _ ->
                seen += "done" to TenantContext.get()
                ended.countDown()
            })
        }

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        // The log is written in pieces: the session's line may share one with the line that starts it.
        assertTrue(seen.any { "hello" in it.first.lines() }, seen.toString())
        assertTrue(listOf("finish", "done").all { step -> seen.any { it.first == step } }, seen.toString())
        assertEquals(listOf(acme), seen.map { it.second }.distinct(), seen.toString())
    }

    /** A session started as nobody is read as nobody to its end: not as no tenant set. */
    @Test
    fun `the session's reader works as nobody when nobody started it`() {
        stubLaunchEnv(listOf("echo", "hello"))
        val seen = Collections.synchronizedList(mutableListOf<Pair<String, Boolean>>())
        val ended = CountDownLatch(1)
        val sink =
            object : SessionSink by recordingSink(UUID.randomUUID()) {
                override fun appendLog(text: String) {
                    seen += text.trim() to (TenantContext.get() == null && TenantContext.isNobody())
                }

                override fun onFinish(success: Boolean) {
                    seen += "finish" to (TenantContext.get() == null && TenantContext.isNobody())
                }
            }

        TenantContext.runAsNobody {
            manager().startSessionWithSink(sink, "p", "IMPLEMENT", onDone = { _, _ ->
                seen += "done" to (TenantContext.get() == null && TenantContext.isNobody())
                ended.countDown()
            })
        }

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        // The log is written in pieces: the session's line may share one with the line that starts it.
        assertTrue(seen.any { "hello" in it.first.lines() }, seen.toString())
        assertTrue(listOf("finish", "done").all { step -> seen.any { it.first == step } }, seen.toString())
        assertEquals(listOf(true), seen.map { it.second }.distinct(), seen.toString())
    }

    // ── The whole process tree, and the wall clock ──────────────────────────────

    /** A session whose CLI started a shell that started a `sleep`: the tree of [ProcessTreeTest.treeCommand]. */
    private fun startTreeSession(
        mgr: AgentSessionManager,
        key: UUID,
        printed: MutableList<String>,
        cleanup: (SessionOutcome) -> Unit,
    ): ProcessHandle {
        val pidFile = File(tempRepos, "grandchild-$key.pid")
        stubLaunchEnv(ProcessTreeTest.treeCommand(pidFile))
        assertTrue(mgr.startSessionWithSink(printingSink(key, printed), "p", "IMPLEMENT", cleanup = cleanup))
        return ProcessTreeTest.grandchildOf(pidFile)
    }

    /**
     * Stop, a restart, a delete: the session's CLI and the processes in its tree go — the grandchild here stands in for the
     * Gradle client of a running build, or npm, which outlived the CLI when only it was killed.
     */
    @Test
    fun `aborting a session kills its whole process tree, not only the CLI`() {
        val mgr = manager()
        val key = UUID.randomUUID()
        val outcomes = Collections.synchronizedList(mutableListOf<SessionOutcome>())
        val grandchild = startTreeSession(mgr, key, Collections.synchronizedList(mutableListOf()), cleanup = { outcomes += it })
        val cli =
            mgr.activeSessions
                .getValue(key)
                .process
                .toHandle()
        val child = cli.children().findFirst().orElseThrow()

        assertTrue(mgr.abortSession(key))

        listOf(cli, child, grandchild).forEach { it.onExit().get(5, TimeUnit.SECONDS) }
        assertFalse(cli.isAlive || child.isAlive || grandchild.isAlive, "every process of the session is gone")
        assertEquals(listOf(SessionOutcome.ABORTED), outcomes.toList())
    }

    /**
     * `delivery.session-max-minutes`: a session still running at its wall clock is stopped with its whole tree and ends as a
     * failed session — the reason first in its log — never as an abort, so its own ending marks it, and nothing restarts it.
     */
    @Test
    fun `a session past its wall clock is stopped with its whole tree and ends as failed, saying why`() {
        `when`(deliverySettingsResolver.getLong(DeliverySettingKeys.SESSION_MAX_MINUTES, 240L)).thenReturn(2L)
        val mgr = manager().apply { minute = java.time.Duration.ofMillis(750) }
        val key = UUID.randomUUID()
        val printed = Collections.synchronizedList(mutableListOf<String>())
        val outcomes = Collections.synchronizedList(mutableListOf<SessionOutcome>())
        val ended = CountDownLatch(1)

        val grandchild =
            startTreeSession(mgr, key, printed) {
                outcomes += it
                ended.countDown()
            }

        assertTrue(ended.await(10, TimeUnit.SECONDS), "the wall clock stopped the session")
        grandchild.onExit().get(5, TimeUnit.SECONDS)
        assertFalse(grandchild.isAlive, "the grandchild went with it")
        assertEquals(listOf(SessionOutcome.FAILURE), outcomes.toList())
        val log = printed.joinToString("")
        val said = log.indexOf(wallClockLine(java.time.Duration.ofMillis(1500)))
        assertTrue(said >= 0 && said < log.indexOf("session ended (exit code:"), log)
        assertFalse(mgr.isSessionActive(key))
    }

    /** A phase's own session the wall clock stops is FAILED, its clock stopped, and handed on to nothing. */
    @Test
    fun `a phase's session stopped at its wall clock leaves the phase FAILED and starts nothing after it`() {
        `when`(deliverySettingsResolver.getLong(DeliverySettingKeys.SESSION_MAX_MINUTES, 240L)).thenReturn(1L)
        val task = storedTask()
        val mgr = manager().apply { minute = java.time.Duration.ofMillis(500) }
        launchesOn(FakeEngine(listOf("/bin/sh", "-c", "while true; do echo working; sleep 0.1; done")))
        val completions = Collections.synchronizedList(mutableListOf<Boolean>())
        val ended = CountDownLatch(1)

        mgr.startSession(task.id!!, "p", null, "IMPLEMENT", cleanup = { ended.countDown() }) { _, success -> completions += success }

        assertTrue(ended.await(10, TimeUnit.SECONDS))
        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertTrue(completions.isEmpty(), "nothing hands the phase on")
        assertTrue(taskLog.textAppendedTo(task).contains("the longest a session may run"))
        assertTrue(task.phaseTimings.single().completedAt != null, "the phase clock stopped")
    }

    /** 0 is no limit, and an unset value is four hours. */
    @Test
    fun `the wall clock is four hours unset, none at 0, and refuses what is no whole number from 0`() {
        val validator =
            com.synder.cruise.delivery.config
                .SessionTimeLimit()
        `when`(deliverySettingsResolver.getLong(DeliverySettingKeys.SESSION_MAX_MINUTES, 240L)).thenReturn(240L, 0L, -5L)

        assertEquals(
            java.time.Duration.ofHours(4),
            com.synder.cruise.delivery.config.SessionTimeLimit
                .of(deliverySettingsResolver),
        )
        assertNull(
            com.synder.cruise.delivery.config.SessionTimeLimit
                .of(deliverySettingsResolver),
        )
        assertEquals(
            java.time.Duration.ofHours(4),
            com.synder.cruise.delivery.config.SessionTimeLimit
                .of(deliverySettingsResolver),
        )
        assertEquals("90", validator.validate(DeliverySettingKeys.SESSION_MAX_MINUTES, " 90 "))
        assertEquals("0", validator.validate(DeliverySettingKeys.SESSION_MAX_MINUTES, "0"))
        assertEquals("", validator.validate(DeliverySettingKeys.SESSION_MAX_MINUTES, ""))
        assertEquals("-1", validator.validate("delivery.other", "-1"))
        for (bad in listOf("-1", "1.5", "four hours")) {
            val refused =
                org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
                    validator.validate(
                        DeliverySettingKeys.SESSION_MAX_MINUTES,
                        bad,
                    )
                }
            assertTrue(refused.message!!.contains("whole number of minutes"), refused.message)
        }
    }

    // ── The project's Gradle daemons ─────────────────────────────────────────────

    /** A managed Gradle home with one fake distribution, whose `gradle` appends what it was run with to [ran]. */
    private fun gradleHome(ran: File): File {
        val home = File(tempRepos, ".gradle")
        val gradle = File(home, "${GradleDaemons.DISTS}/gradle-8.14-bin/a1b2c3/gradle-8.14/bin/gradle")
        gradle.parentFile.mkdirs()
        gradle.writeText("#!/bin/sh\necho \"\$* \$GRADLE_USER_HOME\" >> '${ran.absolutePath}'\n")
        gradle.setExecutable(true)
        return home
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Waited ten seconds in vain" }
            Thread.sleep(20)
        }
    }

    /**
     * A Gradle daemon is not in its session's tree — re-parented to the portal's JVM once its client exits — so a stopped
     * session's project has its daemons stopped with `gradle --stop` in its managed home: not while another session of the
     * project runs, which shares them, and whatever another project's sessions do.
     */
    @Test
    fun `a stopped session's project Gradle daemons are stopped once no other session of the project runs`() {
        val ran = File(tempRepos, "gradle-ran")
        val home = gradleHome(ran)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(3)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(tempRepos.absolutePath)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)).thenReturn(100)
        `when`(
            engineSelector.resolveLive(anyString()),
        ).thenReturn(EngineChoice(FakeEngine(listOf("sleep", "30")), model = null, authMethod = AuthMethod.SUBSCRIPTION))
        `when`(buildEnvironment.apply(ArgumentMatchers.anyMap())).thenReturn(home)
        val mgr = manager()
        val web = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
        val other = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex-web")
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        TenantContext.run(web) {
            assertTrue(mgr.startSessionWithSink(recordingSink(first), "p", "IMPLEMENT"))
            assertTrue(mgr.startSessionWithSink(recordingSink(second), "p", "IMPLEMENT"))
        }
        TenantContext.run(other) { assertTrue(mgr.startSessionWithSink(recordingSink(UUID.randomUUID()), "p", "IMPLEMENT")) }

        assertTrue(mgr.abortSession(first))
        Thread.sleep(300)
        assertFalse(ran.exists(), "another session of the project still runs on the daemons")

        assertTrue(mgr.abortSession(second))
        waitFor { ran.isFile }

        assertEquals(listOf("--stop ${home.absolutePath}"), ran.readLines())
    }

    /** A session that builds in no managed home — every build limit off — leaves the server's own daemons alone. */
    @Test
    fun `a session with no managed Gradle home stops no daemon`() {
        val ran = File(tempRepos, "gradle-ran")
        gradleHome(ran)
        stubLaunchEnv(listOf("sleep", "30"))
        val mgr = manager()
        val key = UUID.randomUUID()
        assertTrue(mgr.startSessionWithSink(recordingSink(key), "p", "IMPLEMENT"))

        assertTrue(mgr.abortSession(key))
        Thread.sleep(500)

        assertFalse(ran.exists())
    }
}
