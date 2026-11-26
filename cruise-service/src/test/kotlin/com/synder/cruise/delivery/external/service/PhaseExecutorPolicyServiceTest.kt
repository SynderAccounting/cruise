package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionMode
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.web.server.ResponseStatusException

/**
 * Who runs a phase. The per-task assignment exists because the global switch is the wrong instrument
 * for the thing people actually want first — one task, one agent, everything else untouched.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PhaseExecutorPolicyServiceTest {
    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var agentRepository: DeliveryAgentRepository

    private lateinit var phaseExecutorPolicyService: PhaseExecutorPolicyService

    @BeforeEach
    fun setUp() {
        phaseExecutorPolicyService = PhaseExecutorPolicyService(settings, agentRepository)
        `when`(settings.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")).thenReturn("local")
        `when`(settings.getString(DeliverySettingKeys.ANALYST_EXECUTOR, "local")).thenReturn("local")
        agents(agent("implement-bot-1", "IMPLEMENT,REVIEW"))
    }

    private fun agent(
        name: String,
        phases: String,
        status: AgentStatus = AgentStatus.ACTIVE,
    ) = DeliveryAgent(name = name, ownerEmail = "a@acme.example", phases = phases, status = status)

    private fun agents(vararg list: DeliveryAgent) = `when`(agentRepository.findAll()).thenReturn(list.toList())

    private fun task(executors: String? = null) =
        DeliveryTask(issueKey = "ACME-1", phase = DeliveryPhase.IMPLEMENT).apply { phaseExecutors = executors }

    // ── Resolution ───────────────────────────────────────────────────────────────

    /**
     * An organization whose sessions do not run here: with nothing set, analysis and IMPLEMENT go to its own
     * agents, and the card's Default says so; REVIEW and the QA phases are no family's and stay as they are.
     */
    @Test
    fun `without local sessions, a family's setting that is not set means external`() {
        val acme = PhaseExecutorPolicyService(settings, agentRepository) { false }
        `when`(settings.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "external")).thenReturn("external")
        `when`(settings.getString(DeliverySettingKeys.ANALYST_EXECUTOR, "external")).thenReturn("external")

        assertThat(acme.resolve(task(), DeliveryPhase.IMPLEMENT)).isEqualTo(ExecutorChoice(external = true))
        assertThat(acme.resolve(task(), DeliveryPhase.RESEARCH)).isEqualTo(ExecutorChoice(external = true))
        assertThat(acme.resolve(task(), DeliveryPhase.REVIEW)).isEqualTo(ExecutorChoice.LOCAL)
        assertThat(acme.defaults()).containsEntry(DeliveryPhase.IMPLEMENT, "external").containsEntry(DeliveryPhase.PLAN, "external")
    }

    /** A project's own setting, or a task's card, saying local still wins — and then meets the local-session gate's sentence. */
    @Test
    fun `without local sessions, a project's local or a task's local still wins`() {
        val acme = PhaseExecutorPolicyService(settings, agentRepository) { false }
        `when`(settings.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "external")).thenReturn("local")
        `when`(settings.getString(DeliverySettingKeys.ANALYST_EXECUTOR, "external")).thenReturn("external")

        assertThat(acme.resolve(task(), DeliveryPhase.IMPLEMENT)).isEqualTo(ExecutorChoice.LOCAL)
        assertThat(acme.resolve(task("RESEARCH=local"), DeliveryPhase.RESEARCH)).isEqualTo(ExecutorChoice.LOCAL)
        assertThat(acme.defaults()).containsEntry(DeliveryPhase.IMPLEMENT, "local").containsEntry(DeliveryPhase.RESEARCH, "external")
    }

    /** The seed organization runs its sessions here: a family's setting that is not set means local, as it always did. */
    @Test
    fun `with local sessions, a family's setting that is not set means local, as before`() {
        val withLocalSessions = PhaseExecutorPolicyService(settings, agentRepository) { true }

        assertThat(withLocalSessions.resolve(task(), DeliveryPhase.IMPLEMENT)).isEqualTo(ExecutorChoice.LOCAL)
        assertThat(withLocalSessions.defaults().values).containsOnly("local")
        verify(settings, never()).getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "external")
    }

    @Test
    fun `nothing assigned and the global switch off — every phase is local`() {
        val t = task()

        assertThat(phaseExecutorPolicyService.resolve(t, DeliveryPhase.IMPLEMENT).external).isFalse()
        assertThat(phaseExecutorPolicyService.resolve(t, DeliveryPhase.PLAN).external).isFalse()
    }

    @Test
    fun `the global switch still sends every task's IMPLEMENT outside, and nothing else`() {
        `when`(settings.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")).thenReturn("external")
        val t = task()

        assertThat(phaseExecutorPolicyService.resolve(t, DeliveryPhase.IMPLEMENT).external).isTrue()
        assertThat(phaseExecutorPolicyService.resolve(t, DeliveryPhase.IMPLEMENT).agentName).isNull()
        assertThat(phaseExecutorPolicyService.resolve(t, DeliveryPhase.PLAN).external).isFalse()
    }

    /** The two families have their own switches: sending the analysis out must not move IMPLEMENT with it. */
    @Test
    fun `the analyst switch sends all three analysis phases outside, and nothing else`() {
        `when`(settings.getString(DeliverySettingKeys.ANALYST_EXECUTOR, "local")).thenReturn("external")
        val t = task()

        assertThat(phaseExecutorPolicyService.resolve(t, DeliveryPhase.RESEARCH).external).isTrue()
        assertThat(phaseExecutorPolicyService.resolve(t, DeliveryPhase.DESIGN).external).isTrue()
        assertThat(phaseExecutorPolicyService.resolve(t, DeliveryPhase.PLAN).external).isTrue()
        assertThat(phaseExecutorPolicyService.resolve(t, DeliveryPhase.IMPLEMENT).external).isFalse()
        assertThat(phaseExecutorPolicyService.resolve(t, DeliveryPhase.REVIEW).external).isFalse()
    }

    /** The Settings list offers a named agent too; it used to be read as anything but "external", that is, local. */
    @Test
    fun `the global setting may name the agent that takes every task's IMPLEMENT`() {
        `when`(settings.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")).thenReturn("external:implement-bot-1")

        val choice = phaseExecutorPolicyService.resolve(task(), DeliveryPhase.IMPLEMENT)

        assertThat(choice.external).isTrue()
        assertThat(choice.agentName).isEqualTo("implement-bot-1")
    }

    /** Disabled since it was chosen: work pinned to it would wait for nobody, so it goes to whichever agent claims it. */
    @Test
    fun `a global agent that is no longer active hands the work to any agent`() {
        `when`(settings.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")).thenReturn("external:gone-bot")

        val choice = phaseExecutorPolicyService.resolve(task(), DeliveryPhase.IMPLEMENT)

        assertThat(choice.external).isTrue()
        assertThat(choice.agentName).isNull()
    }

    @Test
    fun `a global agent that does not serve the phase hands the work to any agent`() {
        `when`(settings.getString(DeliverySettingKeys.ANALYST_EXECUTOR, "local")).thenReturn("external:implement-bot-1")

        val choice = phaseExecutorPolicyService.resolve(task(), DeliveryPhase.RESEARCH)

        assertThat(choice.external).isTrue()
        assertThat(choice.agentName).isNull()
    }

    // ── What a phase nobody chose runs on ────────────────────────────────────────
    // The card names it as Default: a task that chose nothing follows the global setting, and the card used to call that
    // Local whatever the setting said.

    @Test
    fun `the default of each assignable phase is its family's global setting, as a setting stores it`() {
        `when`(settings.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")).thenReturn("external:implement-bot-1")

        assertThat(phaseExecutorPolicyService.defaults()).containsExactlyEntriesOf(
            linkedMapOf(
                DeliveryPhase.RESEARCH to "local",
                DeliveryPhase.DESIGN to "local",
                DeliveryPhase.PLAN to "local",
                DeliveryPhase.IMPLEMENT to "external:implement-bot-1",
            ),
        )
    }

    @Test
    fun `a default naming an agent that cannot take the phase is any agent`() {
        `when`(settings.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")).thenReturn("external:gone-bot")

        assertThat(phaseExecutorPolicyService.defaults()[DeliveryPhase.IMPLEMENT]).isEqualTo("external")
    }

    // ── Validating the global settings ───────────────────────────────────────────

    @Test
    fun `an executor setting takes local, any agent, or an active agent serving the phase`() {
        assertThat(phaseExecutorPolicyService.validateGlobal(DeliverySettingKeys.IMPLEMENT_EXECUTOR, " Local ")).isEqualTo("local")
        assertThat(phaseExecutorPolicyService.validateGlobal(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "external")).isEqualTo("external")
        assertThat(phaseExecutorPolicyService.validateGlobal(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "external: implement-bot-1"))
            .isEqualTo("external:implement-bot-1")
    }

    @Test
    fun `a mistyped executor setting is refused, not read as local`() {
        assertThatThrownBy { phaseExecutorPolicyService.validateGlobal(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "extrenal") }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("extrenal")
    }

    @Test
    fun `an executor setting naming an unknown or unfit agent is refused`() {
        agents(agent("implement-bot-1", "IMPLEMENT,REVIEW"), agent("researcher", "RESEARCH,DESIGN"), agent("off", "IMPLEMENT", AgentStatus.DISABLED))

        assertThatThrownBy { phaseExecutorPolicyService.validateGlobal(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "external:nobody") }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("no active agent named \"nobody\"")
        assertThatThrownBy { phaseExecutorPolicyService.validateGlobal(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "external:off") }
            .isInstanceOf(ResponseStatusException::class.java)
        // The three analysis phases move together: an agent missing one of them would leave that phase waiting.
        assertThatThrownBy { phaseExecutorPolicyService.validateGlobal(DeliverySettingKeys.ANALYST_EXECUTOR, "external:researcher") }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("PLAN")
    }

    @Test
    fun `a setting that is not an executor is left as it is`() {
        assertThat(phaseExecutorPolicyService.validateGlobal(DeliverySettingKeys.GITHUB_ORG, " anything ")).isEqualTo(" anything ")
    }

    @Test
    fun `an explicit local on the task overrides the global analyst switch`() {
        `when`(settings.getString(DeliverySettingKeys.ANALYST_EXECUTOR, "local")).thenReturn("external")

        assertThat(phaseExecutorPolicyService.resolve(task("PLAN=local"), DeliveryPhase.PLAN).external).isFalse()
    }

    @Test
    fun `a task assignment names the agent that must take it`() {
        val choice = phaseExecutorPolicyService.resolve(task("IMPLEMENT=external:implement-bot-1"), DeliveryPhase.IMPLEMENT)

        assertThat(choice.external).isTrue()
        assertThat(choice.agentName).isEqualTo("implement-bot-1")
    }

    @Test
    fun `a task assignment of plain external means whoever claims it first`() {
        val choice = phaseExecutorPolicyService.resolve(task("IMPLEMENT=external"), DeliveryPhase.IMPLEMENT)

        assertThat(choice.external).isTrue()
        assertThat(choice.agentName).isNull()
    }

    /** The task wins over the global switch — that is the whole point of assigning per task. */
    @Test
    fun `an explicit local on the task overrides the global external switch`() {
        `when`(settings.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")).thenReturn("external")

        assertThat(phaseExecutorPolicyService.resolve(task("IMPLEMENT=local"), DeliveryPhase.IMPLEMENT).external).isFalse()
    }

    // ── What may be assigned ─────────────────────────────────────────────────────

    @Test
    fun `only phases the dispatch can build a work order for are assignable`() {
        agents(agent("everything-bot", "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"))

        assertThat(phaseExecutorPolicyService.assignablePhases())
            .containsExactly(DeliveryPhase.RESEARCH, DeliveryPhase.DESIGN, DeliveryPhase.PLAN, DeliveryPhase.IMPLEMENT)
    }

    @Test
    fun `an agent serving only some analysis phases makes only those assignable`() {
        agents(agent("analyst-bot", "RESEARCH,PLAN"))

        assertThat(phaseExecutorPolicyService.assignablePhases()).containsExactly(DeliveryPhase.RESEARCH, DeliveryPhase.PLAN)
    }

    @Test
    fun `no agent serves a dispatchable phase — nothing is assignable`() {
        agents(agent("qa-bot", "TESTING"))

        assertThat(phaseExecutorPolicyService.assignablePhases()).isEmpty()
    }

    @Test
    fun `a disabled agent does not make a phase assignable`() {
        agents(agent("implement-bot-1", "IMPLEMENT", status = AgentStatus.DISABLED))

        assertThat(phaseExecutorPolicyService.assignablePhases()).isEmpty()
    }

    // ── Validation ───────────────────────────────────────────────────────────────

    @Test
    fun `an assignment is normalised to CSV in phase order`() {
        assertThat(phaseExecutorPolicyService.validate(mapOf(DeliveryPhase.IMPLEMENT to "external:implement-bot-1")))
            .isEqualTo("IMPLEMENT=external:implement-bot-1")
    }

    @Test
    fun `an empty assignment stores null, not an empty string`() {
        assertThat(phaseExecutorPolicyService.validate(emptyMap())).isNull()
    }

    /** Leaving a phase out follows the global setting; only an explicit local keeps it here when that setting is external. */
    @Test
    fun `local is an assignment of its own, stored as such`() {
        assertThat(phaseExecutorPolicyService.validate(mapOf(DeliveryPhase.IMPLEMENT to " Local "))).isEqualTo("IMPLEMENT=local")
    }

    @Test
    fun `an executor the policy does not know is still refused`() {
        assertThatThrownBy { phaseExecutorPolicyService.validate(mapOf(DeliveryPhase.IMPLEMENT to "extrenal")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("unknown executor \"extrenal\"")
    }

    @Test
    fun `an analysis phase is assignable now that there is a queue for it`() {
        agents(agent("analyst-bot", "RESEARCH"))

        assertThat(phaseExecutorPolicyService.validate(mapOf(DeliveryPhase.RESEARCH to "external:analyst-bot")))
            .isEqualTo("RESEARCH=external:analyst-bot")
    }

    @Test
    fun `a phase the portal cannot dispatch is refused`() {
        assertThatThrownBy { phaseExecutorPolicyService.validate(mapOf(DeliveryPhase.TESTING to "external")) }
            .hasMessageContaining("TESTING cannot be run externally")
    }

    @Test
    fun `an unknown agent is refused — it would queue work nobody may claim`() {
        assertThatThrownBy { phaseExecutorPolicyService.validate(mapOf(DeliveryPhase.IMPLEMENT to "external:ghost")) }
            .hasMessageContaining("no active agent named")
    }

    @Test
    fun `an agent not enabled for the phase is refused`() {
        agents(agent("qa-bot", "TESTING"))

        assertThatThrownBy { phaseExecutorPolicyService.validate(mapOf(DeliveryPhase.IMPLEMENT to "external:qa-bot")) }
            .hasMessageContaining("not enabled for IMPLEMENT")
    }

    @Test
    fun `a disabled agent is refused even by name`() {
        agents(agent("implement-bot-1", "IMPLEMENT", status = AgentStatus.DISABLED))

        assertThatThrownBy { phaseExecutorPolicyService.validate(mapOf(DeliveryPhase.IMPLEMENT to "external:implement-bot-1")) }
            .hasMessageContaining("no active agent named")
    }

    // ── Who answers the review comments ──────────────────────────────────────────
    // The machine that wrote the code answers for it: it still has the branch, the dependencies and its
    // own name on the pull request. Before this, the branch only ever read the global switch, so a task
    // handed to one agent on its own card had its review comments answered by a local session.

    @Test
    fun `the agent that claimed IMPLEMENT is the one asked to fix the comments`() {
        agents(agent("implement-bot-1", "IMPLEMENT,REVIEW"))

        val choice = phaseExecutorPolicyService.reviewReworkExecutor(task(), ranImplement = "implement-bot-1")

        assertThat(choice).isEqualTo(ExecutorChoice(external = true, agentName = "implement-bot-1"))
    }

    @Test
    fun `who claimed it beats what the assignment said — plain external names nobody`() {
        agents(agent("bot-a", "IMPLEMENT,REVIEW"), agent("bot-b", "IMPLEMENT,REVIEW"))

        val choice = phaseExecutorPolicyService.reviewReworkExecutor(task("IMPLEMENT=external"), ranImplement = "bot-b")

        assertThat(choice.agentName).isEqualTo("bot-b")
    }

    @Test
    fun `an implementer not enabled for REVIEW sends the rework local, not to a stranger`() {
        // Pinning it to that agent would queue work it may not claim, and an unclaimed order has no lease
        // to expire — it would sit there for the life of the task.
        agents(agent("implement-bot-1", "IMPLEMENT"), agent("review-bot", "REVIEW"))

        assertThat(phaseExecutorPolicyService.reviewReworkExecutor(task(), ranImplement = "implement-bot-1")).isEqualTo(ExecutorChoice.LOCAL)
    }

    @Test
    fun `a disabled implementer sends the rework local`() {
        agents(agent("implement-bot-1", "IMPLEMENT,REVIEW", status = AgentStatus.DISABLED))

        assertThat(phaseExecutorPolicyService.reviewReworkExecutor(task(), ranImplement = "implement-bot-1")).isEqualTo(ExecutorChoice.LOCAL)
    }

    @Test
    fun `a named assignment stands in when nobody has claimed the work yet`() {
        agents(agent("implement-bot-1", "IMPLEMENT,REVIEW"))

        val choice = phaseExecutorPolicyService.reviewReworkExecutor(task("IMPLEMENT=external:implement-bot-1"), ranImplement = null)

        assertThat(choice.agentName).isEqualTo("implement-bot-1")
    }

    @Test
    fun `the global switch still queues the rework for any agent, as it always did`() {
        `when`(settings.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")).thenReturn("external")

        val choice = phaseExecutorPolicyService.reviewReworkExecutor(task(), ranImplement = null)

        assertThat(choice).isEqualTo(ExecutorChoice(external = true, agentName = null))
    }

    @Test
    fun `a task that never went outside keeps answering its comments locally`() {
        assertThat(phaseExecutorPolicyService.reviewReworkExecutor(task(), ranImplement = null)).isEqualTo(ExecutorChoice.LOCAL)
    }

    // ── Reworks ──────────────────────────────────────────────────────────────────

    @Test
    fun `a rework goes back to the agent that did the previous attempt while it is active and serves the phase`() {
        agents(agent("mac-1", "IMPLEMENT,REVIEW"))
        val any = ExecutorChoice(external = true)

        assertThat(
            phaseExecutorPolicyService.reworkAgent(DeliveryPhase.IMPLEMENT, ExecutionMode.REQUEST_CHANGES, any, previousClaimer = "mac-1"),
        ).isEqualTo("mac-1")
        assertThat(
            phaseExecutorPolicyService.reworkAgent(DeliveryPhase.IMPLEMENT, ExecutionMode.FULL_REWORK, any, previousClaimer = "mac-1"),
        ).isEqualTo("mac-1")
    }

    @Test
    fun `a rework whose previous agent is gone goes by the assignment`() {
        agents(agent("mac-1", "IMPLEMENT,REVIEW", status = AgentStatus.DISABLED))

        assertThat(
            phaseExecutorPolicyService.reworkAgent(DeliveryPhase.IMPLEMENT, ExecutionMode.REQUEST_CHANGES, ExecutorChoice(true), "mac-1"),
        ).isNull()
        assertThat(
            phaseExecutorPolicyService.reworkAgent(DeliveryPhase.IMPLEMENT, ExecutionMode.REQUEST_CHANGES, ExecutorChoice(true, "named"), "mac-1"),
        ).isEqualTo("named")
    }

    @Test
    fun `an analysis start-over and a first start go by the assignment, not the previous agent`() {
        agents(agent("mac-1", "PLAN"))

        assertThat(phaseExecutorPolicyService.reworkAgent(DeliveryPhase.PLAN, ExecutionMode.FULL_REWORK, ExecutorChoice(true), "mac-1")).isNull()
        assertThat(
            phaseExecutorPolicyService.reworkAgent(DeliveryPhase.PLAN, ExecutionMode.INITIAL, ExecutorChoice(true, "named"), "mac-1"),
        ).isEqualTo("named")
        assertThat(
            phaseExecutorPolicyService.reworkAgent(DeliveryPhase.PLAN, ExecutionMode.REQUEST_CHANGES, ExecutorChoice(true), "mac-1"),
        ).isEqualTo("mac-1")
    }

    /** An organization's default executor is local or external: an agent serves one project, so a default names none. */
    @Test
    fun `an organization's default executor names no agent`() {
        for (key in listOf(DeliverySettingKeys.IMPLEMENT_EXECUTOR, DeliverySettingKeys.ANALYST_EXECUTOR)) {
            assertThat(
                PhaseExecutorPolicyService.organizationDefaultProblem(key, " External:mac-1 "),
            ).describedAs(key).startsWith("$key for every project")
            for (value in listOf("local", "external", " External ", "external:")) {
                assertThat(PhaseExecutorPolicyService.organizationDefaultProblem(key, value)).describedAs("$key=$value").isNull()
            }
        }
        assertThat(PhaseExecutorPolicyService.organizationDefaultProblem(DeliverySettingKeys.BASE_BRANCH, "external:mac-1")).isNull()
    }
}
