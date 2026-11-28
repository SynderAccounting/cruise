package com.synder.cruise.shared.crypto

import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.config.DeliveryScheduleManager
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.github.GitHubAccessProbe
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.PersonalTokenHosts
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.domain.UserProjectToken
import com.synder.cruise.security.repository.UserProjectTokenRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.shared.crypto.service.EncryptionService
import com.synder.cruise.shared.crypto.service.StoredSecretUnreadable
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.TestTenancy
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
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.context.annotation.DependsOn
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component

/** Kotlin-safe `any()`: Mockito's returns null, which a non-null Kotlin parameter refuses. */
private fun <T> anyOfType(type: Class<T>): T = ArgumentMatchers.any(type)

/**
 * The two readers of stored secrets — the settings and the users' GitHub tokens per project — through the one cipher: a
 * secret that does not open, or is not in the v2 format, names its place (a setting's key, organization and project; a
 * user and a project) and never its value. And neither is made before the data key's startup check.
 */
class SecretReadersTest {
    private val writer = testEncryption()
    private val wrongKey = EncryptionService(OTHER_TEST_DATA_KEY)

    /** A value not in the v2 format: Base64 with no `v2:` prefix. */
    private val oldFormat = "c3RvcmVkLWJlZm9yZS12Mi13YXMtcmVxdWlyZWQtLS0="

    private val orgId = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val projectId = UUID.fromString("00000000-0000-0000-0000-00000000000b")

    private fun settings(
        encryption: EncryptionService,
        repository: SettingsRepository = mock(SettingsRepository::class.java),
    ): SettingsService =
        SettingsService(
            repository,
            encryption,
            mock(DeliverySettingsResolver::class.java),
            mock(DeliveryScheduleManager::class.java),
            emptyList(),
            emptyList(),
            SettingsLookup(repository) { TestTenancy.SEED },
        )

    private fun tokens(
        users: UserRepository,
        encryption: EncryptionService,
        projectTokens: UserProjectTokenRepository = mock(UserProjectTokenRepository::class.java),
        access: TenantAccessService = mock(TenantAccessService::class.java),
    ) = UserTokenService(
        users,
        encryption,
        mock(GitHubClient::class.java),
        mock(GitHubAccessProbe::class.java),
        projectTokens,
        access,
        mock(AuditLogRepository::class.java),
        mock(PersonalTokenHosts::class.java),
    )

