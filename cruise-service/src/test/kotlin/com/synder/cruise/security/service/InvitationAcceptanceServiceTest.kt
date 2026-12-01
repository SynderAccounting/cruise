package com.synder.cruise.security.service

import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.security.DemoAccountRefusal
import com.synder.cruise.security.SignUpLimits
import com.synder.cruise.security.asDemoAccount
import com.synder.cruise.security.dto.InvitationAnswerRequest
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.CompanyDomains
import com.synder.cruise.tenancy.repository.OrgInvitationProjectRepository
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.transaction.PlatformTransactionManager

/** The second line behind the request check: whatever path reaches the service, a demo account answers no invitation. */
class InvitationAcceptanceServiceTest {
    private val invitations = mock(OrgInvitationRepository::class.java)
    private val members = mock(OrgMemberRepository::class.java)
    private val users = mock(UserRepository::class.java)
    private val limits = mock(SignUpLimits::class.java)

    private val service =
        InvitationAcceptanceService(
            invitations,
            mock(OrgInvitationProjectRepository::class.java),
            mock(OrganizationRepository::class.java),
            mock(ProjectRepository::class.java),
            members,
            mock(ProjectMemberRepository::class.java),
            users,
            mock(RoleRepository::class.java),
            mock(CompanyDomains::class.java),
            mock(OpenInvitations::class.java),
            limits,
            mock(AuditLogRepository::class.java),
            mock(PlatformTransactionManager::class.java),
        )

    @Test
    fun `a demo account joins no organization by an invitation and turns none down`() {
        val answer = InvitationAnswerRequest(token = "invitation-token")
        asDemoAccount("demo@example.test") {
            assertThatThrownBy { service.accept("demo@example.test", answer) }.isInstanceOf(DemoAccountRefusal::class.java)
            assertThatThrownBy { service.decline("demo@example.test", answer) }.isInstanceOf(DemoAccountRefusal::class.java)
        }
        verifyNoInteractions(invitations, members, users, limits)
    }
}
