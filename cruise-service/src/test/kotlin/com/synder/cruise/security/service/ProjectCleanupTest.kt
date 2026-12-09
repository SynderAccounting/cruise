package com.synder.cruise.security.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.docs.ProjectDocumentsCleanup
import com.synder.cruise.delivery.docs.S3PhaseDocumentStore
import com.synder.cruise.delivery.docs.S3StorageConfig
import com.synder.cruise.security.dto.ProjectDirectoryOutcome
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse

/**
 * What a deleted project leaves behind: its directory moved aside in the request, then the
 * tombstone and exactly the S3 keys listed deleted on the cleanup thread, and one row in the platform's log; a restart's
 * leftover tombstones deleted at startup.
 */
class ProjectCleanupTest {
    private val audit: AuditLogRepository = mock(AuditLogRepository::class.java)
    private val cleanup = ProjectCleanup(audit, mock(SettingsLookup::class.java))
    private val base: Path = Files.createTempDirectory("project-cleanup")
    private val projects: Path = Files.createDirectories(base.resolve(".projects"))
    private val orgId = UUID.randomUUID()
    private val projectId = UUID.randomUUID()

    @AfterEach
    fun tearDown() {
        cleanup.stop()
        base.toFile().deleteRecursively()
    }

    @Test
    fun `a project's directory is moved aside beside it, a missing one is said to be, and one not its own is left`() {
        val own = Files.createDirectories(projects.resolve("acme-web/core"))
        Files.writeString(own.resolve("README.md"), "clone")

        val moved = cleanup.moveAside(projects.resolve("acme-web"), "acme-web")

        assertThat(moved.outcome).isEqualTo(ProjectDirectoryOutcome.MOVED_ASIDE)
        assertThat(moved.tombstone!!.parent).isEqualTo(projects)
        assertThat(moved.tombstone!!.fileName.toString()).startsWith(".deleted-acme-web-")
        assertThat(moved.tombstone!!.resolve("core/README.md")).hasContent("clone")
        assertThat(projects.resolve("acme-web")).doesNotExist()
        assertThat(
            cleanup.moveAside(projects.resolve("acme-api"), "acme-api"),
        ).isEqualTo(ProjectCleanup.MovedAside(ProjectDirectoryOutcome.MISSING, null))
        assertThat(cleanup.moveAside(null, "acme-api")).isEqualTo(ProjectCleanup.MovedAside(ProjectDirectoryOutcome.FAILED, null))
    }

    /** The listed-keys design: a project made again with the same key, meanwhile, keeps its directory and its documents. */
    @Test
    fun `the cleanup deletes the tombstone and the keys listed, and nothing of a project made again with the same key`() {
        Files.createDirectories(projects.resolve("acme-web/core"))
        val moved = cleanup.moveAside(projects.resolve("acme-web"), "acme-web")
        val again = Files.createDirectories(projects.resolve("acme-web/core"))
        Files.writeString(again.resolve("README.md"), "the new project's clone")
        val s3 = mock(S3Client::class.java)
        `when`(s3.deleteObjects(any(DeleteObjectsRequest::class.java))).thenReturn(DeleteObjectsResponse.builder().build())
        val listed = listOf("cruise/acme-web/ACME-1/web/plan.md", "cruise/acme-web/ACME-2/web/plan.md")

        cleanup.run(job(moved, documents = documents(s3), keys = listed))

        assertThat(moved.tombstone).doesNotExist()
        assertThat(again.resolve("README.md")).hasContent("the new project's clone")
        val deleted = ArgumentCaptor.forClass(DeleteObjectsRequest::class.java)
        verify(s3).deleteObjects(deleted.capture())
        assertThat(
            deleted.value
                .delete()
                .objects()
                .map { it.key() },
        ).containsExactlyElementsOf(listed)
        val row = savedRow()
        assertThat(row.username).isEqualTo("ada@platform.example")
        assertThat(row.action).isEqualTo(ProjectCleanup.CLEANUP_ACTION)
        assertThat(row.module).isEqualTo("platform")
        assertThat(row.orgId).isNull()
        assertThat(row.projectId).isNull()
        assertThat(row.targetEntity to row.targetId).isEqualTo("organization" to orgId.toString())
        assertThat(row.outcome).isEqualTo(AuditOutcome.SUCCESS)
        assertThat(summaryOf(row)).isEqualTo("Cleanup of project Web (web) finished: directory removed; 2 of 2 documents deleted")
    }