    /** Access that has [user] reach project [projectId] of organization [orgId]. */
    private fun reaching(user: User): TenantAccessService {
        val organization = withId(Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE), orgId)
        val project = withId(Project(orgId = orgId, key = "web", name = "Web", storageKey = "acme-web"), projectId)
        val membership =
            Membership(
                organization,
                withId(OrgMember(orgId = orgId, userId = user.id!!), UUID.randomUUID()),
                listOf(ProjectAccess(project, emptySet())),
            )
        return mock(TenantAccessService::class.java).also {
            `when`(it.standingIn(user.email, projectId)).thenReturn(ProjectStanding(membership, membership.projects.single()))
        }
    }

    private fun row(
        value: String,
        orgId: UUID? = null,
        projectId: UUID? = null,
    ) = SettingsEntry(
        key = "GITHUB_TOKEN",
        value = value,
        category = SettingsCategory.INTEGRATION_TOKEN,
        encrypted = true,
        orgId = orgId,
        projectId = projectId,
    )

    @Test
    fun `a setting and a user's token are written as v2 and read back`() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("boss@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_MANAGER")))
        try {
            val repository = mock(SettingsRepository::class.java)
            val saved = mutableListOf<SettingsEntry>()
            `when`(repository.save(anyOfType(SettingsEntry::class.java))).thenAnswer { (it.arguments[0] as SettingsEntry).also(saved::add) }
            val users = mock(UserRepository::class.java)
            val user = withId(User(email = "kate@acme.example"), UUID.randomUUID())
            `when`(users.findByEmail("kate@acme.example")).thenReturn(user)
            val projectTokens = mock(UserProjectTokenRepository::class.java)
            val stored = mutableListOf<String>()
            `when`(projectTokens.upsert(anyOfType(UUID::class.java), anyOfType(UUID::class.java), anyOfType(String::class.java))).thenAnswer {
                stored += it.arguments[2] as String
                1
            }
            val service = settings(writer, repository)

            service.put(IntegrationKeys.JIRA_TOKEN, SettingLevel.ORG, SettingEntryRequest("jira-api-t0ken"))
            tokens(users, writer, projectTokens, reaching(user)).setProjectToken("kate@acme.example", projectId, "ghp_x")

            assertThat(saved.single().value).startsWith("v2:")
            assertThat(service.decrypted(saved.single())).isEqualTo("jira-api-t0ken")
            assertThat(stored.single()).startsWith("v2:")
            assertThat(writer.decrypt(stored.single()) { "test" }).isEqualTo("ghp_x")
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    @Test
    fun `a setting not in the v2 format names its key, organization and project - an empty one reads empty`() {
        val service = settings(writer)

        val thrown = assertThrows<StoredSecretUnreadable> { service.decrypted(row(oldFormat, orgId, projectId)) }

        assertThat(thrown.message)
            .isEqualTo("Cannot decrypt the setting GITHUB_TOKEN (organization $orgId, project $projectId): it is not in the v2 format")
        assertThat(service.decrypted(row("", orgId))).isEmpty()
    }

    @Test
    fun `a setting that does not open names its key, organization and project - never its value`() {
        val service = settings(wrongKey)
        val stored = writer.encrypt("ghp_s3cr3tT0ken")

        val places =
            listOf(
                row(stored) to "the setting GITHUB_TOKEN (platform)",
                row(stored, orgId) to "the setting GITHUB_TOKEN (organization $orgId)",
                row(stored, orgId, projectId) to "the setting GITHUB_TOKEN (organization $orgId, project $projectId)",
            )
        for ((entry, place) in places) {
            val thrown = assertThrows<StoredSecretUnreadable> { service.decrypted(entry) }

            assertThat(thrown.message).startsWith("Cannot decrypt $place: ").doesNotContain("ghp_s3cr3tT0ken", stored.removePrefix("v2:"))
        }
    }

    @Test
    fun `a user's project token that does not open names the user and the project - never the token`() {
        val userId = UUID.fromString("00000000-0000-0000-0000-0000000000cc")
        val users = mock(UserRepository::class.java)
        val projectTokens = mock(UserProjectTokenRepository::class.java)
        `when`(users.findByEmail("kate@acme.example")).thenReturn(withId(User(email = "kate@acme.example"), userId))
        `when`(projectTokens.findByUserIdAndProjectId(userId, projectId))
            .thenReturn(UserProjectToken(userId, projectId, writer.encrypt("ghp_s3cr3tT0ken")))

        val failure =
            assertThrows<StoredSecretUnreadable> {
                tokens(users, wrongKey, projectTokens).githubTokenFor("kate@acme.example", projectId)
            }

        assertThat(failure.message)
            .startsWith("Cannot decrypt the GitHub token of user $userId for project $projectId: ")
            .doesNotContain("ghp_s3cr3tT0ken")
    }

    @Test
    fun `a user's project token written as v2 reads back, and one not in the v2 format names the user and the project`() {
        val userId = UUID.randomUUID()
        val other = UUID.randomUUID()
        val users = mock(UserRepository::class.java)
        val projectTokens = mock(UserProjectTokenRepository::class.java)
        `when`(users.findByEmail("kate@acme.example")).thenReturn(withId(User(email = "kate@acme.example"), userId))
        `when`(projectTokens.findByUserIdAndProjectId(userId, projectId)).thenReturn(UserProjectToken(userId, projectId, oldFormat))
        `when`(projectTokens.findByUserIdAndProjectId(userId, other)).thenReturn(UserProjectToken(userId, other, writer.encrypt("ghp_x")))
        val tokens = tokens(users, writer, projectTokens)

        assertThat(tokens.githubTokenFor("kate@acme.example", other)).isEqualTo("ghp_x")
        assertThat(assertThrows<StoredSecretUnreadable> { tokens.githubTokenFor("kate@acme.example", projectId) }.message)
            .isEqualTo("Cannot decrypt the GitHub token of user $userId for project $projectId: it is not in the v2 format")
    }

    /**
     * The startup check must be over before any secret is read: every bean that takes the cipher — the readers of secrets,
     * through which every other reader goes — is made after [DataEncryptionStartup], which is made after Liquibase.
     */
    @Test
    fun `every reader of secrets is made after the data key's startup check`() {
        val readers =
            ClassPathScanningCandidateComponentProvider(false)
                .apply { addIncludeFilter(AnnotationTypeFilter(Component::class.java)) }
                .findCandidateComponents("com.synder.cruise")
                .map { Class.forName(it.beanClassName, false, javaClass.classLoader) }
                .filter { type -> type.declaredConstructors.any { EncryptionService::class.java in it.parameterTypes } }
                .filter { it != DataEncryptionStartup::class.java }

        assertThat(readers).containsExactlyInAnyOrder(SettingsService::class.java, UserTokenService::class.java)
        for (reader in readers) {
            assertThat(reader.getAnnotation(DependsOn::class.java)?.value).describedAs(reader.simpleName).contains(DataEncryptionStartup.BEAN)
        }
        assertThat(DataEncryptionStartup::class.java.getAnnotation(DependsOn::class.java).value).containsExactly("liquibase")
    }

    /** [entity] as it is read from the database: with its id. */
    private fun <T : BaseEntity> withId(
        entity: T,
        id: UUID,
    ): T =
        entity.also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, id)
        }
}
