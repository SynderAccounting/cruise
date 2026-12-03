package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.BugStep
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.BugFixReports
import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.domain.DeliveryBugFixPr
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.repository.DeliveryBugFixFeedbackRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.circleci.CircleCiClient
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.time.Instant
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyText(): String = ArgumentMatchers.anyString() ?: ""

/**
 * The QA bug fixes of two projects, side by side. A project's fixes still start one at a time, but what a start waits on —
 * the bug read from Jira, its screenshots, its worktrees — holds up neither another project's fixes nor its own project's next
 * decision; nor does the move of a finished fix's bug in Jira.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BugFixProjectsTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var bugFixRepository: DeliveryBugFixRepository

    @Mock lateinit var bugFixPrRepository: DeliveryBugFixPrRepository

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var phaseExecutor: PhaseExecutor

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var deliveryService: DeliveryService

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var bugFixReports: BugFixReports

    private val web = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme-web")
    private val app = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex-app")

    /** The fixes each project's queue holds, oldest first; the first not yet started is the next. */
    private val queues = mutableMapOf<Tenant, MutableList<DeliveryBugFix>>()

    /** The projects with a fix session running, as `existsByStatus(RUNNING)` reads them. */
    private val running = ConcurrentHashMap.newKeySet<Tenant>()

    /** The bugs whose fix session started, in order. */
    private val started = CopyOnWriteArrayList<String>()

    /** The bugs whose read from Jira waits until the test lets it go, with the latch it waits on. */
    private val slowJira = mutableMapOf<String, CountDownLatch>()
    private val inJira = mutableMapOf<String, CountDownLatch>()

    /** Transactions with no database behind them, safe on several threads at once. */
    private val noTransactions =
        object : PlatformTransactionManager {
            override fun getTransaction(definition: TransactionDefinition?): TransactionStatus = SimpleTransactionStatus()

            override fun commit(status: TransactionStatus) {}

            override fun rollback(status: TransactionStatus) {}
        }

    private lateinit var service: DeliveryQaBugfixService

    @BeforeEach
    fun setUp() {
        service =
            DeliveryQaBugfixService(
                taskRepository,
                bugFixRepository,
                bugFixPrRepository,
                mock(DeliveryBugFixFeedbackRepository::class.java),
                jiraClient,
                mock(GitHubClient::class.java),
                agentSessionManager,
                settings,
                deliveryService,
                workspaceManager,
                noPersonalTokens(),
                troubleRecorder(taskRepository),
                JiraImageStore(jiraClient, settings),
                ReviewCommentNoiseFilterService(settings),
                phaseExecutor,
                PrOpenerAssignerService(mock(GitHubClient::class.java)),
                CiFailureDigestService(mock(CircleCiClient::class.java)),
                taskWriter(taskRepository, noTransactions),
                bugFixReports,
                bugFixWriter(bugFixRepository, bugFixPrRepository, noTransactions),
                canonicalSourceSettings(),
            )
        `when`(settings.getString(anyText(), anyText())).thenAnswer { it.arguments[1] }
        `when`(settings.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)
        `when`(settings.bugStatus(BugStep.FIX_MERGED)).thenReturn("QUEUED FOR TEST")
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(emptyList())
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenAnswer { TenantContext.get() in running }
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenAnswer {
            queues[TenantContext.get()]?.firstOrNull { it.status == BugFixStatus.PENDING }
        }
        `when`(deliveryService.branchName(anyText(), anyText())).thenAnswer { "${it.arguments[0]}-fix" }
        `when`(workspaceManager.prepare(anyText(), anyText(), anyOfType(WorkspaceSpec::class.java)))
            .thenAnswer { ".worktrees/${it.arguments[1]}/${it.arguments[0]}" }
        `when`(jiraClient.getIssue(anyText())).thenAnswer { call ->
            val key = call.arguments[0] as String
            inJira[key]?.countDown()
            slowJira[key]?.await(10, TimeUnit.SECONDS)
            issue(key)
        }
        `when`(
            phaseExecutor.startWithSink(
                anyOfType(ExecutionSpec::class.java) ?: ExecutionSpec(ExecutionKind.BUGFIX, UUID(0, 0), "", "", "", null),
                anyOfType(SessionSink::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenAnswer { call ->
            TenantContext.get()?.let(running::add)
            started += (call.arguments[0] as ExecutionSpec).issueKey
            true
        }
    }

    /** A fix of a QA task of [tenant]'s project for bug [bugKey], waiting in its queue. */
    private fun queued(
        tenant: Tenant,
        bugKey: String,
    ): DeliveryBugFix {
        val task = DeliveryTask(issueKey = "${bugKey.substringBefore('-')}-1", phase = DeliveryPhase.TESTING).also(::withId)
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "backend", branch = "${task.issueKey}-AI-x"))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        val fix = DeliveryBugFix(taskId = task.id!!, bugKey = bugKey, bugSummary = "Bug $bugKey").also(::withId)
        fix.projectId = tenant.projectId
        `when`(bugFixRepository.findById(fix.id!!)).thenReturn(Optional.of(fix))
        queues.getOrPut(tenant) { mutableListOf() } += fix
        return fix
    }

    /** [bugKey]'s read from Jira waits until the latch this answers is let go; the second latch says it has begun. */
    private fun jiraIsSlowFor(bugKey: String): Pair<CountDownLatch, CountDownLatch> {
        val release = CountDownLatch(1)
        val reading = CountDownLatch(1)
        slowJira[bugKey] = release
        inJira[bugKey] = reading
        return release to reading
    }

    @Test
    fun `the bug fixes of two projects start side by side`() {
        queued(web, "WEB-2")
        queued(app, "APP-2")
        val (release, reading) = jiraIsSlowFor("WEB-2")
        val webStart = thread { TenantContext.run(web) { service.processNext() } }
        assertThat(reading.await(5, TimeUnit.SECONDS)).describedAs("web's start reads its bug in Jira").isTrue()

        // Web's start waits on Jira meanwhile: the other project's fix starts all the same.
        CompletableFuture.runAsync { TenantContext.run(app) { service.processNext() } }.get(5, TimeUnit.SECONDS)
        assertThat(started).containsExactly("APP-2")

        release.countDown()
        webStart.join(5_000)
        assertThat(started).containsExactly("APP-2", "WEB-2")
    }

    @Test
    fun `a project's next fix waits for the one being prepared, but not on that one's Jira read`() {
        queued(web, "WEB-2")
        queued(web, "WEB-3")
        val (release, reading) = jiraIsSlowFor("WEB-2")
        val first = thread { TenantContext.run(web) { service.processNext() } }
        assertThat(reading.await(5, TimeUnit.SECONDS)).isTrue()

        // Another pass of the same project answers at once: one of its fixes is being prepared.
        CompletableFuture.runAsync { TenantContext.run(web) { service.processNext() } }.get(5, TimeUnit.SECONDS)
        verify(jiraClient, never()).getIssue("WEB-3")

        release.countDown()
        first.join(5_000)
        // Asked meanwhile, the project's queue is looked at again once WEB-2 has started: it runs, so WEB-3 waits.
        assertThat(started).containsExactly("WEB-2")
        verify(bugFixRepository, times(2)).existsByStatus(BugFixStatus.RUNNING)
    }

    @Test
    fun `a session that ends while its start is still being wrapped up does not leave the next fix waiting`() {
        val first = queued(web, "WEB-2")
        queued(web, "WEB-3")
        // WEB-2's session fails at once: its end asks for the next fix while WEB-2's start is still running.
        `when`(
            phaseExecutor.startWithSink(
                anyOfType(ExecutionSpec::class.java) ?: ExecutionSpec(ExecutionKind.BUGFIX, UUID(0, 0), "", "", "", null),
                anyOfType(SessionSink::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenAnswer { call ->
            val bugKey = (call.arguments[0] as ExecutionSpec).issueKey
            started += bugKey
            if (bugKey == "WEB-2") {
                first.status = BugFixStatus.FAILED
                service.processNext()
            }
            true
        }

        TenantContext.run(web) { service.processNext() }

        assertThat(started).containsExactly("WEB-2", "WEB-3")
    }

    @Test
    fun `a finished fix's bug moves in Jira outside its project's lock, and only once`() {
        val done = queued(web, "WEB-2").apply { status = BugFixStatus.MONITORING }
        val pr =
            DeliveryBugFixPr(
                bugFixId = done.id!!,
                repo = "backend",
                fixBranch = "WEB-2-fix",
                baseBranch = "WEB-1-AI-x",
                merged = true,
                mergedAt = Instant.parse("2026-12-01T10:00:00Z"),
            ).also(::withId)
        `when`(bugFixPrRepository.findByBugFixId(done.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findByTaskId(done.taskId)).thenReturn(listOf(done))
        queued(web, "WEB-3")
        val release = CountDownLatch(1)
        val moving = CountDownLatch(1)
        `when`(jiraClient.transitionToStatus("WEB-2", "QUEUED FOR TEST")).thenAnswer {
            moving.countDown()
            release.await(10, TimeUnit.SECONDS)
            null
        }
        val refresh = thread { TenantContext.run(web) { service.refreshFixPrs(done.taskId) } }
        assertThat(moving.await(5, TimeUnit.SECONDS)).describedAs("the bug is being moved in Jira").isTrue()

        // Meanwhile: the project's next fix starts, and a second look at the finished one moves nothing.
        CompletableFuture.runAsync { TenantContext.run(web) { service.processNext() } }.get(5, TimeUnit.SECONDS)
        CompletableFuture.runAsync { TenantContext.run(web) { service.refreshFixPrs(done.taskId) } }.get(5, TimeUnit.SECONDS)
        assertThat(started).containsExactly("WEB-3")

        release.countDown()
        refresh.join(5_000)
        assertThat(done.status).isEqualTo(BugFixStatus.MERGED)
        verify(jiraClient, times(1)).transitionToStatus("WEB-2", "QUEUED FOR TEST")
    }

    private fun issue(key: String) =
        JiraIssue(
            key = key,
            summary = "Bug $key",
            status = "Open",
            issueType = "Bug",
            assignee = null,
            qaUsers = emptyList(),
            score = null,
            flagged = false,
            flagComment = null,
            parentKey = null,
            fixVersions = emptyList(),
            migrationConfigChanges = null,
            subtasks = emptyList(),
            timeSpentSeconds = null,
            aggregateTimeSpentSeconds = null,
            affectedProducts = emptyList(),
            affectedProjects = emptyList(),
            customFields = emptyMap(),
        )

    private fun withId(entity: BaseEntity) {
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(entity, UUID.randomUUID())
    }
}
