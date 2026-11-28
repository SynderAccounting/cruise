package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.SignUpSettings
import com.synder.cruise.security.SignupMode
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * Who may create an organization now, asked by the new-organization
 * wizard ([OrganizationOnboardingService]) and told to the UI (`/api/auth/me` `canCreateOrganization`): a person with a confirmed
 * address, never a demo account ([Roles.DEMO]); while they belong to no ACTIVE organization — none at all, or every one of theirs suspended or archived — only in
 * sign-up mode OPEN, while a member of an ACTIVE one creates one whatever the mode (a suspended organization does not open a closed sign-up); and only
 * while they created fewer organizations that are
 * not archived than `platform.organizations-per-person` ([OrganizationsPerPerson]). The count is read without a lock here: the wizard counts again under
 * the person's account
 * row's lock ([limitRefusal]), so two creates at once with one place left make one organization.
 */
@Component
class OrganizationCreationRule(
    private val signUp: SignUpSettings,
    private val organizations: OrganizationRepository,
    private val settings: DeliverySettingsResolver,
) {
    /**
     * Why [user] may not create an organization now — [activeMember]: whether they belong to an organization that is
     * ACTIVE — or null when they may.
     */
    fun refusal(
        user: User,
        activeMember: Boolean,
    ): OnboardingRefusal? {
        if (user.roles.any { it.name == Roles.DEMO }) return OnboardingRefusal.demoAccount()
        if (user.emailVerifiedAt == null) return OnboardingRefusal.emailNotVerified()
        if (!activeMember && signUp.mode() != SignupMode.OPEN) return OnboardingRefusal.signUpNotOpen()
        return limitRefusal(user.id!!)
    }

    /** `ORGANIZATION_LIMIT` while person [userId] created as many organizations as the limit, archived ones not counted; else null. */
    fun limitRefusal(userId: UUID): OnboardingRefusal? {
        val limit = OrganizationsPerPerson.of(settings)
        val created = organizations.countByCreatedByAndStatusNot(userId, OrganizationStatus.ARCHIVED)
        return if (created >= limit) OnboardingRefusal.organizationLimit(limit) else null
    }
}
