package com.synder.cruise.delivery.slack.service

import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.configuration.ProjectAddress
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.TaskSource
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.dto.CreateCruiseTaskRequest
import com.synder.cruise.delivery.dto.DeliveryTaskResponse
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.JiraCreateFields
import com.synder.cruise.delivery.service.NewTaskTarget
import com.synder.cruise.delivery.service.TaskActionPermission
import com.synder.cruise.delivery.slack.SlackTarget
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.service.ProjectReach
import com.synder.cruise.tenancy.service.ProjectRoles
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

@ExtendWith(MockitoExtension::class)
class SlackTaskServiceTest {
    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var deliveryService: DeliveryService

    @Mock lateinit var slackClient: SlackClient

    @Mock lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock lateinit var jiraCreateFields: JiraCreateFields

    @Mock lateinit var access: ProjectReach

    @Mock lateinit var roles: ProjectRoles

    private val projectId = UUID.randomUUID()
    private val target = SlackTarget("Acme", projectId, "Web", Tenant(UUID.randomUUID(), projectId))

    /** Slack runs as the organization's Slack project: its links are under its address unless [project] says otherwise. */
    private fun service(
        portalUrl: String = "https://cruise.example.com",
        project: ProjectAddress? = ProjectAddress("acme", "backend"),
        newTaskTarget: NewTaskTarget? = null,
    ) = SlackTaskService(
        userRepository,
        jiraClient,
        deliveryService,
        slackClient,
        deliverySettingsResolver,
        jiraCreateFields,
        PortalLinks(portalUrl) { project },
        access,
        roles,
        newTaskTarget,
    )

    private fun reaches(
        email: String,
        granted: Boolean,
    ) {
        `when`(access.reaches(email, projectId)).thenReturn(granted)
    }

    /** The account [stored] as the portal spells it, found for an address Slack reports in any case. */
    private fun account(
        reported: String,
        stored: User?,
    ) {
        `when`(userRepository.findAllByEmailInAnyCase(reported)).thenReturn(listOfNotNull(stored))
    }

    /** The Jira project is configuration now, not a constant in the service. */
    private fun configuredProject(key: String) {
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn(key)
    }

    @Test
    fun `an enabled member who reaches the Slack project may create tasks, as the portal spells the address`() {
        // Reaching the project names who a submission runs as; whether they may make tasks is their role's to say.
        account("U@acme.example", User(email = "u@acme.example"))
        reaches("u@acme.example", granted = true)
        assertEquals("u@acme.example", service().authorizedAs("U@acme.example", projectId))
    }

    @Test
    fun `an unknown address may not create tasks`() {
        account("x@acme.example", null)
        assertNull(service().authorizedAs("x@acme.example", projectId))
        verifyNoInteractions(access)
    }

    @Test
    fun `a disabled account may not create tasks`() {
        account("d@acme.example", User(email = "d@acme.example", enabled = false))
        assertNull(service().authorizedAs("d@acme.example", projectId))
        verifyNoInteractions(access)
    }

    /** An enabled account is not enough any more: someone of another organization, or without the project, is refused. */
    @Test
    fun `an enabled account that does not reach the Slack project may not create tasks`() {
        account("o@other.example", User(email = "o@other.example"))
        reaches("o@other.example", granted = false)
        assertNull(service().authorizedAs("o@other.example", projectId))
    }

    @Test
    fun `a submission of someone who does not reach the project is refused by DM, naming the project and the organization`() {
        `when`(slackClient.lookupEmail("U9")).thenReturn("o@other.example")
        account("o@other.example", User(email = "o@other.example"))
        reaches("o@other.example", granted = false)

        service().handleSubmission(target, "U9", "T", "D", startImmediately = true)

        verify(slackClient).sendDm("U9", "⛔ You don't have access to Web on Cruise — ask a manager of Acme.")
        verifyNoInteractions(jiraClient, deliveryService)
    }

    /** Reaching the project is not enough: as on the web, a member with no role in it only looks, and the DM says why. */
    @Test
    fun `a member with no role in the project is refused by DM with the reason, and nothing is made`() {
        `when`(slackClient.lookupEmail("U7")).thenReturn("v@acme.example")
        account("v@acme.example", User(email = "v@acme.example"))
        reaches("v@acme.example", granted = true)
        `when`(roles.rolesIn("v@acme.example", projectId)).thenReturn(emptySet())

        service().handleSubmission(target, "U7", "T", "D", startImmediately = true)

        verify(slackClient).sendDm("U7", "⛔ You can't create tasks in Web on Cruise. ${TaskActionPermission.VIEW_ONLY}.")
        verifyNoInteractions(jiraClient, deliveryService)
    }

