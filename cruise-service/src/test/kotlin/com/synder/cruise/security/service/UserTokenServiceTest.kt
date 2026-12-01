package com.synder.cruise.security.service

import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.integration.github.GitHubAccessProbe
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.PersonalTokenHosts
import com.synder.cruise.security.DemoAccountRefusal
import com.synder.cruise.security.asDemoAccount
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.domain.UserProjectToken
import com.synder.cruise.security.repository.UserProjectTokenRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.crypto.TEST_DATA_KEY
import com.synder.cruise.shared.crypto.service.EncryptionService
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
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
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

/** Kotlin-safe `any()`: Mockito's returns null, which a non-null Kotlin parameter refuses. */
private fun <T> anyOfType(type: Class<T>): T = ArgumentMatchers.any(type)

/**
 * A person's GitHub tokens, one per project: a token belongs to one project, so the lookup takes the project's own or none;
 * one token is saved for several projects at once, all of them or none; and Test runs on the project's repositories.
 */
class UserTokenServiceTest {
    private val encryption = EncryptionService(TEST_DATA_KEY)
    private val users = mock(UserRepository::class.java)
    private val gitHub = mock(GitHubClient::class.java)
    private val probe = mock(GitHubAccessProbe::class.java)
    private val projectTokens = mock(UserProjectTokenRepository::class.java)
    private val access = mock(TenantAccessService::class.java)
    private val audit = mock(AuditLogRepository::class.java)
    private val service = UserTokenService(users, encryption, gitHub, probe, projectTokens, access, audit, mock(PersonalTokenHosts::class.java))

