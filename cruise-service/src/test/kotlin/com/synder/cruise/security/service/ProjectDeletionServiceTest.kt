package com.synder.cruise.security.service

import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.PhaseDocumentStoreConfig
import com.synder.cruise.delivery.docs.ProjectDocumentsCleanup
import com.synder.cruise.delivery.docs.S3PhaseDocumentStore
import com.synder.cruise.delivery.docs.S3StorageConfig
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.ChatSessionRunner
import com.synder.cruise.security.dto.ProjectDirectoryOutcome
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.nio.file.Path
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.SimpleTransactionStatus
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response
import software.amazon.awssdk.services.s3.model.S3Object

/**
 * Deleting a project, step by step: its document store found as the project before its row — and its own
 * settings rows — are deleted; its keys listed after, and only those handed to the cleanup; the typed key compared exactly;
 * a running chat turn holding the delete as a running task does.
 */
class ProjectDeletionServiceTest {
    private val steps = mutableListOf<String>()
    private val organizations = mock(OrganizationRepository::class.java)
    private val projects = mock(ProjectRepository::class.java)
    private val tasks = mock(DeliveryTaskRepository::class.java)
    private val bugFixes = mock(DeliveryBugFixRepository::class.java)
    private val chats = mock(ChatRepository::class.java)
    private val turns = mock(ChatSessionRunner::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)
    private val transactions = mock(PlatformTransactionManager::class.java)
    private val s3 = mock(S3Client::class.java)
    private val orgId = UUID.randomUUID()
    private val web = withId(Project(orgId = orgId, key = "web", name = "Web", storageKey = "acme-web", archivedAt = Instant.now()))
    private val tenant = Tenant(orgId, web.id, "acme-web")
    private val jobs = mutableListOf<ProjectCleanup.Job>()
    private val located = mutableListOf<Tenant>()

    /** The store the project's own settings name: found once, as the tenant asking. */
    private val documents =
        object : ProjectDocumentsCleanup(mock(PhaseDocumentStoreConfig.CachedS3Store::class.java)) {
            override fun locate(tenant: Tenant): ProjectDocuments {
                steps += "locate"
                located += tenant
                val config = S3StorageConfig("a", "s", "us-west-2", "acme-web-own", "web-docs")
                return ProjectDocuments(S3PhaseDocumentStore(s3, config) { TenantContext.get()!!.storageKey }, tenant)
            }
        }

    private val cleanup =
        object : ProjectCleanup(mock(AuditLogRepository::class.java), mock(SettingsLookup::class.java)) {
            override fun moveAside(
                directory: Path?,
                storageKey: String,
            ) = MovedAside(ProjectDirectoryOutcome.MOVED_ASIDE, directory?.resolveSibling(".deleted-$storageKey-1"))

            override fun start(job: Job) {
                jobs += job
            }
        }

    private val deletion =
        ProjectDeletionService(
            organizations,
            projects,
            tasks,
            bugFixes,
            chats,
            turns,
            settings,
            ProjectLeftovers(settings, documents),
            cleanup,
            transactions,
        )

