package com.synder.cruise.skills.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.service.GitExecutor
import com.synder.cruise.skills.domain.CollectionAccess
import com.synder.cruise.skills.domain.SkillMark
import com.synder.cruise.skills.repository.SkillCollectionProjectRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.sql.SQLException
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hibernate.exception.ConstraintViolationException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.PlatformTransactionManager

/**
 * An install whose rows the database turns away says why it was refused: the name taken only when the organization's
 * names of its collections are what was broken; anything else is an install that failed, its cause in the server's log.
 */
class SkillInstallServiceTest {
    @TempDir lateinit var tmp: File

    private val orgId = UUID.randomUUID()

    @Test
    fun `only the organization's unique names make a refused install a name taken`() {
        assertThatThrownBy { installWith(violated = "uq_skill_collections_org_name") }
            .isInstanceOfSatisfying(SkillRefusal::class.java) { assertThat(it.code).isEqualTo(SkillRefusal.NAME_TAKEN) }
        assertThatThrownBy { installWith(violated = "skill_collection_projects_project_id_fkey") }
            .isInstanceOfSatisfying(SkillRefusal::class.java) {
                assertThat(it.code).isEqualTo(SkillRefusal.INSTALL_FAILED)
                assertThat(it.message).isEqualTo("Nothing was installed. ${CollectionRows.NOT_SAVED}")
            }
        assertThatThrownBy { installWith(violated = null) }
            .isInstanceOfSatisfying(SkillRefusal::class.java) { assertThat(it.code).isEqualTo(SkillRefusal.INSTALL_FAILED) }
    }

    /** An archive installed while writing its rows breaks [violated] — a constraint, or none named. */
    private fun installWith(violated: String?) {
        val settings = mock(DeliverySettingsResolver::class.java).also { `when`(it.reposBase(anyString())).thenReturn(tmp.absolutePath) }
        val repositories = RepositoryGit(GitExecutor())
        val service =
            SkillInstallService(
                mock(SkillCollectionRepository::class.java),
                SkillDirectories(settings),
                SkillFetcher(repositories, PluginFetcher(repositories)),
                mock(SkillLibraryView::class.java),
                SkillLibraryLock(mock(RevisionJanitor::class.java)),
                mock(SkillRoom::class.java),
                BrokenRows(violated),
                CollectionAccessCheck(mock(ProjectRepository::class.java)),
                mock(ClaudeReadiness::class.java),
            )
        val zip = ZipFixture().file("notes/SKILL.md", "---\nname: notes\ndescription: Notes.\n---\n").bytes()
        val upload = UploadedArchive("skills.zip", zip.size.toLong()) { zip.inputStream() }
        service.install(orgId, ArchiveSource.of(upload), name = null, CollectionAccess.ALL_PROJECTS, by = null)
    }

    /** Rows the database turns away, breaking [violated]. */
    private class BrokenRows(
        private val violated: String?,
    ) : CollectionRows(
            mock(SkillCollectionRepository::class.java),
            mock(SkillRepository::class.java),
            mock(SkillCollectionProjectRepository::class.java),
            mock(PlatformTransactionManager::class.java),
        ) {
        override fun insert(
            orgId: UUID,
            id: UUID,
            name: String,
            source: SkillSource,
            forProjects: CollectionAccess,
            by: String?,
            fetched: FetchedCollection,
            marks: Map<String, SkillMark>,
        ): Unit = throw DataIntegrityViolationException("broken", ConstraintViolationException("broken", SQLException("broken"), violated))
    }
}
