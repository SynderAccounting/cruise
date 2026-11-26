package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.http.HttpStatus
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException

@Suppress("UNCHECKED_CAST")
private fun <T> anyType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/**
 * Which portal action moves a task's GitHub identity, and which must not.
 *
 * The identity is not cosmetic: every PR, push, review request and merge of the task carries the owner's
 * GitHub account, so an unnoticed hand-over means someone else's name on someone's work.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceOwnershipTest {
    @Mock lateinit var repository: DeliveryTaskRepository

    private val taskLog by lazy { taskLogSpy(repository) }

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @Mock lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock lateinit var phasesResolver: DeliveryPhasesResolver

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var repoTargetRepository: DeliveryRepoTargetRepository

    @Mock lateinit var qaDeployService: QaDeployService

    private lateinit var deliveryService: DeliveryService

    /** The agent registry the real phase-executor policy reads. */
    private val agentRepository = Mockito.mock(DeliveryAgentRepository::class.java)
    private lateinit var taskGitHubIdentityService: TaskGitHubIdentityService

    @BeforeEach
    fun setUp() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(
            deliverySettingsResolver.getString(DeliverySettingKeys.QA_DEV_TESTING_LABEL, ""),
        ).thenReturn("dev.testing")
        `when`(repository.save(anyType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }
        taskGitHubIdentityService = portalUsers("dev@acme.example", "lead@acme.example")
        deliveryService = serviceWith(taskGitHubIdentityService)
    }

    private fun serviceWith(identity: TaskGitHubIdentityService): DeliveryService =
        DeliveryService(
            repository,
            jiraClient,
            agentSessionManager,
            gitHubClient,
            deliveryLifecycleService,
            deliverySettingsResolver,
            phasesResolver,
            workspaceManager,
            Mockito.mock(PhaseDocumentWorkspace::class.java),
            repoTargetRepository,
            RepoTargetTeardownService(gitHubClient, workspaceManager, GitExecutor(), deliverySettingsResolver),
            identity,
            troubleRecorder(taskLog = taskLog),
            qaDeployService,
            JiraPhaseContextReader(
                jiraClient,
                JiraImageStore(jiraClient, deliverySettingsResolver),
                noFigma(),
                deliverySettingsResolver,
                canonicalSourceSettings(),
            ),
            Mockito.mock(ReviewHandoffService::class.java),
            Mockito.mock(DeliveryBugFixRepository::class.java),
            Mockito.mock(DeliveryBugFixPrRepository::class.java),
            Mockito.mock(PhaseExecutor::class.java),
            Mockito.mock(ExternalAgentDispatchService::class.java),
            // A real policy over fresh mocks: an unstubbed resolver reads as "local", which is the default every
            // one of these tests assumes — a mocked policy would hand back null and NPE on .external.
            PhaseExecutorPolicyService(
                Mockito.mock(DeliverySettingsResolver::class.java),
                agentRepository,
            ),
            Mockito.mock(PhaseExecutionRepository::class.java),
            Mockito.mock(PhaseDocumentStore::class.java),
            Mockito.mock(DocumentStorageTargets::class.java),
            PhaseTimeline(taskWriter(repository), taskLog),
            taskLog,
            taskWriter(repository),
            startsInPlace(agentSessionManager),
            Mockito.mock(JiraHandoverService::class.java),
        )

    @AfterEach
    fun clearAuth() {
        SecurityContextHolder.clearContext()
        // These service calls leave an audit note for the aspect, which is not running here — take it, or it
        // rides the shared JUnit thread into the next class (AuditNoteTest asserts a clean thread).
        AuditNote.take()
    }

    private fun signedInAs(
        email: String,
        vararg roles: String,
    ) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(
                email,
                "n/a",
                roles.map {
                    SimpleGrantedAuthority("ROLE_$it")
                },
            )
    }

    /** A task with no repositories: enough to reach the ownership decision, which precedes every guard. */
    private fun task(
        status: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
        operator: String? = null,
        assigneeEmail: String? = null,
        startedBy: String = "jira-sync",
    ): Pair<DeliveryTask, UUID> {
        val task =
            DeliveryTask(
                issueKey = "ACME-1",
                phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = DeliveryPhase.IMPLEMENT,
                phaseStatus = status,
                startedBy = startedBy,
                operatorEmail = operator,
                assigneeEmail = assigneeEmail,
            )
        val id = UUID.randomUUID()
        val idField = BaseEntity::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(task, id)
        `when`(repository.findById(id)).thenReturn(Optional.of(task))
        return task to id
    }

    @Test
    fun `approving a task nobody owns does not make the approver its owner`() {
        val (t, id) = task(assigneeEmail = "dev@acme.example")
        signedInAs("lead@acme.example")

        deliveryService.advancePhase(id)

        assertNull(t.operatorEmail, "reviewing someone's work is not driving it")
        assertEquals("dev@acme.example", taskGitHubIdentityService.ownerOf(t), "the task stays with Jira's assignee")
    }

    @Test
    fun `approving does not take an owned task off its owner either`() {
        val (t, id) = task(operator = "dev@acme.example")
        signedInAs("lead@acme.example")

        deliveryService.advancePhase(id)

        assertEquals("dev@acme.example", t.operatorEmail)
    }

    @Test
    fun `starting a phase claims the task for whoever pressed Start`() {
        val (t, id) = task(status = PhaseStatus.PENDING)
        signedInAs("dev@acme.example")

        // The claim is decided before the "task has repositories" guard, which is what this task trips.
        assertThrows(IllegalStateException::class.java) { deliveryService.startPhase(id) }

        assertEquals("dev@acme.example", t.operatorEmail)
    }

    /** 2A: starting somebody's task does not move it under the starter's account — the owner it has is pinned. */
    @Test
    fun `starting a task its Jira assignee owns keeps it the assignee's`() {
        val (t, id) = task(status = PhaseStatus.PENDING, assigneeEmail = "dev@acme.example")
        signedInAs("lead@acme.example")

        assertThrows(IllegalStateException::class.java) { deliveryService.startPhase(id) }

        assertEquals("dev@acme.example", t.operatorEmail)
        assertEquals("dev@acme.example", taskGitHubIdentityService.ownerOf(t), "recording who started it moves nothing either")
    }

    @Test
    fun `starting a later phase leaves the first driver as the owner`() {
        val (t, id) = task(status = PhaseStatus.PENDING, operator = "dev@acme.example")
        signedInAs("lead@acme.example")

        assertThrows(IllegalStateException::class.java) { deliveryService.startPhase(id) }

        assertEquals("dev@acme.example", t.operatorEmail, "one task, one GitHub account — for its whole life")
    }

    /**
     * "Started by" on the card is meant to name who set the task going. On a synced task that was
     * `jira-sync` — nobody — for the rest of its life, however many people ran phases on it.
     */
    @Test
    fun `starting the first phase records who started the task`() {
        val (t, id) = task(status = PhaseStatus.PENDING)
        signedInAs("dev@acme.example")

        assertThrows(IllegalStateException::class.java) { deliveryService.startPhase(id) }

        assertEquals("dev@acme.example", t.startedBy, "jira-sync named nobody")
    }

    @Test
    fun `starting a later phase does not rewrite who started the task`() {
        val (t, id) = task(status = PhaseStatus.PENDING)
        t.startedBy = "dev@acme.example"
        signedInAs("lead@acme.example")

        assertThrows(IllegalStateException::class.java) { deliveryService.startPhase(id) }

        assertEquals("dev@acme.example", t.startedBy, "recorded once, on the first launch")
    }

    @Test
    fun `approving somebody else's phase does not make you the starter`() {
        val (t, id) = task(status = PhaseStatus.WAITING_APPROVAL)
        t.startedBy = "dev@acme.example"
        signedInAs("lead@acme.example")

        deliveryService.advancePhase(id)

        assertEquals("dev@acme.example", t.startedBy)
    }

    /**
     * Approving REVIEW by hand is the operator saying the review is done, so Jira has to follow — otherwise
     * the ticket sits in "In Review" while the portal has the task in QA, and only the automatic path (all
     * pull requests at the approval threshold) ever moved it.
     */
    @Test
    fun `approving REVIEW by hand moves the issue on in Jira`() {
        val (t, id) = task(status = PhaseStatus.WAITING_APPROVAL)
        t.phase = DeliveryPhase.REVIEW
        signedInAs("lead@acme.example")

        deliveryService.advancePhase(id)

        verify(deliveryLifecycleService).onReviewApprovedByOperator(t)
    }

    /**
     * Approving Review is NOT the end of the review. The task then waits for a tester — sometimes for days —
     * and reviewers keep commenting meanwhile, so the monitor keeps answering them. What ends the watch is
     * testing actually starting (`QaDeployService.markQaStarted`) or the pull request being merged or closed
     * (`PrReviewMonitorService.isSettled`).
     */
    @Test
    fun `approving REVIEW by hand keeps watching the pull requests until QA starts`() {
        val (t, id) = task(status = PhaseStatus.WAITING_APPROVAL)
        t.phase = DeliveryPhase.REVIEW
        val target =
            DeliveryRepoTarget(taskId = t.id!!, repo = "backend", branch = "ACME-1-AI", prUrl = "https://github.com/Org/backend/pull/7")
                .apply { reviewMonitorActive = true }
        t.repoTargets.add(target)
        signedInAs("lead@acme.example")

        deliveryService.advancePhase(id)

        assertEquals(DeliveryPhase.PREPARATION, t.phase)
        assertEquals(true, target.reviewMonitorActive, "the review continues until a tester picks the task up")
    }

    /** With no QA in the phase list there is no QA start to end the watch, so approving Review has to. */
    @Test
    fun `approving the last phase before DONE switches its review monitors off`() {
        val (t, id) = task(status = PhaseStatus.WAITING_APPROVAL)
        t.phases = "IMPLEMENT,REVIEW"
        t.phase = DeliveryPhase.REVIEW
        val target =
            DeliveryRepoTarget(taskId = t.id!!, repo = "backend", branch = "ACME-1-AI", prUrl = "https://github.com/Org/backend/pull/7")
                .apply { reviewMonitorActive = true }
        t.repoTargets.add(target)
        signedInAs("lead@acme.example")

        deliveryService.advancePhase(id)

        assertEquals(DeliveryPhase.DONE, t.phase)
        assertEquals(false, target.reviewMonitorActive, "nothing left to watch — the task is done")
    }

    @Test
    fun `approving any other phase by hand leaves its Jira status to the automatic path`() {
        val (t, id) = task(status = PhaseStatus.WAITING_APPROVAL)
        signedInAs("lead@acme.example")

        deliveryService.advancePhase(id)

        verify(deliveryLifecycleService, never()).onReviewApprovedByOperator(anyType(DeliveryTask::class.java))
    }

    /**
     * Approving QA closes the task and tells Jira the work is done — the same decision Start QA is, about the
     * same phase, so it answers to the same rule. See QaPhasePermissionTest for the rule itself.
     */
    @Test
    fun `approving the QA phase is refused to a developer without the dev-testing label`() {
        val (t, id) = task(status = PhaseStatus.WAITING_APPROVAL)
        t.phase = DeliveryPhase.TEST_RESULT
        signedInAs("dev@acme.example", Roles.USER, Roles.DEVELOPER)

        val e =
            Assertions.assertThrows(
                AccessDeniedException::class.java,
            ) { deliveryService.advancePhase(id) }

        assertTrue(e.message!!.contains("dev.testing"), "the refusal says what to add: ${e.message}")
        assertEquals(DeliveryPhase.TEST_RESULT, t.phase, "nothing moved")
    }

    @Test
    fun `a developer may approve the QA phase of an issue labelled for dev testing`() {
        val (t, id) = task(status = PhaseStatus.WAITING_APPROVAL)
        t.phase = DeliveryPhase.TEST_RESULT
        t.jiraLabels = "dev.testing"
        signedInAs("dev@acme.example", Roles.USER, Roles.DEVELOPER)

        deliveryService.advancePhase(id)

        assertEquals(DeliveryPhase.DONE, t.phase)
    }

    @Test
    fun `QA may approve the QA phase`() {
        val (t, id) = task(status = PhaseStatus.WAITING_APPROVAL)
        t.phase = DeliveryPhase.TEST_RESULT
        signedInAs("kate@acme.example", Roles.USER, Roles.QA)

        deliveryService.advancePhase(id)

        assertEquals(DeliveryPhase.DONE, t.phase)
    }

    /** Every other phase's Approve is untouched — the rule is about the QA phase only. */
    @Test
    fun `approving a non-QA phase needs no QA role`() {
        val (t, id) = task(status = PhaseStatus.WAITING_APPROVAL)
        t.phase = DeliveryPhase.REVIEW
        signedInAs("dev@acme.example", Roles.USER, Roles.DEVELOPER)

        deliveryService.advancePhase(id)

        assertEquals(DeliveryPhase.PREPARATION, t.phase)
    }

    /**
     * The audit page showed a truncated dump of the response for these actions, which could not even say which
     * phase was approved — and the response only carries the phase the task ended up in, never the one it left.
     */
    @Test
    fun `approving a phase records what it moved, from and to`() {
        val (t, id) = task(status = PhaseStatus.WAITING_APPROVAL)
        t.phase = DeliveryPhase.REVIEW
        signedInAs("lead@acme.example")

        deliveryService.advancePhase(id)

        assertEquals("ACME-1: approved REVIEW → PREPARATION", AuditNote.take())
    }

    @Test
    fun `an explicit hand-over moves the task, and says so in its log`() {
        val (t, id) = task(operator = "dev@acme.example")
        signedInAs("dev@acme.example")

        deliveryService.setOwner(id, "lead@acme.example")

        assertEquals("lead@acme.example", t.operatorEmail)
        val log = taskLog.textAppendedTo(t)
        assertTrue(log.contains("OWNER: lead@acme.example"), log)
        assertTrue(log.contains("was dev@acme.example"), "the log has to explain the change of account")
    }

    @Test
    fun `clearing the owner hands the task back to Jira's assignee`() {
        val (t, id) = task(operator = "lead@acme.example", assigneeEmail = "dev@acme.example")
        signedInAs("lead@acme.example")

        deliveryService.setOwner(id, null)

        assertNull(t.operatorEmail)
        assertEquals("dev@acme.example", taskGitHubIdentityService.ownerOf(t))
    }

    @Test
    fun `a hand-over to somebody who is not a portal user is refused`() {
        val (t, id) = task(operator = "dev@acme.example")
        signedInAs("dev@acme.example")

        // Only dev@ and lead@ exist in this test's portal user store.
        val refusal = assertThrows(IllegalArgumentException::class.java) { deliveryService.setOwner(id, "stranger@example.com") }

        assertEquals("Nobody with the email stranger@example.com works in this project", refusal.message)
        assertEquals("dev@acme.example", t.operatorEmail, "an owner with no portal account could only mean the shared token")
    }

    // ── Who may hand a task over ─────────────────────────────────────────────────
    // The owner's GitHub token is what an agent with a shell works under: handing somebody's task to yourself puts their
    // work under your account, and handing a task to somebody runs an agent under theirs. Neither is anybody's call.

    @Test
    fun `a member cannot take a task somebody owns`() {
        val (t, id) = task(operator = "dev@acme.example")
        signedInAs("lead@acme.example", Roles.DEVELOPER)

        val refusal = assertThrows(AccessDeniedException::class.java) { deliveryService.setOwner(id, "lead@acme.example") }

        assertTrue(refusal.message!!.contains("belongs to dev@acme.example"), refusal.message)
        assertEquals("dev@acme.example", t.operatorEmail)
    }

    @Test
    fun `a member cannot clear somebody's ownership either`() {
        val (t, id) = task(operator = "dev@acme.example")
        signedInAs("lead@acme.example", Roles.DEVELOPER)

        assertThrows(AccessDeniedException::class.java) { deliveryService.setOwner(id, null) }

        assertEquals("dev@acme.example", t.operatorEmail)
    }

    @Test
    fun `a member may run a task nobody owns as themselves, and give it to nobody else`() {
        val (t, id) = task()
        signedInAs("lead@acme.example", Roles.DEVELOPER)

        val refusal = assertThrows(AccessDeniedException::class.java) { deliveryService.setOwner(id, "dev@acme.example") }
        assertTrue(refusal.message!!.contains("has no owner"), refusal.message)
        assertNull(t.operatorEmail)

        deliveryService.setOwner(id, "lead@acme.example")
        assertEquals("lead@acme.example", t.operatorEmail)
    }

    @Test
    fun `a task owned through its Jira assignee is the assignee's to hand over`() {
        val (t, id) = task(assigneeEmail = "dev@acme.example")
        signedInAs("lead@acme.example", Roles.DEVELOPER)
        assertThrows(AccessDeniedException::class.java) { deliveryService.setOwner(id, "lead@acme.example") }

        signedInAs("dev@acme.example", Roles.DEVELOPER)
        deliveryService.setOwner(id, "lead@acme.example")
        assertEquals("lead@acme.example", t.operatorEmail)
    }

    /** One owner for the rule and the card: the person the work runs as — here who created the task, before Jira's assignee. */
    @Test
    fun `a task's creator who owns it hands it over, and its Jira assignee does not`() {
        val (t, id) = task(startedBy = "dev@acme.example", assigneeEmail = "lead@acme.example")

        signedInAs("lead@acme.example", Roles.DEVELOPER)
        assertThrows(AccessDeniedException::class.java) { deliveryService.setOwner(id, "lead@acme.example") }

        signedInAs("dev@acme.example", Roles.DEVELOPER)
        deliveryService.setOwner(id, "lead@acme.example")
        assertEquals("lead@acme.example", t.operatorEmail)
    }

    @Test
    fun `a manager and a project manager may hand anybody's task to anybody in the project`() {
        val (t, id) = task(operator = "dev@acme.example")

        signedInAs("pia@acme.example", Roles.PROJECT_MANAGER)
        deliveryService.setOwner(id, "lead@acme.example")
        assertEquals("lead@acme.example", t.operatorEmail)

        signedInAs("max@acme.example", Roles.MANAGER)
        deliveryService.setOwner(id, "dev@acme.example")
        assertEquals("dev@acme.example", t.operatorEmail)
    }

    /** One answer for an address with no account and one outside the project: the endpoint does not tell who uses the portal. */
    @Test
    fun `a hand-over to an account outside the task's project gets the same answer as one to nobody`() {
        val (t, id) = task(operator = "dev@acme.example")
        t.projectId = UUID.randomUUID()
        val onlyDevWorksThere = portalUsersReaching(setOf("dev@acme.example"), "dev@acme.example", "lead@acme.example")
        val guarded = serviceWith(onlyDevWorksThere)
        signedInAs("dev@acme.example")

        val outside = assertThrows(IllegalArgumentException::class.java) { guarded.setOwner(id, "lead@acme.example") }
        val nobody = assertThrows(IllegalArgumentException::class.java) { guarded.setOwner(id, "stranger@example.com") }

        assertEquals("Nobody with the email lead@acme.example works in this project", outside.message)
        assertEquals("Nobody with the email stranger@example.com works in this project", nobody.message)
        assertEquals("dev@acme.example", t.operatorEmail)
    }

    @Test
    fun `the card is told who may hand the task over`() {
        val (_, id) = task(operator = "dev@acme.example")

        signedInAs("dev@acme.example", Roles.DEVELOPER)
        assertTrue(deliveryService.getById(id).mayHandOver, "the owner")
        signedInAs("pia@acme.example", Roles.PROJECT_MANAGER)
        assertTrue(deliveryService.getById(id).mayHandOver, "the project's manager")
        signedInAs("lead@acme.example", Roles.DEVELOPER)
        assertEquals(false, deliveryService.getById(id).mayHandOver, "anybody else")
    }

    // ── Editing the phase list: only the future ──────────────────────────────────
    // Skipping is not undoing. A phase that ran left documents, commits and a Jira trail, and striking
    // it off the list changes none of that — it would only make the phase bar lie about what happened.

    /** Marks [phase] as having run, which is what "already started" means to updatePhases. */
    private fun DeliveryTask.ran(phase: DeliveryPhase) =
        apply {
            phaseTimings.add(
                DeliveryPhaseTiming(taskId = id!!, phase = phase, startedAt = Instant.now(), completedAt = Instant.now()),
            )
        }

    @Test
    fun `a phase that has already run cannot be skipped`() {
        val (t, id) = task()
        t.phase = DeliveryPhase.REVIEW
        t.ran(DeliveryPhase.IMPLEMENT)
        signedInAs("lead@acme.example")

        val refusal =
            assertThrows(IllegalStateException::class.java) {
                deliveryService.updatePhases(id, listOf("RESEARCH", "DESIGN", "PLAN", "REVIEW", "PREPARATION", "TESTING", "TEST_RESULT"))
            }

        assertTrue(refusal.message!!.contains("IMPLEMENT"), refusal.message)
        assertEquals(
            "IMPLEMENT,REVIEW",
            t.phases
                .split(",")
                .filter { it in listOf("IMPLEMENT", "REVIEW") }
                .joinToString(","),
        )
    }

    @Test
    fun `a phase the task is already past cannot be enabled`() {
        val (t, id) = task()
        t.phases = "IMPLEMENT,REVIEW"
        t.phase = DeliveryPhase.REVIEW
        t.ran(DeliveryPhase.IMPLEMENT)
        signedInAs("lead@acme.example")

        val refusal =
            assertThrows(IllegalStateException::class.java) {
                deliveryService.updatePhases(id, listOf("DESIGN", "IMPLEMENT", "REVIEW"))
            }

        assertTrue(refusal.message!!.contains("DESIGN"), refusal.message)
    }

    /**
     * An issue type can start a task further along — a bug without Research and Design. Until anything has run, those
     * phases are still ahead of it: putting one back moves the task back to it.
     */
    @Test
    fun `a skipped phase before the current one comes back while nothing has run, and the task goes back to it`() {
        val (t, id) = task(status = PhaseStatus.PENDING)
        t.phases = "PLAN,IMPLEMENT,REVIEW"
        t.phase = DeliveryPhase.PLAN
        signedInAs("lead@acme.example")

        deliveryService.updatePhases(id, listOf("RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW"))

        assertEquals("RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW", t.phases)
        assertEquals(DeliveryPhase.RESEARCH, t.phase)
        assertEquals(PhaseStatus.PENDING, t.phaseStatus)
    }

    @Test
    fun `putting back an earlier phase while dropping the current one still goes back to it`() {
        val (t, id) = task(status = PhaseStatus.PENDING)
        t.phases = "PLAN"
        t.phase = DeliveryPhase.PLAN
        signedInAs("lead@acme.example")

        deliveryService.updatePhases(id, listOf("RESEARCH"))

        assertEquals("RESEARCH", t.phases)
        assertEquals(DeliveryPhase.RESEARCH, t.phase)
    }

    /** Going back past a phase that ran would run it again — that is a Full rework, not an edit of what still runs. */
    @Test
    fun `an earlier phase stays out once anything between it and the current phase has run`() {
        val (t, id) = task(status = PhaseStatus.PENDING)
        t.phases = "PLAN,IMPLEMENT,REVIEW"
        t.phase = DeliveryPhase.IMPLEMENT
        t.ran(DeliveryPhase.PLAN)
        signedInAs("lead@acme.example")

        val refusal =
            assertThrows(IllegalStateException::class.java) { deliveryService.updatePhases(id, listOf("RESEARCH", "PLAN", "IMPLEMENT", "REVIEW")) }

        assertTrue(refusal.message!!.contains("RESEARCH"), refusal.message)
        assertEquals(DeliveryPhase.IMPLEMENT, t.phase)
    }

    @Test
    fun `an earlier phase stays out once the current phase has started`() {
        val (t, id) = task(status = PhaseStatus.FAILED)
        t.phases = "PLAN,IMPLEMENT,REVIEW"
        t.phase = DeliveryPhase.PLAN
        t.ran(DeliveryPhase.PLAN)
        signedInAs("lead@acme.example")

        assertThrows(IllegalStateException::class.java) { deliveryService.updatePhases(id, listOf("RESEARCH", "PLAN", "IMPLEMENT", "REVIEW")) }

        assertEquals(DeliveryPhase.PLAN, t.phase)
    }

    /** The one phase you may still skip is the one about to run — and then the task moves FORWARD. */
    @Test
    fun `skipping the current, unstarted phase advances to the next one instead of rewinding`() {
        val (t, id) = task()
        t.phases = "RESEARCH,DESIGN,IMPLEMENT,REVIEW"
        t.phase = DeliveryPhase.DESIGN
        t.ran(DeliveryPhase.RESEARCH)
        signedInAs("lead@acme.example")

        deliveryService.updatePhases(id, listOf("RESEARCH", "IMPLEMENT", "REVIEW"))

        assertEquals(DeliveryPhase.IMPLEMENT, t.phase, "it used to jump back to the first enabled phase")
        assertEquals(PhaseStatus.PENDING, t.phaseStatus)
        assertEquals(listOf<String?>(null), taskLog.replacementsOf(t), "the skipped phase's log is wiped")
        verify(repository).replaceLog(id, null, "DESIGN", "PHASES_CHANGED")
    }

    @Test
    fun `skipping a phase further ahead leaves the task where it is`() {
        val (t, id) = task()
        t.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        t.phase = DeliveryPhase.IMPLEMENT
        signedInAs("lead@acme.example")

        deliveryService.updatePhases(id, listOf("IMPLEMENT", "REVIEW"))

        assertEquals(DeliveryPhase.IMPLEMENT, t.phase)
        assertEquals("IMPLEMENT,REVIEW", t.phases)
    }

    @Test
    fun `skipping the current phase with nothing after it is refused rather than silently finishing the task`() {
        val (t, id) = task()
        t.phases = "IMPLEMENT,REVIEW"
        t.phase = DeliveryPhase.REVIEW
        t.ran(DeliveryPhase.IMPLEMENT)
        signedInAs("lead@acme.example")

        assertThrows(IllegalStateException::class.java) { deliveryService.updatePhases(id, listOf("IMPLEMENT")) }

        assertEquals(DeliveryPhase.REVIEW, t.phase)
    }

    // ── Who may choose the executor ──────────────────────────────────────────────
    // Choosing an agent puts this task's repository and credentials on somebody's machine, so it is the
    // task's own owner's call — or an admin's. Which agents they may then pick is the policy's rule.

    @Test
    fun `a stranger cannot choose who runs someone else's task`() {
        val (t, id) = task(operator = "kate@acme.example")
        signedInAs("dev@acme.example", Roles.DEVELOPER)

        assertThrows(AccessDeniedException::class.java) { deliveryService.updatePhaseExecutors(id, mapOf("IMPLEMENT" to "external:bot")) }

        assertNull(t.phaseExecutors)
    }

    /** A project manager runs the project, so whose machine takes its tasks' phases is their call too. */
    @Test
    fun `a project manager may choose who runs someone else's task in their project`() {
        val (t, id) = task(operator = "kate@acme.example")
        signedInAs("pia@acme.example", Roles.PROJECT_MANAGER)

        deliveryService.updatePhaseExecutors(id, mapOf("IMPLEMENT" to "external"))

        assertEquals("IMPLEMENT=external", t.phaseExecutors)
    }

    /** The Lead answers for how the project's work runs, so where its tasks' phases run is the Lead's call too. */
    @Test
    fun `a Lead may choose who runs someone else's task in their project`() {
        val (t, id) = task(operator = "kate@acme.example")
        signedInAs("lena@acme.example", Roles.LEAD)

        deliveryService.updatePhaseExecutors(id, mapOf("IMPLEMENT" to "local"))

        assertEquals("IMPLEMENT=local", t.phaseExecutors)
    }

    /** Choosing who runs a phase is all a Lead may decide on another person's task: handing it over stays the owner's. */
    @Test
    fun `a Lead still cannot hand someone else's task over`() {
        val (t, id) = task(operator = "kate@acme.example")
        signedInAs("lena@acme.example", Roles.LEAD)

        assertThrows(AccessDeniedException::class.java) { deliveryService.setOwner(id, "lena@acme.example") }

        assertEquals("kate@acme.example", t.operatorEmail)
    }

    @Test
    fun `a stranger is told who may choose who runs the task`() {
        val (_, id) = task(operator = "kate@acme.example")
        signedInAs("dev@acme.example", Roles.DEVELOPER)

        val refusal = assertThrows(AccessDeniedException::class.java) { deliveryService.updatePhaseExecutors(id, mapOf("IMPLEMENT" to "local")) }

        assertEquals(
            "ACME-1 belongs to kate@acme.example — only its owner, a manager, the project's Project Manager or its Lead can choose who runs a phase",
            refusal.message,
        )
    }

    @Test
    fun `an unclaimed task falls back to its Jira assignee`() {
        val (_, id) = task(assigneeEmail = "kate@acme.example")
        signedInAs("KATE@acme.example", Roles.DEVELOPER)

        // Reaches the policy rather than the ownership guard: there is no such agent, which is a 422 from
        // the policy, and getting that far is the point.
        val ex = assertThrows(ResponseStatusException::class.java) { deliveryService.updatePhaseExecutors(id, mapOf("IMPLEMENT" to "external:bot")) }

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, ex.statusCode)
    }

    @Test
    fun `a task nobody owns is an admin's to assign and nobody else's`() {
        val (_, id) = task()
        signedInAs("dev@acme.example", Roles.DEVELOPER)

        assertThrows(AccessDeniedException::class.java) { deliveryService.updatePhaseExecutors(id, mapOf("IMPLEMENT" to "local")) }
    }

    /**
     * The registry is shared: whoever may choose for a task may choose any active agent that serves the phase. The work
     * then runs on that agent's machine, under its owner's GitHub account — the picker names the owner.
     */
    @Test
    fun `the owner may hand a phase to an agent somebody else owns`() {
        val (t, id) = task(operator = "kate@acme.example")
        `when`(agentRepository.findAll()).thenReturn(
            listOf(DeliveryAgent(name = "bot", ownerEmail = "other@acme.example", phases = "IMPLEMENT,REVIEW", status = AgentStatus.ACTIVE)),
        )
        signedInAs("kate@acme.example", Roles.DEVELOPER)

        deliveryService.updatePhaseExecutors(id, mapOf("IMPLEMENT" to "external:bot"))

        assertEquals("IMPLEMENT=external:bot", t.phaseExecutors)
    }

    @Test
    fun `the owner may let whichever agent claims it first take the phase`() {
        val (t, id) = task(operator = "kate@acme.example")
        signedInAs("kate@acme.example", Roles.DEVELOPER)

        deliveryService.updatePhaseExecutors(id, mapOf("IMPLEMENT" to "external"))

        assertEquals("IMPLEMENT=external", t.phaseExecutors)
    }

    /** Leaving it out would follow the global setting, which may send every task's phase to an agent. */
    @Test
    fun `the owner may keep their task's phase on this server, whatever the global setting says`() {
        val (t, id) = task(operator = "kate@acme.example")
        t.phaseExecutors = "IMPLEMENT=external:bot"
        signedInAs("kate@acme.example", Roles.DEVELOPER)

        deliveryService.updatePhaseExecutors(id, mapOf("IMPLEMENT" to "local"))

        assertEquals("IMPLEMENT=local", t.phaseExecutors)
    }

    @Test
    fun `the owner may hand the phase back to the global setting`() {
        val (t, id) = task(operator = "kate@acme.example")
        t.phaseExecutors = "IMPLEMENT=external:bot"
        signedInAs("kate@acme.example", Roles.DEVELOPER)

        deliveryService.updatePhaseExecutors(id, emptyMap())

        assertNull(t.phaseExecutors)
    }
}
