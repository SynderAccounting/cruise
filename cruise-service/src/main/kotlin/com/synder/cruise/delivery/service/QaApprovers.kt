package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.service.TenantAccessService
import org.springframework.stereotype.Component

/**
 * Who a QA agent may say approved a QA phase ([com.synder.cruise.delivery.external.service.QaAgentService.approveFor]): an
 * enabled member of the task's project with the QA role there, or a manager of its organization, who reaches every project.
 * A relay is the agent asserting that someone else decided, so it takes the role itself: the dev-testing label, which lets
 * anyone in the project press Approve on the card, lets nobody be named.
 *
 * Membership is asked first, and everyone outside the task's project hears the same sentence — an address nobody has, a
 * disabled account, another organization's: which of them it was is not for an agent to learn (no two accounts differ in
 * email case alone). Only a member of the project hears why, when it is the role.
 *
 * The person is named by an email the agent was given, so it is matched as every typed address is — ignoring case — and
 * read back as the account has it before anything else asks about it ([TenantAccessService.standingIn] takes it that way). A
 * person may belong to several organizations: only their place in the task's project's organization counts.
 */
@Component
class QaApprovers(
    private val users: UserRepository,
    private val tenantAccessService: TenantAccessService,
) {
    /** What [check] found: the person, or why they may not approve, in words for the agent that named them. */
    sealed interface Check {
        data class Allowed(
            val approver: QaApprover,
        ) : Check

        data class Refused(
            val reason: String,
        ) : Check
    }

    /** Whether [approvedBy] may be credited with approving the QA phase [task] is in. Reads; changes nothing. */
    fun check(
        approvedBy: String,
        task: DeliveryTask,
    ): Check {
        val email = approvedBy.trim()
        val outside = Check.Refused("$email cannot approve this phase in this project")
        val user = users.findAllByEmailInAnyCase(email).singleOrNull() ?: return outside
        val standing = task.projectId?.let { tenantAccessService.standingIn(user.email, it) }
        if (standing == null || !user.enabled) return outside
        // The roles of the task's own organization: managing another organization of theirs counts for nothing here.
        val roles = standing.roles
        if (Roles.QA !in roles && Roles.MANAGER !in roles) {
            return Check.Refused(
                "${user.email} has no QA role here — a QA phase is approved through an agent only for the project's QA or a manager " +
                    "of the organization",
            )
        }
        return Check.Allowed(QaApprover(email = user.email, name = nameOf(user), roles = roles))
    }

    private fun nameOf(user: User): String =
        listOfNotNull(user.firstName, user.lastName)
            .joinToString(" ")
            .trim()
            .ifEmpty { user.email }
}
