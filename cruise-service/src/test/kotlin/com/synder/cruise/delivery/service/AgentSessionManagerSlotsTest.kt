package com.synder.cruise.delivery.service

import com.synder.cruise.configuration.WebSocketEventPublisher
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.engine.AgentEngine
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/**
 * Session slots held before a session exists. A start is prepared for a while before its process starts — Jira, git,
 * documents — and the slot it will run in has to be its own from the moment the start is accepted: counted with the live
 * sessions, so the limit means what it says, and taken over by the launch rather than looked for again at the end.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentSessionManagerSlotsTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var wsPublisher: WebSocketEventPublisher

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var engineSelector: EngineSelector

    @Mock lateinit var buildEnvironment: AgentBuildEnvironment

    @TempDir lateinit var reposDir: File

    private lateinit var manager: AgentSessionManager

    /** Each organization's own limit, as `organizations.session_limit` would say; none set here is no limit of its own. */
    private val organizationLimits = HashMap<UUID, Int>()

    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
    private val globex = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex")

    /** A "CLI" that is a real process doing nothing for a while: a session that is alive until the test ends it. */
    private object SleepingEngine : AgentEngine {
        override val id = "fake"
        override val displayName = "Fake"
        override val modelsSetting = "delivery.test-models"
        override val supportedAuth = listOf(AuthMethod.SUBSCRIPTION)
        override val apiKeyEnvVar: String? = null

        override fun buildCommand(
            prompt: String,
            model: String?,
            maxTurns: Int,
        ): List<String> = listOf("sleep", "30")

        override fun formatOutputLine(rawLine: String): String = rawLine

        override fun injectAuthEnv(
            env: MutableMap<String, String>,
            creds: CredentialResolver,
            method: AuthMethod,
        ) {
        }
    }

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(reposDir.absolutePath)
        `when`(settings.getInt(DeliverySettingKeys.MAX_TURNS_PER_PHASE, 100)).thenReturn(100)
        `when`(engineSelector.resolveLive(anyString())).thenReturn(EngineChoice(SleepingEngine, model = null, authMethod = AuthMethod.SUBSCRIPTION))
        val taskLog = taskLogSpy(taskRepository)
        manager =
            AgentSessionManager(
                taskWriter(taskRepository),
                wsPublisher,
                credentialResolver,
                settings,
                engineSelector,
                PhaseTimeline(taskWriter(taskRepository), taskLog),
                buildEnvironment,
                taskLog,
                org.mockito.Mockito.mock(com.synder.cruise.delivery.service.LocalSessionPolicy::class.java),
                organizationLimits = { organizationLimits[it] },
            )
    }

    /** Whatever a test launched is killed, so no `sleep` outlives it. */
    @AfterEach
    fun killSessions() {
        manager.activeSessions.keys
            .toList()
            .forEach { manager.abortSession(it) }
    }

    private fun limit(sessions: Int) {
        `when`(settings.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(sessions)
    }

    /** A session that runs in no task's name: the sink of a bug fix, say. */
    private fun quietSink(
        key: UUID,
        workingDir: String? = null,
    ) = object : SessionSink {
        override val key: UUID = key
        override val workingDir: String? = workingDir
        override val wsChannelId: String? = null

        override fun onStart() {}

        override fun onStartFailure() {}

        override fun appendLog(text: String) {}

        override fun onFinish(success: Boolean) {}
    }

    private fun launch(key: UUID): Boolean = manager.startSessionWithSink(quietSink(key), "p", "IMPLEMENT")

    @Test
    fun `a reserved slot counts with the live sessions`() {
        limit(2)
        launch(UUID.randomUUID())

        manager.reserveSlot(UUID.randomUUID())

        assertThat(manager.getActiveSessionCount()).isEqualTo(2)
        assertThatThrownBy { manager.reserveSlot(UUID.randomUUID()) }
            .isInstanceOf(NoFreeSessionSlot::class.java)
            .hasMessage("No free session slot: all 2 session slots of the server are in use.")
    }

    @Test
    fun `no session starts in a slot somebody has reserved`() {
        limit(1)
        manager.reserveSlot(UUID.randomUUID())

        assertThat(launch(UUID.randomUUID())).isFalse()
    }

    @Test
    fun `the launch a slot was reserved for takes it over`() {
        limit(1)
        val key = UUID.randomUUID()
        manager.reserveSlot(key)

        val started = manager.startSession(key, "p", null, "IMPLEMENT", reserved = true)

        assertThat(started).isTrue()
        assertThat(manager.isSessionActive(key)).isTrue()
        assertThat(manager.getActiveSessionCount()).describedAs("the session sits in the slot its start reserved").isEqualTo(1)
        assertThatThrownBy { manager.reserveSlot(UUID.randomUUID()) }.isInstanceOf(NoFreeSessionSlot::class.java)
    }

    @Test
    fun `a launch for a key somebody else reserved is refused - its start is still being prepared`() {
        limit(2)
        val key = UUID.randomUUID()
        manager.reserveSlot(key)

        assertThat(launch(key)).isFalse()
        assertThat(manager.isSessionActive(key)).isFalse()
    }

    @Test
    fun `a launch whose reservation was given back is refused`() {
        limit(2)
        val key = UUID.randomUUID()
        manager.releaseSlot(manager.reserveSlot(key))

        assertThat(manager.startSession(key, "p", null, "IMPLEMENT", reserved = true)).isFalse()
    }

    @Test
    fun `a released reservation frees its slot`() {
        limit(1)
        val reservation = manager.reserveSlot(UUID.randomUUID())

        manager.releaseSlot(reservation)

        assertThat(manager.getActiveSessionCount()).isZero()
        assertThat(launch(UUID.randomUUID())).isTrue()
    }

    @Test
    fun `a launch that cannot start gives its reservation back`() {
        limit(1)
        val key = UUID.randomUUID()
        manager.reserveSlot(key)

        val started = manager.startSessionWithSink(quietSink(key, workingDir = ".worktrees/never-prepared/core"), "p", "IMPLEMENT")
        val reservedStart = manager.startSession(key, "p", ".worktrees/never-prepared/core", "IMPLEMENT", reserved = true)

        assertThat(started).describedAs("not the key's reservation to use").isFalse()
        assertThat(reservedStart).describedAs("its working directory was never prepared").isFalse()
        assertThat(manager.getActiveSessionCount()).isZero()
    }

    @Test
    fun `a key that holds a slot reserves again without needing a second one`() {
        limit(1)
        val key = UUID.randomUUID()
        manager.reserveSlot(key)

        manager.reserveSlot(key)

        assertThat(manager.getActiveSessionCount()).isEqualTo(1)
    }

    /** Retry & continue on a hung session reserves first and kills the session after: the slot is the session's. */
    @Test
    fun `a key whose session is live reserves without needing a second slot`() {
        limit(1)
        val key = UUID.randomUUID()
        launch(key)

        manager.reserveSlot(key)

        assertThat(manager.getActiveSessionCount()).isEqualTo(1)
    }

    /** Only the holder of a reservation gives it back: one taken over since is somebody else's. */
    @Test
    fun `giving back a reservation that was taken over leaves the new one alone`() {
        limit(2)
        val key = UUID.randomUUID()
        val first = manager.reserveSlot(key)
        manager.reserveSlot(key)

        manager.releaseSlot(first)

        assertThat(manager.isBusy(key)).isTrue()
    }

    /** A session that exits at once, successfully or not. */
    private fun instantEngine(exitCode: Int) {
        val argv = listOf("sh", "-c", "exit $exitCode")
        val engine =
            object : AgentEngine by SleepingEngine {
                override fun buildCommand(
                    prompt: String,
                    model: String?,
                    maxTurns: Int,
                ): List<String> = argv

                // Delegation forwards every member, this one too: a session asks for the command with its readable dirs.
                override fun buildCommand(
                    prompt: String,
                    model: String?,
                    maxTurns: Int,
                    readDirs: List<String>,
                ): List<String> = argv
            }
        `when`(engineSelector.resolveLive(anyString())).thenReturn(EngineChoice(engine, model = null, authMethod = AuthMethod.SUBSCRIPTION))
    }

    /**
     * The end of a phase session hands over to the task's next repository, and its wrap-up — a docs push, a pull
     * request, a Jira comment — takes seconds. The slot is carried over that wrap-up, so the start it ends in takes the
     * session's own slot over: no other start can take it in between, and none can be refused for its sake.
     */
    @Test
    fun `a phase session that ended well keeps its slot for its completion, which a start of the same task takes over`() {
        limit(1)
        instantEngine(exitCode = 0)
        val key = UUID.randomUUID()
        val done = CountDownLatch(1)
        var otherRefused = false
        var next: SlotReservation? = null

        manager.startSession(key, "p", null, "IMPLEMENT") { _, _ ->
            otherRefused = runCatching { manager.reserveSlot(UUID.randomUUID()) }.exceptionOrNull() is NoFreeSessionSlot
            next = manager.reserveSlot(key)
            done.countDown()
        }

        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(otherRefused).describedAs("the finished session's slot is not up for grabs during its completion").isTrue()
        awaitNoSession(key)
        assertThat(manager.isBusy(key)).describedAs("the start the completion began holds the slot").isTrue()
        manager.releaseSlot(next!!)
        assertThat(manager.getActiveSessionCount()).isZero()
    }

    @Test
    fun `a phase session whose completion starts nothing gives its slot back once the completion is over`() {
        limit(1)
        instantEngine(exitCode = 0)
        val key = UUID.randomUUID()
        val done = CountDownLatch(1)

        manager.startSession(key, "p", null, "IMPLEMENT") { _, _ -> done.countDown() }

        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue()
        awaitFree(key)
        assertThat(launch(UUID.randomUUID())).isTrue()
    }

    /** A bug fix's queue starts the next fix from its onDone, on any outcome: its session's slot must be free by then. */
    @Test
    fun `a sink session's slot is free before its onDone runs`() {
        limit(1)
        instantEngine(exitCode = 0)
        val done = CountDownLatch(1)
        var nextFixStarted = false

        manager.startSessionWithSink(quietSink(UUID.randomUUID()), "p", "BugFix", onDone = { _, _ ->
            nextFixStarted = runCatching { manager.reserveSlot(UUID.randomUUID()) }.isSuccess
            done.countDown()
        })

        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(nextFixStarted).isTrue()
    }

    @Test
    fun `a phase session that failed gives its slot back at once`() {
        limit(1)
        instantEngine(exitCode = 1)
        val key = UUID.randomUUID()

        manager.startSession(key, "p", null, "IMPLEMENT")

        awaitFree(key)
        assertThat(launch(UUID.randomUUID())).isTrue()
    }

    private fun awaitNoSession(key: UUID) {
        val deadline = System.currentTimeMillis() + 10_000
        while (manager.isSessionActive(key) && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertThat(manager.isSessionActive(key)).isFalse()
    }

    private fun awaitFree(key: UUID) {
        val deadline = System.currentTimeMillis() + 10_000
        while (manager.isBusy(key) && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertThat(manager.isBusy(key)).isFalse()
    }

    @Test
    fun `a key is busy while it holds a reservation or a live session`() {
        limit(2)
        val reserved = UUID.randomUUID()
        val running = UUID.randomUUID()
        manager.reserveSlot(reserved)
        launch(running)

        assertThat(manager.isBusy(reserved)).isTrue()
        assertThat(manager.isBusy(running)).isTrue()
        assertThat(manager.isBusy(UUID.randomUUID())).isFalse()
    }

    /** Session limits: the refusal says which limit it met, after the words the command line looks for. */
    @Test
    fun `a refusal names the limit that refused it`() {
        assertThat(NoFreeSessionSlot(2).message).isEqualTo("No free session slot: all 2 session slots of the server are in use.")
        assertThat(NoFreeSessionSlot(1).message).isEqualTo("No free session slot: the server's only session slot is in use.")
        assertThat(NoFreeSessionSlot(1, organization = true).message)
            .isEqualTo("No free session slot: your organization's 1 concurrent session is in use.")
        assertThat(NoFreeSessionSlot(3, organization = true).reason).isEqualTo("your organization's 3 concurrent sessions are in use")
    }

    /**
     * Session limits: an organization holds no more slots than its own limit allows, while another organization takes what the
     * server has left — and the server's limit holds for everybody.
     */
    @Test
    fun `an organization at its own limit gets no slot while another organization takes one`() {
        limit(2)
        organizationLimits[acme.orgId] = 1
        TenantContext.run(acme) { manager.reserveSlot(UUID.randomUUID()) }

        assertThatThrownBy { TenantContext.run(acme) { manager.reserveSlot(UUID.randomUUID()) } }
            .isInstanceOfSatisfying(NoFreeSessionSlot::class.java) { assertThat(it.organization).isTrue() }
            .hasMessage("No free session slot: your organization's 1 concurrent session is in use.")
        TenantContext.run(globex) { manager.reserveSlot(UUID.randomUUID()) }
        assertThatThrownBy { TenantContext.run(globex) { manager.reserveSlot(UUID.randomUUID()) } }
            .isInstanceOfSatisfying(NoFreeSessionSlot::class.java) { assertThat(it.organization).isFalse() }
            .hasMessage("No free session slot: all 2 session slots of the server are in use.")
        assertThat(manager.activeSessionCount(acme.orgId)).isEqualTo(1)
        assertThat(manager.activeSessionCount(globex.orgId)).isEqualTo(1)
        assertThat(manager.getActiveSessionCount()).isEqualTo(2)
    }

    /** A launch — a side session's, say — meets the organization's limit as a reservation does, and runs in its slot. */
    @Test
    fun `a launch of an organization at its own limit is refused, and another organization's starts`() {
        limit(3)
        organizationLimits[acme.orgId] = 1

        assertThat(TenantContext.run(acme) { launch(UUID.randomUUID()) }).isTrue()
        assertThat(TenantContext.run(acme) { launch(UUID.randomUUID()) }).isFalse()
        assertThat(TenantContext.run(globex) { launch(UUID.randomUUID()) }).isTrue()

        assertThat(manager.activeSessionCount(acme.orgId)).describedAs("its live session holds its slot").isEqualTo(1)
        assertThat(manager.getActiveSessionCount()).isEqualTo(2)
    }

    /** Work of no organization — the platform's own, a test's — counts against the server's limit alone. */
    @Test
    fun `work of no organization counts against the server's limit alone`() {
        limit(2)
        organizationLimits[acme.orgId] = 1
        TenantContext.run(acme) { manager.reserveSlot(UUID.randomUUID()) }

        manager.reserveSlot(UUID.randomUUID())

        assertThat(manager.activeSessionCount(acme.orgId)).isEqualTo(1)
        assertThatThrownBy { manager.reserveSlot(UUID.randomUUID()) }
            .isInstanceOfSatisfying(NoFreeSessionSlot::class.java) { assertThat(it.organization).isFalse() }
    }

    /** An organization with no limit of its own — the seed organization — has the server's slots, as before. */
    @Test
    fun `an organization with no limit of its own takes every slot the server has`() {
        limit(2)
        TenantContext.run(acme) {
            manager.reserveSlot(UUID.randomUUID())
            manager.reserveSlot(UUID.randomUUID())
        }

        assertThat(manager.activeSessionCount(acme.orgId)).isEqualTo(2)
        assertThatThrownBy { TenantContext.run(acme) { manager.reserveSlot(UUID.randomUUID()) } }
            .hasMessage("No free session slot: all 2 session slots of the server are in use.")
    }

    @Test
    fun `a slot given back frees its organization's count`() {
        limit(2)
        organizationLimits[acme.orgId] = 1
        val held = TenantContext.run(acme) { manager.reserveSlot(UUID.randomUUID()) }
        assertThat(TenantContext.run(acme) { manager.organizationFull() }).isTrue()
        assertThat(TenantContext.run(globex) { manager.organizationFull() }).describedAs("another organization").isFalse()
        assertThat(manager.organizationFull()).describedAs("no organization").isFalse()

        manager.releaseSlot(held)

        assertThat(manager.activeSessionCount(acme.orgId)).isZero()
        assertThat(TenantContext.run(acme) { manager.organizationFull() }).isFalse()
        assertThat(TenantContext.run(acme) { manager.slotRefusal() }).isNull()
        TenantContext.run(acme) { manager.reserveSlot(UUID.randomUUID()) }
    }

    /** A key that holds a slot keeps it its organization's, whoever reserves for it again. */
    @Test
    fun `a key that holds its organization's slot reserves again in it`() {
        limit(2)
        organizationLimits[acme.orgId] = 1
        val key = UUID.randomUUID()
        TenantContext.run(acme) { manager.reserveSlot(key) }

        manager.reserveSlot(key)

        assertThat(manager.activeSessionCount(acme.orgId)).isEqualTo(1)
        assertThat(manager.getActiveSessionCount()).isEqualTo(1)
    }

    /**
     * The slot a phase session carries over its completion stays its organization's: the autopilot's next start takes it
     * over, and nothing else of the organization starts in it meanwhile.
     */
    @Test
    fun `a carried slot stays its organization's`() {
        limit(3)
        organizationLimits[acme.orgId] = 1
        instantEngine(exitCode = 0)
        val key = UUID.randomUUID()
        val done = CountDownLatch(1)
        var carried = -1
        var otherRefused = false
        var next: SlotReservation? = null

        TenantContext.run(acme) {
            manager.startSession(key, "p", null, "IMPLEMENT") { _, _ ->
                // The completion runs as the session did: Acme's.
                carried = manager.activeSessionCount(acme.orgId)
                otherRefused = runCatching { manager.reserveSlot(UUID.randomUUID()) }.exceptionOrNull() is NoFreeSessionSlot
                next = manager.reserveSlot(key)
                done.countDown()
            }
        }

        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue()
        assertThat(carried).describedAs("the carried slot is Acme's").isEqualTo(1)
        assertThat(otherRefused).describedAs("Acme's limit holds over the completion").isTrue()
        awaitNoSession(key)
        assertThat(manager.activeSessionCount(acme.orgId)).describedAs("the next start holds Acme's slot").isEqualTo(1)
        assertThat(next!!.orgId).isEqualTo(acme.orgId)
        manager.releaseSlot(next!!)
        assertThat(manager.activeSessionCount(acme.orgId)).isZero()
    }
}