    private val acme = withId(Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE))
    private val web = withId(Project(orgId = acme.id!!, key = "web", name = "Web", storageKey = "acme-web"))
    private val api = withId(Project(orgId = acme.id!!, key = "api", name = "API", storageKey = "acme-api"))
    private val anya = withId(User(email = "anya@acme.example"))
    private val membership =
        Membership(acme, withId(OrgMember(orgId = acme.id!!, userId = anya.id!!)), listOf(web, api).map { ProjectAccess(it, emptySet()) })

    /** The tenant each probe of the repositories ran in: what decides whose repositories it read. */
    private val probedIn = mutableListOf<Tenant?>()

    /** Each token row written: the project, and the value as stored. */
    private val upserted = mutableListOf<Pair<UUID, String>>()

    /** The summaries of the audit rows written. */
    private val audited = mutableListOf<String>()

    init {
        `when`(users.findByEmail(anya.email)).thenReturn(anya)
        `when`(access.membershipsOf(anya.email)).thenReturn(listOf(membership))
        `when`(access.standingIn(anya.email, web.id!!)).thenReturn(ProjectStanding(membership, membership.projects.first()))
        `when`(projectTokens.findByUserIdAndProjectId(anya.id!!, web.id!!))
            .thenReturn(UserProjectToken(anya.id!!, web.id!!, encryption.encrypt("ghp_web")))
        `when`(projectTokens.upsert(anyOfType(UUID::class.java), anyOfType(UUID::class.java), anyString())).thenAnswer {
            upserted += (it.arguments[1] as UUID) to (it.arguments[2] as String)
            1
        }
        `when`(audit.save(anyOfType(AuditLog::class.java))).thenAnswer {
            val row = it.arguments[0] as AuditLog
            audited += Regex("\"summary\":\"([^\"]*)\"").find(row.details!!)!!.groupValues[1]
            row
        }
        `when`(gitHub.checkHealthWithToken("ghp_web")).thenReturn(true)
        `when`(gitHub.checkHealthWithToken("ghp_typed")).thenReturn(true)
        `when`(probe.unreadableTargets("ghp_web")).thenAnswer {
            probedIn += TenantContext.get()
            emptyList<Any>()
        }
        `when`(probe.unreadableTargets("ghp_typed")).thenAnswer {
            probedIn += TenantContext.get()
            emptyList<Any>()
        }
    }

    @Test
    fun `a project's saved token is tested on that project's repositories, in its tenant`() {
        val result = service.testGithub(anya.email, overrideToken = null, projectId = web.id!!)

        assertThat(result.status).isEqualTo("OK")
        assertThat(probedIn).containsExactly(Tenant(acme.id!!, web.id, "acme-web"))
    }

    @Test
    fun `a token typed in is tested in the project named, before it is saved`() {
        assertThat(service.testGithub(anya.email, overrideToken = "ghp_typed", projectId = web.id!!).status).isEqualTo("OK")
        assertThat(probedIn).containsExactly(Tenant(acme.id!!, web.id, "acme-web"))
    }

    /** No account-level token to fall back on: a project with no token of the person's is not configured. */
    @Test
    fun `Test of a project with no token saved is not configured, and a project not reached is not found`() {
        `when`(access.standingIn(anya.email, api.id!!)).thenReturn(ProjectStanding(membership, membership.projects.last()))

        assertThat(service.testGithub(anya.email, overrideToken = null, projectId = api.id!!).status).isEqualTo("NOT_CONFIGURED")
        assertThatThrownBy { service.testGithub(anya.email, overrideToken = "ghp_typed", projectId = UUID.randomUUID()) }
            .isInstanceOf(NotFoundException::class.java)
        assertThat(probedIn).isEmpty()
    }

    @Test
    fun `the lookup takes the project's own token, and none for a project without one or no project`() {
        assertThat(service.githubTokenFor(anya.email, web.id)).isEqualTo("ghp_web")
        assertThat(service.githubTokenFor(anya.email, api.id)).describedAs("a project with no token of hers").isNull()
        assertThat(service.githubTokenFor(anya.email, null)).describedAs("a task with no project").isNull()
        assertThat(service.githubTokenFor("nobody@acme.example", web.id)).isNull()
    }

    @Test
    fun `whose token a project's work runs under is the project's own or none`() {
        `when`(projectTokens.existsForEmail(anya.email, web.id!!)).thenReturn(true)

        assertThat(service.tokenSourceFor(anya.email, web.id)).isEqualTo(GitHubTokenSource.PROJECT)
        assertThat(service.tokenSourceFor(anya.email, api.id)).isEqualTo(GitHubTokenSource.NONE)
        assertThat(service.tokenSourceFor(anya.email, null)).isEqualTo(GitHubTokenSource.NONE)
        assertThat(service.hasGithubTokenFor(anya.email, web.id)).isTrue()
        assertThat(service.hasGithubTokenFor(anya.email, api.id)).isFalse()
    }

    @Test
    fun `a people page counts the tokens saved for its project only`() {
        val bea = withId(User(email = "bea@acme.example"))
        `when`(projectTokens.findUserIdsWithToken(web.id!!, listOf(anya.id!!, bea.id!!))).thenReturn(listOf(bea.id!!))

        assertThat(service.withGithubTokenFor(listOf(anya, bea), web.id!!)).containsExactly(bea.id)
        assertThat(service.withGithubTokenFor(emptyList(), web.id!!)).isEmpty()
    }

    @Test
    fun `one token is saved for several projects, encrypted, each audited`() {
        val tokens = service.setTokenForProjects(anya.email, listOf(web.id!!, api.id!!, web.id!!), "  ghp_both  ")

        assertThat(upserted.map { it.first }).describedAs("each once").containsExactly(web.id, api.id)
        for ((_, stored) in upserted) {
            assertThat(stored).isNotEqualTo("ghp_both")
            assertThat(encryption.decrypt(stored) { "test" }).isEqualTo("ghp_both")
        }
        assertThat(audited).containsExactly("GitHub token for Web saved", "GitHub token for API saved")
        assertThat(tokens.projects.map { it.projectKey to it.organizationId }).containsExactly(
            "web" to acme.id.toString(),
            "api" to acme.id.toString(),
        )
    }

    /** All of them or none: a project the person does not reach is named, and nothing is written for the others either. */
    @Test
    fun `a project not reached among several is not found, by its id, and nothing is saved`() {
        val elsewhere = UUID.randomUUID()

        assertThatThrownBy { service.setTokenForProjects(anya.email, listOf(web.id!!, elsewhere), "ghp_both") }
            .isInstanceOf(NotFoundException::class.java)
            .hasMessageContaining(elsewhere.toString())
        assertThat(upserted).isEmpty()
        assertThat(audited).isEmpty()
    }

    @Test
    fun `a blank token or no project at all is refused, saying why`() {
        assertThatThrownBy { service.setTokenForProjects(anya.email, listOf(web.id!!), "   ") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("Paste the GitHub token")
        assertThatThrownBy { service.setTokenForProjects(anya.email, emptyList(), "ghp_both") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("at least one project")
        assertThat(upserted).isEmpty()
        verify(projectTokens, never()).deleteByUserIdAndProjectId(anyOfType(UUID::class.java), anyOfType(UUID::class.java))
    }

    private fun <T : BaseEntity> withId(entity: T): T {
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(entity, UUID.randomUUID())
        return entity
    }

    /** The second line behind the request check: whatever path reaches the service, a demo account keeps no GitHub token. */
    @Test
    fun `a demo account sets no GitHub token`() {
        asDemoAccount(anya.email) {
            assertThatThrownBy { service.setProjectToken(anya.email, web.id!!, "ghp_demo") }.isInstanceOf(DemoAccountRefusal::class.java)
            assertThatThrownBy {
                service.setTokenForProjects(anya.email, listOf(web.id!!), "ghp_demo")
            }.isInstanceOf(DemoAccountRefusal::class.java)
        }
        verifyNoInteractions(users, projectTokens)
    }
}