    init {
        `when`(organizations.findByIdForUpdate(orgId)).thenReturn(Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE))
        `when`(projects.findById(web.id!!)).thenReturn(Optional.of(web))
        `when`(projects.contentsOf(web.id!!)).thenReturn(mock(ProjectRepository.ProjectContents::class.java))
        doAnswer { steps += "delete" }.`when`(projects).delete(web)
        `when`(settings.getString(anyString(), anyString())).thenReturn("/opt/repos/.projects/acme-web")
        `when`(turns.runningChats()).thenReturn(emptySet())
        `when`(transactions.getTransaction(any(TransactionDefinition::class.java))).thenReturn(SimpleTransactionStatus())
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java))).thenAnswer {
            steps += "list"
            ListObjectsV2Response
                .builder()
                .contents(
                    S3Object.builder().key("web-docs/acme-web/ACME-1/web/plan.md").build(),
                    S3Object.builder().key("web-docs/acme-web/ACME-2/web/plan.md").build(),
                ).build()
        }
    }

    @Test
    fun `the store is found as the project before its rows go, and only the keys listed after are handed to the cleanup`() {
        val result = deletion.delete(orgId, web.id!!, "web", "ada@platform.example")

        assertThat(steps).containsExactly("locate", "delete", "list")
        assertThat(located).containsExactly(tenant)
        assertThat(result.projectId to result.key).isEqualTo(web.id.toString() to "web")
        assertThat(result.name).isEqualTo("Web")
        assertThat(result.directory).isEqualTo(ProjectDirectoryOutcome.MOVED_ASIDE)
        assertThat(result.documentsQueued).isEqualTo(2)
        assertThat(result.documentsProblem).isNull()
        assertThat(result.cleanupInBackground).isTrue()
        val job = jobs.single()
        assertThat(job.keys).containsExactly("web-docs/acme-web/ACME-1/web/plan.md", "web-docs/acme-web/ACME-2/web/plan.md")
        assertThat(job.tombstone).isEqualTo(Path.of("/opt/repos/.projects/.deleted-acme-web-1"))
        assertThat(job.by to job.orgId).isEqualTo("ada@platform.example" to orgId)
    }

    @Test
    fun `documents kept are neither listed nor handed to the cleanup, and the preview says the project has some in S3`() {
        assertThat(deletion.preview(orgId, web.id!!).documentsInS3).isTrue()
        steps.clear()

        val result = deletion.delete(orgId, web.id!!, "web", "ada@platform.example", deleteDocuments = false)

        assertThat(steps).containsExactly("locate", "delete")
        assertThat(result.documentsKept).isTrue()
        assertThat(result.documentsQueued).isNull()
        assertThat(result.documentsProblem).isNull()
        val job = jobs.single()
        assertThat(job.documents to job.keys).isEqualTo(null to null)
        assertThat(job.documentsKept).isTrue()
    }

    @Test
    fun `documents that cannot be listed are said to be, with no bucket named, and the delete stands`() {
        `when`(s3.listObjectsV2(any(ListObjectsV2Request::class.java))).thenThrow(RuntimeException("Access Denied on acme-web-own"))

        val result = deletion.delete(orgId, web.id!!, "web", "ada@platform.example")

        assertThat(result.documentsQueued).isNull()
        assertThat(result.documentsProblem).isEqualTo("The documents in S3 could not be listed: see the server's log")
        assertThat(jobs.single().keys).isNull()
        verify(projects).delete(web)
    }

    @Test
    fun `the typed key is compared exactly, and a refusal reads no connection`() {
        for (typed in listOf(" web", "web ", "WEB", null)) {
            assertThatThrownBy { deletion.delete(orgId, web.id!!, typed, "ada@platform.example") }
                .describedAs("'%s'", typed)
                .isInstanceOfSatisfying(AdminRefusal::class.java) { assertThat(it.code).isEqualTo(AdminRefusal.CONFIRMATION_MISMATCH) }
        }
        assertThat(steps).isEmpty()
        verify(projects, never()).delete(web)
    }

    @Test
    fun `a chat turn running in the project holds the delete, as a running task does`() {
        val chat = UUID.randomUUID()
        `when`(turns.runningChats()).thenReturn(setOf(chat))
        `when`(chats.countInProject(web.id!!, setOf(chat))).thenReturn(1L)

        assertThatThrownBy { deletion.delete(orgId, web.id!!, "web", "ada@platform.example") }
            .isInstanceOfSatisfying(AdminRefusal::class.java) {
                assertThat(it.code).isEqualTo(AdminRefusal.SESSIONS_RUNNING)
                assertThat(it.message).isEqualTo("Stop the running session of Web first")
            }
        assertThat(deletion.preview(orgId, web.id!!).blockers.map { it.code }).containsExactly(AdminRefusal.SESSIONS_RUNNING)
        verify(projects, never()).delete(web)
    }

    private fun withId(project: Project): Project {
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(project, UUID.randomUUID())
        return project
    }
}
