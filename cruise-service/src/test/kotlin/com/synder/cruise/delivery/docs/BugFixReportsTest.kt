package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.service.SessionWorkspaceManager
import com.synder.cruise.integration.github.GitHubClient
import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

/**
 * A bug fix's report goes where Settings → Files keeps documents: from the fix's working copy (or its branch) into every
 * selected store, under the task, in a folder below the repository's own documents.
 */
class BugFixReportsTest {
    @TempDir lateinit var tmp: File

    private val targets = mock(DocumentStorageTargets::class.java)
    private val workspaceManager = mock(SessionWorkspaceManager::class.java)
    private val gitHubClient = mock(GitHubClient::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)

    private lateinit var disk: LocalPhaseDocumentStore

    @BeforeEach
    fun setUp() {
        disk = LocalPhaseDocumentStore { File(tmp, ".phase-docs") }
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("Org")
    }

    private fun reports(store: PhaseDocumentStore = disk) = BugFixReports(targets, store, workspaceManager, gitHubClient, settings)

    /** [repo]'s working copy of the fix, with [report] where the session writes it — none when null. */
    private fun workingCopy(
        repo: String,
        report: String?,
    ): File {
        val dir = File(tmp, ".worktrees/ACME-2-AI-fix/$repo").apply { mkdirs() }
        `when`(workspaceManager.sessionDirOrNull(repo, "ACME-2-AI-fix")).thenReturn(dir)
        if (report != null) File(dir, "docs/ACME-2").apply { mkdirs() }.resolve("fix-report.md").writeText(report)
        return dir
    }

    @Test
    fun `the report is committed exactly when the branch is a storage target`() {
        `when`(targets.git()).thenReturn(true, false)

        assertThat(reports().committedToBranch()).isTrue()
        assertThat(reports().committedToBranch()).isFalse()
    }

    @Test
    fun `a report that is not committed has its directory excluded in every repository`() {
        reports().prepare("ACME-2", listOf("backend", "accounting"), committed = false)

        verify(workspaceManager).excludeDocuments("backend", "ACME-2", true)
        verify(workspaceManager).excludeDocuments("accounting", "ACME-2", true)
    }

    @Test
    fun `a committed report has an exclusion left from before lifted`() {
        reports().prepare("ACME-2", listOf("backend"), committed = true)

        verify(workspaceManager).excludeDocuments("backend", "ACME-2", false)
    }

    @Test
    fun `a clone that cannot be told is passed over, not fatal`() {
        doThrow(RuntimeException("read-only")).`when`(workspaceManager).excludeDocuments("backend", "ACME-2", true)

        reports().prepare("ACME-2", listOf("backend", "accounting"), committed = false)

        verify(workspaceManager).excludeDocuments("accounting", "ACME-2", true)
    }

    @Test
    fun `the working copy's report is filed under the task, below its repository`() {
        workingCopy("backend", "# Fix report — ACME-2")

        val filed = reports().file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend"))

        assertThat(filed.report).isEqualTo("# Fix report — ACME-2")
        assertThat(filed.problems).isEmpty()
        assertThat(File(tmp, ".phase-docs/ACME-1/backend/ACME-2/fix-report.md")).hasContent("# Fix report — ACME-2")
        verifyNoInteractions(gitHubClient)
    }

    @Test
    fun `a working copy without the report falls back to the fix branch on GitHub`() {
        workingCopy("backend", null)
        `when`(gitHubClient.findFileContent("Org", "backend", "docs/ACME-2/fix-report.md", "ACME-2-AI-fix")).thenReturn("# from the branch")

        val filed = reports().file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend"))

        assertThat(filed.report).isEqualTo("# from the branch")
        assertThat(disk.read("ACME-1", "backend", "ACME-2/fix-report.md")).isEqualTo("# from the branch")
    }

