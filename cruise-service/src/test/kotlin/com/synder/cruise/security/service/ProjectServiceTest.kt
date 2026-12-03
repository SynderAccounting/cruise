package com.synder.cruise.security.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.sql.SQLException
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hibernate.exception.ConstraintViolationException
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.SimpleTransactionStatus

/**
 * What the database cannot be made to do on cue. Archiving the seed project as any other; a constraint broken by a project
 * made at the same moment, and a directory step that fails once the project is committed. The other guards and the rest of
 * the service run against the database ([ProjectServiceIntegrationTest]).
 */
class ProjectServiceTest {
    private val projects = mock(ProjectRepository::class.java)
    private val organizations = mock(OrganizationRepository::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val transactions = mock(PlatformTransactionManager::class.java)
    private val main = withId(Project(orgId = SeedTenancy.ORG_ID, key = "main", name = "Main", storageKey = "seed-main"), SeedTenancy.PROJECT_ID)
    private val other = withId(Project(orgId = SeedTenancy.ORG_ID, key = "qa", name = "QA", storageKey = "seed-qa"), UUID.randomUUID())

    init {
        val seed = Organization(slug = "seed", name = "Seed", status = OrganizationStatus.ACTIVE)
        `when`(organizations.findByIdForUpdate(SeedTenancy.ORG_ID)).thenReturn(seed)
        `when`(organizations.findById(SeedTenancy.ORG_ID)).thenReturn(Optional.of(seed))
        `when`(projects.findById(SeedTenancy.PROJECT_ID)).thenReturn(Optional.of(main))
        `when`(projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(SeedTenancy.ORG_ID)).thenReturn(listOf(main, other))
        doAnswer { it.arguments[0] }.`when`(projects).save(any(Project::class.java))
        `when`(transactions.getTransaction(any(TransactionDefinition::class.java))).thenReturn(SimpleTransactionStatus())
    }

    @Test
    fun `the seed project is archived as any other project`() {
        val archived = service().archive(SeedTenancy.ORG_ID, SeedTenancy.PROJECT_ID, by = null)

        assertThat(archived.archivedAt).isNotNull()
    }

    @Test
    fun `a key a project made at the same moment took is refused as taken, a directory name it took asks to try again`() {
        doThrow(violation("uq_projects_org_key")).`when`(projects).saveAndFlush(any(Project::class.java))

        assertThatThrownBy { service().create(SeedTenancy.ORG_ID, "Docs", "docs", createdBy = null) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("Another project of this organization has the key 'docs'")

        doThrow(violation("uq_projects_storage_key")).`when`(projects).saveAndFlush(any(Project::class.java))

        assertThatThrownBy { service().create(SeedTenancy.ORG_ID, "Docs", "docs", createdBy = null) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("Another project was being created at the same moment: try again")
    }

    @Test
    fun `any other broken constraint is let through as it is`() {
        for (broken in listOf(violation("projects_created_by_fkey"), DataIntegrityViolationException("no constraint named"))) {
            doThrow(broken).`when`(projects).saveAndFlush(any(Project::class.java))

            assertThatThrownBy { service().create(SeedTenancy.ORG_ID, "Docs", "docs", createdBy = UUID.randomUUID()) }
                .isSameAs(broken)
        }
    }

    @Test
    fun `a directory step that fails once the project is committed is said, never thrown`() {
        doAnswer { it.arguments[0] }.`when`(projects).saveAndFlush(any(Project::class.java))
        `when`(settings.getString(anyString(), anyString())).thenThrow(IllegalStateException("the settings are unreadable"))

        val created = service().create(SeedTenancy.ORG_ID, "Docs", "docs", createdBy = null)

        assertThat(created.project.storageKey).isEqualTo("seed-docs")
        assertThat(created.directoryProblem).isEqualTo("Directory not created: .projects/seed-docs")
    }

    private fun service() =
        ProjectService(
            projects,
            organizations,
            mock(SettingsRepository::class.java),
            settings,
            mock(DeliveryTaskRepository::class.java),
            mock(DeliveryBugFixRepository::class.java),
            transactions,
        )

    /** What the repository throws when [constraint] is broken at a flush: Spring's translation of Hibernate's exception. */
    private fun violation(constraint: String) =
        DataIntegrityViolationException(
            "could not execute statement",
            ConstraintViolationException(
                "could not execute statement",
                SQLException("ERROR: duplicate key value violates unique constraint \"$constraint\"", "23505"),
                constraint,
            ),
        )

    private fun withId(
        project: Project,
        id: UUID,
    ): Project {
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(project, id)
        return project
    }
}