    @Test
    fun `a cleanup with nothing to remove says so, one that kept the documents too, and one that could not finish says what is left`() {
        cleanup.run(job(ProjectCleanup.MovedAside(ProjectDirectoryOutcome.MISSING, null)))
        cleanup.run(job(ProjectCleanup.MovedAside(ProjectDirectoryOutcome.MISSING, null), kept = true))
        cleanup.run(job(ProjectCleanup.MovedAside(ProjectDirectoryOutcome.FAILED, null), problem = "The documents in S3 could not be listed"))

        val rows = ArgumentCaptor.forClass(AuditLog::class.java)
        verify(audit, times(3)).save(rows.capture())
        assertThat(rows.allValues.map { it.outcome to summaryOf(it) }).containsExactly(
            AuditOutcome.SUCCESS to "Cleanup of project Web (web) finished: there was no directory; no S3 store",
            AuditOutcome.SUCCESS to "Cleanup of project Web (web) finished: there was no directory; documents in S3 kept",
            AuditOutcome.FAILURE to "Cleanup of project Web (web) finished: directory not removed; documents in S3 not listed",
        )
        assertThat(rows.allValues.joinToString { it.details.orEmpty() }).doesNotContain(base.toString())
    }

    @Test
    fun `the cleanup runs on its own thread, as nobody as the request runs`() {
        val ran = CompletableFuture<Pair<String, Boolean>>()
        `when`(audit.save(any(AuditLog::class.java))).thenAnswer { call ->
            ran.complete(Thread.currentThread().name to TenantContext.isNobody())
            call.getArgument<AuditLog>(0)
        }

        TenantContext.runAsNobody { cleanup.start(job(ProjectCleanup.MovedAside(ProjectDirectoryOutcome.MISSING, null))) }

        assertThat(ran.get(5, TimeUnit.SECONDS)).isEqualTo("project-cleanup" to true)
    }

    @Test
    fun `a restart's leftover tombstones are deleted at startup, and live directories stay`() {
        Files.createDirectories(projects.resolve(".deleted-acme-web-1700000000000/core/.git"))
        Files.writeString(projects.resolve(".deleted-acme-web-1700000000000/core/README.md"), "old")
        Files.createDirectories(projects.resolve("acme-web/core"))
        Files.createDirectories(projects.resolve("acme-api"))

        assertThat(cleanup.sweep(projects)).isEqualTo(1)

        assertThat(projects.resolve(".deleted-acme-web-1700000000000")).doesNotExist()
        assertThat(projects.resolve("acme-web/core")).exists()
        assertThat(projects.resolve("acme-api")).exists()
        assertThat(cleanup.sweep(base.resolve("nowhere"))).isZero()
    }

    private fun job(
        moved: ProjectCleanup.MovedAside,
        documents: ProjectDocumentsCleanup.ProjectDocuments? = null,
        keys: List<String>? = null,
        problem: String? = null,
        kept: Boolean = false,
    ) = ProjectCleanup.Job(
        orgId = orgId,
        projectId = projectId,
        key = "web",
        name = "Web",
        by = "ada@platform.example",
        directory = moved.outcome,
        tombstone = moved.tombstone,
        documents = documents,
        keys = keys,
        documentsProblem = problem,
        documentsKept = kept,
    )

    private fun documents(s3: S3Client) =
        ProjectDocumentsCleanup.ProjectDocuments(
            S3PhaseDocumentStore(s3, S3StorageConfig("a", "s", "us-west-2", "acme-docs", "cruise")) { "acme-web" },
            Tenant(orgId, projectId, "acme-web"),
        )

    private fun savedRow(): AuditLog {
        val row = ArgumentCaptor.forClass(AuditLog::class.java)
        verify(audit).save(row.capture())
        return row.value
    }

    private fun summaryOf(row: AuditLog): String = ObjectMapper().readTree(row.details).path("summary").asText()
}
