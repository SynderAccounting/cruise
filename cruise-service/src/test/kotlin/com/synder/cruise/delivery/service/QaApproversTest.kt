package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.service.Membership
import com.synder.cruise.tenancy.service.ProjectAccess
import com.synder.cruise.tenancy.service.ProjectStanding
import com.synder.cruise.tenancy.service.TenantAccessService
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * Whom a QA agent may say approved a QA phase: QA in the task's project or a manager of its organization — the dev-testing
 * label lets nobody be named — and only an enabled account in the project. Everyone outside the project hears one sentence.
 */
class QaApproversTest {
    private val users = mock(UserRepository::class.java)
    private val access = mock(TenantAccessService::class.java)
    private val approvers = QaApprovers(users, access)

    private val acme = withId(Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE))
    private val web = withId(Project(orgId = acme.id!!, key = "web", name = "Web", storageKey = "acme-web"))
    private val api = withId(Project(orgId = acme.id!!, key = "api", name = "API", storageKey = "acme-api"))

    @BeforeEach
    fun setUp() {
        `when`(users.findAllByEmailInAnyCase(anyString())).thenReturn(emptyList())
    }

    private fun <T : BaseEntity> withId(entity: T): T {
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(entity, UUID.randomUUID())
        return entity
    }

    /** A task of web's waiting for its Testing to be approved; [labels] are its Jira labels. */
    private fun task(labels: String? = null) =
        DeliveryTask(issueKey = "ACME-77", phase = DeliveryPhase.TESTING, phaseStatus = PhaseStatus.WAITING_APPROVAL).apply {
            projectId = web.id
            jiraLabels = labels
        }

    /**
     * An account of [email], with the access [projects] gives it in Acme — a MANAGER of it when [manager]; in no
     * organization at all when [member] is false. Found by its own address only; a test adds other spellings.
     */
    private fun account(
        email: String = "anna@acme.example",
        projects: Map<Project, Set<String>> = mapOf(web to setOf(Roles.QA)),
        manager: Boolean = false,
        enabled: Boolean = true,
        member: Boolean = true,
    ): User {
        val user = withId(User(email = email, firstName = "Anna", lastName = "Tester", enabled = enabled, authProvider = AuthProvider.GOOGLE))
        `when`(users.findAllByEmailInAnyCase(email)).thenReturn(listOf(user))
        val membership =
            Membership(
                organization = acme,
                member = OrgMember(orgId = acme.id!!, userId = user.id!!, role = if (manager) Role(name = Roles.MANAGER) else null),
                projects = projects.map { (project, roles) -> ProjectAccess(project, roles) },
            )
        if (member) membership.projects.forEach { `when`(access.standingIn(email, it.project.id!!)).thenReturn(ProjectStanding(membership, it)) }
        return user
    }

    private fun refusal(check: QaApprovers.Check): String = (check as QaApprovers.Check.Refused).reason

    private fun outside(email: String) = "$email cannot approve this phase in this project"

    @Test
    fun `a QA of the task's project may approve, credited by the name and email of her account`() {
        account()

        val check = approvers.check(" anna@acme.example ", task())

        assertThat(check).isEqualTo(
            QaApprovers.Check.Allowed(QaApprover(email = "anna@acme.example", name = "Anna Tester", roles = setOf(Roles.QA))),
        )
    }

    @Test
    fun `a manager of the organization may approve though she holds no role in the project`() {
        account(projects = mapOf(web to emptySet(), api to emptySet()), manager = true)

        val check = approvers.check("anna@acme.example", task())

        assertThat((check as QaApprovers.Check.Allowed).approver.roles).containsExactly(Roles.MANAGER)
    }

    /** The label lets anyone press Approve on the card themselves; a relay is someone else's word, and takes the role. */
    @Test
    fun `a developer of the project is told she has no QA role, the dev-testing label or not`() {
        account(projects = mapOf(web to setOf(Roles.DEVELOPER, Roles.LEAD)))
        val reason =
            "anna@acme.example has no QA role here — a QA phase is approved through an agent only for the project's QA or a " +
                "manager of the organization"

        assertThat(refusal(approvers.check("anna@acme.example", task()))).isEqualTo(reason)
        assertThat(refusal(approvers.check("anna@acme.example", task(labels = "AI,dev.testing")))).isEqualTo(reason)
    }

    /** Whether an address is nobody's, disabled, or of another project or organization is not for the agent to learn. */
    @Test
    fun `everyone outside the task's project hears the same sentence`() {
        account(email = "api-qa@acme.example", projects = mapOf(api to setOf(Roles.QA)))
        account(email = "nowhere@acme.example", member = false)
        account(email = "disabled@acme.example", enabled = false)

        val refused = listOf("api-qa@acme.example", "nowhere@acme.example", "disabled@acme.example", "nobody@acme.example")

        refused.forEach { email -> assertThat(refusal(approvers.check(email, task()))).describedAs(email).isEqualTo(outside(email)) }
    }

    @Test
    fun `an address typed in another case finds the one account it names`() {
        val user = account()
        `when`(users.findAllByEmailInAnyCase("Anna@Acme.example")).thenReturn(listOf(user))

        assertThat((approvers.check("Anna@Acme.example", task()) as QaApprovers.Check.Allowed).approver.email).isEqualTo("anna@acme.example")
    }

    /** Two accounts whose emails differ only in case: picking either would credit someone the agent may not have meant. */
    @Test
    fun `an address two accounts share names nobody, even when both may approve`() {
        val lower = account(email = "twin@acme.example")
        val upper = account(email = "Twin@acme.example")
        `when`(users.findAllByEmailInAnyCase("twin@acme.example")).thenReturn(listOf(lower, upper))

        assertThat(refusal(approvers.check("twin@acme.example", task()))).isEqualTo(outside("twin@acme.example"))
    }

    @Test
    fun `an approval relayed for her names her and the agent`() {
        val approval = RelayedQaApproval(QaApprover("anna@acme.example", "Anna Tester", setOf(Roles.QA)), agent = "qa-bot")

        assertThat(approval.logLine).isEqualTo("Approved by Anna Tester (anna@acme.example) through QA agent qa-bot")
        assertThat(approval.credit).isEqualTo("Anna Tester (anna@acme.example) via QA agent qa-bot")
        assertThat(approval.auditSummary(DeliveryPhase.TESTING, "ACME-77"))
            .isEqualTo("Approved TESTING of ACME-77 for Anna Tester (anna@acme.example) through QA agent qa-bot")
    }
}