    @Test
    fun `a blank report in the working copy is no report, and the branch is asked`() {
        workingCopy("backend", "  \n")
        `when`(gitHubClient.findFileContent("Org", "backend", "docs/ACME-2/fix-report.md", "ACME-2-AI-fix")).thenReturn("# from the branch")

        val filed = reports().file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend"))

        assertThat(filed.report).isEqualTo("# from the branch")
    }

    /** With the worktree gone there is no working copy of the fix — the clone holds the base branch's files, not this fix's. */
    @Test
    fun `a fix whose worktree is gone is read from its branch, never from the clone`() {
        `when`(gitHubClient.findFileContent("Org", "backend", "docs/ACME-2/fix-report.md", "ACME-2-AI-fix")).thenReturn("# from the branch")

        val filed = reports().file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend"))

        assertThat(filed.report).isEqualTo("# from the branch")
        verify(workspaceManager, never()).sessionDir(anyString(), anyString())
    }

    @Test
    fun `a working copy that cannot be looked at is no report, not an error`() {
        `when`(workspaceManager.sessionDirOrNull("backend", "ACME-2-AI-fix")).thenThrow(RuntimeException("settings unreadable"))

        val filed = reports().file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend"))

        assertThat(filed.report).isNull()
        assertThat(filed.problems).isEmpty()
    }

    @Test
    fun `a store that cannot even say whether it is on is a problem to report`() {
        val store = mock(PhaseDocumentStore::class.java)
        `when`(store.enabled()).thenThrow(IllegalStateException("settings unreadable"))
        workingCopy("backend", "# report")

        val filed = reports(store).file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend"))

        assertThat(filed.report).isEqualTo("# report")
        assertThat(filed.problems).containsExactly("backend: settings unreadable")
    }

    @Test
    fun `a GitHub that cannot answer reads as no report`() {
        workingCopy("backend", null)
        `when`(gitHubClient.findFileContent(anyString(), anyString(), anyString(), anyString())).thenThrow(RuntimeException("502"))

        val filed = reports().file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend"))

        assertThat(filed.report).isNull()
        assertThat(filed.problems).isEmpty()
    }

    @Test
    fun `with no content store selected the report is read for the card and stored nowhere`() {
        val store = mock(PhaseDocumentStore::class.java)
        `when`(store.enabled()).thenReturn(false)
        workingCopy("backend", "# report")

        val filed = reports(store).file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend"))

        assertThat(filed.report).isEqualTo("# report")
        verify(store, never()).save(anyString(), anyString(), anyString(), anyString())
    }

    @Test
    fun `a fix whose task is gone has its report read but not filed`() {
        workingCopy("backend", "# report")

        val filed = reports().file(null, "ACME-2", "ACME-2-AI-fix", listOf("backend"))

        assertThat(filed.report).isEqualTo("# report")
        assertThat(File(tmp, ".phase-docs")).doesNotExist()
    }

    @Test
    fun `a store that refuses is a problem to report, and the card still gets the report`() {
        val store = mock(PhaseDocumentStore::class.java)
        `when`(store.enabled()).thenReturn(true)
        doThrow(IllegalStateException("S3 refused")).`when`(store).save("ACME-1", "backend", "ACME-2/fix-report.md", "# report")
        workingCopy("backend", "# report")

        val filed = reports(store).file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend"))

        assertThat(filed.report).isEqualTo("# report")
        assertThat(filed.problems).containsExactly("backend: S3 refused")
    }

    @Test
    fun `every repository's report is filed, and the first one is the card's`() {
        workingCopy("backend", "# backend report")
        workingCopy("accounting", "# accounting report")

        val filed = reports().file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend", "accounting"))

        assertThat(filed.report).isEqualTo("# backend report")
        assertThat(disk.read("ACME-1", "backend", "ACME-2/fix-report.md")).isEqualTo("# backend report")
        assertThat(disk.read("ACME-1", "accounting", "ACME-2/fix-report.md")).isEqualTo("# accounting report")
    }
}