    @Test
    fun `createAndMaybeStart creates SLACK-sourced task from new Jira issue and does not start when flag is false`() {
        `when`(jiraCreateFields.defaults()).thenReturn(emptyMap())
        configuredProject("ACME")
        `when`(jiraClient.createIssue("ACME", "Fix export", "It crashes", "Task", emptyMap())).thenReturn("ACME-1234")
        val resp =
            DeliveryTaskResponse(
                id = "id",
                issueKey = "ACME-1234",
                summary = "Fix export",
                phase = DeliveryPhase.RESEARCH,
                phaseStatus = PhaseStatus.PENDING,
                startedBy = "a@acme.example",
                startedAt = null,
                completedAt = null,
                createdAt = null,
                jiraStatus = null,
                testServer = null,
                testServerUrl = null,
                source = TaskSource.SLACK,
                currentRepoIndex = 0,
                queued = false,
                queuedAt = null,
            )
        `when`(deliveryService.createFromJira("ACME-1234", "a@acme.example", TaskSource.SLACK)).thenReturn(resp)

        val result = service().createAndMaybeStart("a@acme.example", "Fix export", "It crashes", startImmediately = false)

        assertTrue(result.issueKey == "ACME-1234")
        verify(deliveryService).createFromJira("ACME-1234", "a@acme.example", TaskSource.SLACK)
        verifyNoMoreInteractions(deliveryService)
    }

    @Test
    fun `with new tasks going to Cruise, createAndMaybeStart makes a task in Cruise in the primary repository and no Jira issue`() {
        val keys = DeliverySettingKeys
        `when`(deliverySettingsResolver.getString(keys.NEW_TASK_TARGET, "CRUISE")).thenReturn("CRUISE")
        `when`(deliverySettingsResolver.getString(keys.JIRA_PROJECT_KEY, "")).thenReturn("ACME")
        `when`(deliverySettingsResolver.getString(keys.PRIMARY_REPO, "")).thenReturn("backend")
        val request =
            CreateCruiseTaskRequest(title = "Fix export", description = "It crashes", repos = listOf("backend"))
        val resp =
            DeliveryTaskResponse(
                id = "id",
                issueKey = "WEB-1",
                summary = "Fix export",
                phase = DeliveryPhase.RESEARCH,
                phaseStatus = PhaseStatus.PENDING,
                startedBy = "a@acme.example",
                startedAt = null,
                completedAt = null,
                createdAt = null,
                jiraStatus = null,
                testServer = null,
                testServerUrl = null,
                source = TaskSource.SLACK,
                tracker = TaskTracker.NONE,
                currentRepoIndex = 0,
                queued = false,
                queuedAt = null,
            )
        `when`(deliveryService.createInCruise(request, "a@acme.example", TaskSource.SLACK)).thenReturn(resp)

        val result =
            service(
                newTaskTarget =
                    NewTaskTarget(deliverySettingsResolver),
            ).createAndMaybeStart("a@acme.example", "Fix export", "It crashes", startImmediately = false)

        assertTrue(result.issueKey == "WEB-1")
        verifyNoInteractions(jiraClient)
    }

    @Test
    fun `createAndMaybeStart merges jira-create-defaults into the new issue`() {
        `when`(jiraCreateFields.defaults()).thenReturn(mapOf("customfield_10001" to 1L))
        configuredProject("ACME")
        `when`(jiraClient.createIssue("ACME", "T", "D", "Task", mapOf("customfield_10001" to 1L))).thenReturn("ACME-9")
        `when`(deliveryService.createFromJira("ACME-9", "a@acme.example", TaskSource.SLACK)).thenReturn(slackResp("ACME-9"))

        service().createAndMaybeStart("a@acme.example", "T", "D", startImmediately = false)

        verify(jiraClient).createIssue("ACME", "T", "D", "Task", mapOf("customfield_10001" to 1L))
    }

