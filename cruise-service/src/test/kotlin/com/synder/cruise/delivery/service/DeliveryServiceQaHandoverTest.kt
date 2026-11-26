package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.QaAgentActivity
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
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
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
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyString(): String = ArgumentMatchers.anyString()

/** Kotlin-safe eq(): Mockito's eq() returns null, which NPEs on non-null parameters. */
private fun <T> eqOf(value: T): T = ArgumentMatchers.eq(value) ?: value

/**
 * The two ways a task leaves a QA phase without a person pressing Approve on the card: a QA agent handing
 * Preparation to people, and the Jira sync closing a handed-over task once the issue is done. Both go through
 * the operator's own `advance`, minus the question "may the CALLER approve QA" — nobody is calling. And the
 * person's Approve a QA agent presses for them, which asks that question about the person; and what the card
 * shows of a QA agent at work.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceQaHandoverTest {
    @Mock lateinit var repository: DeliveryTaskRepository

    private val taskLog by lazy { taskLogSpy(repository) }

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var phaseExecutor: PhaseExecutor

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @Mock lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock lateinit var phasesResolver: DeliveryPhasesResolver

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var repoTargetRepository: DeliveryRepoTargetRepository

    @Mock lateinit var qaDeployService: QaDeployService

    @Mock lateinit var reviewHandoffService: ReviewHandoffService

    private lateinit var deliveryService: DeliveryService

    /** What QA agents said they are doing — what the card's "who is at work" reads. */
    private val qaActivity = QaAgentActivity()

    @BeforeEach
    fun setUp() {
        SecurityContextHolder.clearContext()
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("core")
        `when`(repository.save(anyOfType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }
        deliveryService =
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
                noPersonalTokens(),
                troubleRecorder(taskLog = taskLog),
                qaDeployService,
                JiraPhaseContextReader(
                    jiraClient,
                    JiraImageStore(jiraClient, deliverySettingsResolver),
                    noFigma(),
                    deliverySettingsResolver,
                    canonicalSourceSettings(),
                ),
                reviewHandoffService,
                Mockito.mock(DeliveryBugFixRepository::class.java),
                Mockito.mock(DeliveryBugFixPrRepository::class.java),
                phaseExecutor,
                Mockito.mock(ExternalAgentDispatchService::class.java),
                PhaseExecutorPolicyService(
                    Mockito.mock(DeliverySettingsResolver::class.java),
                    Mockito.mock(DeliveryAgentRepository::class.java),
                ),
                Mockito.mock(PhaseExecutionRepository::class.java),
                Mockito.mock(PhaseDocumentStore::class.java),
                Mockito.mock(DocumentStorageTargets::class.java),
                PhaseTimeline(taskWriter(repository), taskLog),
                taskLog,
                taskWriter(repository),
                startsInPlace(agentSessionManager),
                Mockito.mock(JiraHandoverService::class.java),
                qaAgentActivity = qaActivity,
            )
    }

    /** The agent's authentication some tests set must not outlive them on this thread. */
    @AfterEach
    fun clearContext() {
        SecurityContextHolder.clearContext()
        AuditNote.take()
        AuditNote.takeActor()
    }

    private fun task(
        phase: DeliveryPhase,
        status: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
        phases: String = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
        handedOver: Boolean = false,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-10", summary = "checkout", phases = phases, phase = phase, phaseStatus = status)
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(task, UUID.randomUUID())
        if (handedOver) task.qaHandedOverAt = Instant.now()
        `when`(repository.findById(task.id!!)).thenReturn(Optional.of(task))
        return task
    }

    // ── advanceOnQaHandover ─────────────────────────────────────────────────────

    @Test
    fun `a hand-over moves Preparation to Testing exactly as an Approve would, asking nobody`() {
        val t = task(DeliveryPhase.PREPARATION)

        deliveryService.advanceOnQaHandover(t.id!!)

        assertThat(t.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(t.phaseTimings.first { it.phase == DeliveryPhase.TESTING }.startedAt).isNotNull()
        assertThat(taskLog.replacementsOf(t)).containsExactly(null)
    }

    @Test
    fun `a hand-over is Preparation's alone`() {
        val t = task(DeliveryPhase.TESTING)

        assertThatThrownBy { deliveryService.advanceOnQaHandover(t.id!!) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("only PREPARATION")
        assertThat(t.phase).isEqualTo(DeliveryPhase.TESTING)
    }

    @Test
    fun `a hand-over with no Testing phase is refused rather than closing the task`() {
        val t = task(DeliveryPhase.PREPARATION, phases = "IMPLEMENT,REVIEW,PREPARATION")

        assertThatThrownBy { deliveryService.advanceOnQaHandover(t.id!!) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("no TESTING phase")
        assertThat(t.phase).isEqualTo(DeliveryPhase.PREPARATION)
        verify(deliveryLifecycleService, never()).onTaskDone(anyOfType(DeliveryTask::class.java))
    }

    // ── closeOnJiraDone ─────────────────────────────────────────────────────────

    @Test
    fun `Jira done closes a handed-over task from Testing, dropping Test result on the way`() {
        val t = task(DeliveryPhase.TESTING, handedOver = true)

        deliveryService.closeOnJiraDone(t.id!!, "MERGE TO PROD")

        assertThat(t.phase).isEqualTo(DeliveryPhase.DONE)
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.COMPLETED)
        assertThat(t.completedAt).isNotNull()
        assertThat(t.phasesList()).doesNotContain(DeliveryPhase.TEST_RESULT)
        // A person moved the issue; the portal only catches up — no transition, no "QA approved" comment.
        verify(deliveryLifecycleService, never()).onTaskDone(t)
        verify(jiraClient, never()).addComment(anyString(), anyString())
    }

    @Test
    fun `Jira done closes a handed-over task from Test result too`() {
        val t = task(DeliveryPhase.TEST_RESULT, phases = "IMPLEMENT,REVIEW,PREPARATION,TEST_RESULT", handedOver = true)

        deliveryService.closeOnJiraDone(t.id!!, "MERGE TO PROD")

        assertThat(t.phase).isEqualTo(DeliveryPhase.DONE)
    }

    @Test
    fun `a task nobody handed over is not closed by Jira`() {
        val t = task(DeliveryPhase.TESTING)

        assertThatThrownBy { deliveryService.closeOnJiraDone(t.id!!, "MERGE TO PROD") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("not handed over")
        assertThat(t.phase).isEqualTo(DeliveryPhase.TESTING)
        verify(deliveryLifecycleService, never()).onTaskDone(t)
    }

    @Test
    fun `a handed-over task outside QA is left alone`() {
        // A rework took it back to IMPLEMENT; whatever Jira says, the portal is working on it.
        val t = task(DeliveryPhase.IMPLEMENT, status = PhaseStatus.RUNNING, handedOver = true)

        assertThatThrownBy { deliveryService.closeOnJiraDone(t.id!!, "MERGE TO PROD") }
            .hasMessageContaining("not a QA phase")
        assertThat(t.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
    }

    // ── approveQaRelayed ────────────────────────────────────────────────────────

    private val anna = QaApprover(email = "anna@acme.example", name = "Anna Tester", roles = setOf(Roles.QA))

    /** The call as the agent API makes it: the agent's own authentication, which holds no role a QA gate knows. */
    private fun asAgent() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("qa-bot", null, listOf(SimpleGrantedAuthority("ROLE_${Roles.AGENT}")))
    }

    @Test
    fun `an approval relayed for a QA person is the card's Approve, asking about her roles, and its audit row is hers`() {
        asAgent()
        val t = task(DeliveryPhase.TESTING)
        AuditNote.take()

        deliveryService.approveQaRelayed(t.id!!, RelayedQaApproval(anna, "qa-bot"))

        assertThat(t.phase).isEqualTo(DeliveryPhase.TEST_RESULT)
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(t.phaseTimings.first { it.phase == DeliveryPhase.TEST_RESULT }.startedAt).isNotNull()
        assertThat(taskLog.replacementsOf(t)).containsExactly(null)
        assertThat(taskLog.appendedTo(t))
            .containsExactly("Approved by Anna Tester (anna@acme.example) through QA agent qa-bot — TESTING → TEST_RESULT\n")
        assertThat(AuditNote.take()).isEqualTo("Approved TESTING of ACME-10 for Anna Tester (anna@acme.example) through QA agent qa-bot")
        assertThat(AuditNote.takeActor()).describedAs("the audit row's user").isEqualTo("anna@acme.example")
    }

    @Test
    fun `the card's own Approve names nobody else in its audit row`() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("anna@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_${Roles.QA}")))
        val t = task(DeliveryPhase.TESTING)

        deliveryService.advancePhase(t.id!!)

        assertThat(AuditNote.take()).isEqualTo("ACME-10: approved TESTING → TEST_RESULT")
        assertThat(AuditNote.takeActor()).isNull()
    }

    /**
     * The person's audit row is written in the request's project, and she was checked against the task's: a request running
     * anywhere else — another project, the platform reading across all of them — relays nothing.
     */
    @Test
    fun `an approval is not relayed from another project than the task's`() {
        asAgent()
        val t = task(DeliveryPhase.TESTING).apply { projectId = UUID.randomUUID() }
        val elsewhere =
            Tenant(UUID.randomUUID(), UUID.randomUUID())

        assertThatThrownBy {
            TenantContext
                .run(elsewhere) { deliveryService.approveQaRelayed(t.id!!, RelayedQaApproval(anna, "qa-bot")) }
        }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("cannot be relayed across projects")
        assertThat(t.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(AuditNote.takeActor()).isNull()
    }

    @Test
    fun `a relayed approval of the last QA phase closes the task, and the done comment credits the person`() {
        asAgent()
        val t = task(DeliveryPhase.TEST_RESULT)

        deliveryService.approveQaRelayed(t.id!!, RelayedQaApproval(anna, "qa-bot"))

        assertThat(t.phase).isEqualTo(DeliveryPhase.DONE)
        verify(deliveryLifecycleService).onTaskDone(anyOfType(DeliveryTask::class.java), eqOf("Anna Tester (anna@acme.example) via QA agent qa-bot"))
        verify(deliveryLifecycleService, never()).onTaskDone(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `a relayed approval answers to the QA gate with the person's roles, whatever the agent holds`() {
        asAgent()
        val t = task(DeliveryPhase.TESTING)
        val developer = anna.copy(roles = setOf(Roles.DEVELOPER))

        assertThatThrownBy { deliveryService.approveQaRelayed(t.id!!, RelayedQaApproval(developer, "qa-bot")) }
            .isInstanceOf(AccessDeniedException::class.java)
        assertThat(t.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(taskLog.appendedTo(t)).isEmpty()
        assertThat(AuditNote.takeActor()).describedAs("a refused approval names nobody").isNull()
    }

    /** On the card the label lets anyone approve; a relay is someone else's word, so the gate asks for the role. */
    @Test
    fun `a relay for someone without the QA role is refused even on an issue labelled for dev testing`() {
        asAgent()
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.QA_DEV_TESTING_LABEL, ""))
            .thenReturn("dev.testing")
        val t = task(DeliveryPhase.TESTING).apply { jiraLabels = "dev.testing" }

        assertThatThrownBy { deliveryService.approveQaRelayed(t.id!!, RelayedQaApproval(anna.copy(roles = setOf(Roles.DEVELOPER)), "qa-bot")) }
            .isInstanceOf(AccessDeniedException::class.java)
        assertThat(t.phase).isEqualTo(DeliveryPhase.TESTING)
    }

    @Test
    fun `nothing but a QA phase is approved on someone's behalf`() {
        asAgent()
        val t = task(DeliveryPhase.REVIEW)

        assertThatThrownBy { deliveryService.approveQaRelayed(t.id!!, RelayedQaApproval(anna, "qa-bot")) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("only a QA phase")
        assertThat(t.phase).isEqualTo(DeliveryPhase.REVIEW)
    }

    // ── the QA agent at work, on the card ───────────────────────────────────────

    @Test
    fun `the card names the QA agent its heartbeat says is at work on the phase, with its note`() {
        val t = task(DeliveryPhase.TESTING)
        qaActivity.heard(t.id!!, DeliveryPhase.TESTING, "qa-bot", "checking the CSV export")

        val working = deliveryService.getById(t.id!!).qaAgentWorking

        assertThat(working?.agent).isEqualTo("qa-bot")
        assertThat(working?.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(working?.note).isEqualTo("checking the CSV export")
        assertThat(working?.lastHeardAt).isNotNull()
    }

    @Test
    fun `the card names nobody once the phase the agent was heard on is approved`() {
        val t = task(DeliveryPhase.TESTING)
        qaActivity.heard(t.id!!, DeliveryPhase.TESTING, "qa-bot", null)

        t.phase = DeliveryPhase.TEST_RESULT

        assertThat(deliveryService.getById(t.id!!).qaAgentWorking).isNull()
    }

    @Test
    fun `a QA phase that is not waiting refuses the close, and the sync will try again`() {
        // A side session (Merge conflicts) can leave a QA task RUNNING; advance refuses that status and the
        // refusal has to surface rather than force the task closed under a live session.
        val t = task(DeliveryPhase.TESTING, status = PhaseStatus.RUNNING, handedOver = true)

        assertThatThrownBy { deliveryService.closeOnJiraDone(t.id!!, "MERGE TO PROD") }
            .hasMessageContaining("Cannot advance")
        assertThat(t.phase).isEqualTo(DeliveryPhase.TESTING)
        // Nothing may change on a refusal: the phase list keeps Test result.
        assertThat(t.phasesList()).contains(DeliveryPhase.TEST_RESULT)
    }
}