    /** The start is answered at once and prepared afterwards: the DM says it was accepted, not that the phase started. */
    @Test
    fun `a task started from Slack is reported as created with its start accepted`() {
        submitted(start = { slackResp("ACME-7").copy(phaseStatus = PhaseStatus.RUNNING) })

        service().handleSubmission(target, "U1", "T", "D", startImmediately = true)

        verify(slackClient).sendDm(
            "U1",
            "✅ ACME-7 — \"x\" created; the start of RESEARCH was accepted.\n" +
                "📋 https://cruise.example.com/o/acme/p/backend/delivery/ACME-7 · 🔗 https://jira.example/browse/ACME-7",
        )
    }

    @Test
    fun `a task whose start was refused is reported as created, and not started`() {
        submitted(start = { throw IllegalStateException("No free session slot (2 of 2 in use).") })

        service().handleSubmission(target, "U1", "T", "D", startImmediately = true)

        verify(slackClient).sendDm(
            "U1",
            "✅ ACME-7 — \"x\" created, but its start was refused: No free session slot (2 of 2 in use).\n" +
                "📋 https://cruise.example.com/o/acme/p/backend/delivery/ACME-7 · 🔗 https://jira.example/browse/ACME-7",
        )
    }

    /** The link goes to the task's card on the portal that made it — FRONTEND_URL — not to one hard-coded portal's list. */
    @Test
    fun `the task link points at this portal's own address`() {
        submitted()

        service(portalUrl = "https://cruise.partner.io/").handleSubmission(target, "U1", "T", "D", startImmediately = false)

        verify(slackClient).sendDm(
            "U1",
            "✅ ACME-7 — \"x\" created.\n" +
                "📋 https://cruise.partner.io/o/acme/p/backend/delivery/ACME-7 · 🔗 https://jira.example/browse/ACME-7",
        )
    }

    /** A link with no project still works: the portal sends the old address to the project that has the task. */
    @Test
    fun `with no project known the task link is the old address`() {
        submitted()

        service(project = null).handleSubmission(target, "U1", "T", "D", startImmediately = false)

        verify(slackClient).sendDm(
            "U1",
            "✅ ACME-7 — \"x\" created.\n" +
                "📋 https://cruise.example.com/delivery/ACME-7 · 🔗 https://jira.example/browse/ACME-7",
        )
    }

    @Test
    fun `a portal that does not know its address links to Jira only`() {
        submitted()

        service(portalUrl = "").handleSubmission(target, "U1", "T", "D", startImmediately = false)

        verify(slackClient).sendDm("U1", "✅ ACME-7 — \"x\" created.\n🔗 https://jira.example/browse/ACME-7")
    }

    /** A Slack submission by an enabled member who reaches the project that creates ACME-7; starting it, when asked, answers what [start] does. */
    private fun submitted(start: (() -> DeliveryTaskResponse)? = null) {
        `when`(slackClient.lookupEmail("U1")).thenReturn("a@acme.example")
        account("a@acme.example", User(email = "a@acme.example"))
        reaches("a@acme.example", granted = true)
        `when`(roles.rolesIn("a@acme.example", projectId)).thenReturn(setOf(Roles.DEVELOPER))
        `when`(jiraCreateFields.defaults()).thenReturn(emptyMap())
        configuredProject("ACME")
        `when`(jiraClient.createIssue("ACME", "T", "D", "Task", emptyMap())).thenReturn("ACME-7")
        `when`(jiraClient.browseBaseUrl()).thenReturn("https://jira.example/browse")
        val created =
            slackResp("ACME-7").copy(
                id = UUID.randomUUID().toString(),
            )
        `when`(deliveryService.createFromJira("ACME-7", "a@acme.example", TaskSource.SLACK)).thenReturn(created)
        if (start != null) `when`(deliveryService.startPhase(UUID.fromString(created.id))).thenAnswer { start() }
    }

    private fun slackResp(key: String) =
        DeliveryTaskResponse(
            id = "id",
            issueKey = key,
            summary = "x",
            phase = DeliveryPhase.RESEARCH,
            phaseStatus = PhaseStatus.PENDING,
            startedBy = "a@acme.example",
            startedAt = null,
            completedAt = null,
            createdAt = null,
            jiraStatus = null,
            testServer = null,
            testServerUrl = null,
            source = TaskSource.SLACK,
            currentRepoIndex = 0,
            queued = false,
            queuedAt = null,
        )
}
