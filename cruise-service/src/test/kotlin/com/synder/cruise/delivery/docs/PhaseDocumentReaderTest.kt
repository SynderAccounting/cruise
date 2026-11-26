package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.service.SessionWorkspaceManager
import com.synder.cruise.integration.github.GitHubClient
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/** Where a task's documents are looked for, and in which order: the store, the working copy, the branch. */
class PhaseDocumentReaderTest {
    private val store = mock(PhaseDocumentStore::class.java)
    private val workspaceManager = mock(SessionWorkspaceManager::class.java)
    private val gitHubClient = mock(GitHubClient::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)

    @TempDir lateinit var worktree: File

    private lateinit var reader: PhaseDocumentReader

    @BeforeEach
    fun setUp() {
        reader = PhaseDocumentReader(store, workspaceManager, gitHubClient, settings)
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("Org")
        `when`(workspaceManager.sessionDir("core", "ACME-1-AI-x")).thenReturn(worktree)
    }

    @Test
    fun `the store answers first, the working copy next, and the branch only for what is still missing`() {
        `when`(store.list("ACME-1", "core")).thenReturn(listOf("research.md"))
        `when`(store.read("ACME-1", "core", "research.md")).thenReturn("from store")
        File(worktree, "docs/ACME-1").mkdirs()
        File(worktree, "docs/ACME-1/design.md").writeText("from disk")
        `when`(gitHubClient.findFileContent("Org", "core", "docs/ACME-1/plan.md", "ACME-1-AI-x")).thenReturn("from branch")

        val docs = reader.read("ACME-1", "core", "ACME-1-AI-x", listOf("research.md", "design.md", "plan.md"))

        assertEquals(listOf("research.md", "design.md", "plan.md"), docs.keys.toList())
        assertEquals(mapOf("research.md" to "from store", "design.md" to "from disk", "plan.md" to "from branch"), docs)
        verify(gitHubClient, never()).findFileContent("Org", "core", "docs/ACME-1/research.md", "ACME-1-AI-x")
        verify(gitHubClient, never()).findFileContent("Org", "core", "docs/ACME-1/design.md", "ACME-1-AI-x")
    }

    /**
     * S3 taken off the targets: a document only it holds is still found, but after the branch — a document written since
     * the switch lives on the branch, and the copy from before it must not shadow it.
     */
    @Test
    fun `a store no longer selected is asked last, after the branch`() {
        val retired = mock(PhaseDocumentStore::class.java)
        `when`(store.retired()).thenReturn(retired)
        `when`(store.list("ACME-1", "core")).thenReturn(emptyList())
        `when`(gitHubClient.findFileContent("Org", "core", "docs/ACME-1/plan.md", "ACME-1-AI-x")).thenReturn("plan on the branch")
        `when`(retired.read("ACME-1", "core", "plan.md")).thenReturn("plan from before the switch")
        `when`(retired.read("ACME-1", "core", "research.md")).thenReturn("research only S3 has")

        val docs = reader.read("ACME-1", "core", "ACME-1-AI-x", listOf("research.md", "plan.md"))

        assertEquals(mapOf("research.md" to "research only S3 has", "plan.md" to "plan on the branch"), docs)
    }

    /** Degrades like DeliveryService.documentsFor for the Documents tab: no organization, no branch to read. */
    @Test
    fun `with no GitHub organization set the branch is skipped, and a store no longer selected is still asked`() {
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("")
        val retired = mock(PhaseDocumentStore::class.java)
        `when`(store.retired()).thenReturn(retired)
        `when`(store.list("ACME-1", "core")).thenReturn(emptyList())
        `when`(retired.read("ACME-1", "core", "plan.md")).thenReturn("plan from before the switch")

        val docs = reader.read("ACME-1", "core", "ACME-1-AI-x", listOf("plan.md"))

        assertEquals(mapOf("plan.md" to "plan from before the switch"), docs)
        verify(gitHubClient, never()).findFileContent(anyString(), anyString(), anyString(), anyString())
    }

    @Test
    fun `a branch that cannot be read leaves the document out instead of failing`() {
        `when`(store.list("ACME-1", "core")).thenReturn(emptyList())
        `when`(gitHubClient.findFileContent(anyString(), anyString(), anyString(), anyString())).thenThrow(RuntimeException("boom"))

        assertEquals(emptyMap<String, String>(), reader.read("ACME-1", "core", "ACME-1-AI-x", listOf("plan.md")))
    }

    @Test
    fun `asking for nothing asks nobody`() {
        assertEquals(emptyMap<String, String>(), reader.read("ACME-1", "core", "ACME-1-AI-x", emptyList()))
        verify(store, never()).list(anyString(), anyString())
    }

    /**
     * A session's link in the working copy — to the portal's own environment, to another project's file — is no document:
     * it is never read (the security review's attack), and the reader goes on to the branch as for a document not there.
     */
    @Test
    fun `a document in the working copy that is a link to the portal's environment or another project is never read`() {
        `when`(store.list("ACME-1", "core")).thenReturn(emptyList())
        val docs = File(worktree, "docs/ACME-1").apply { mkdirs() }
        val environ =
            java.nio.file.Path
                .of("/proc/self/environ")
                .takeIf {
                    java.nio.file.Files
                        .exists(it)
                }
        val secret = File(worktree.parentFile, "${worktree.name}-other/secret.md").apply { parentFile.mkdirs() }.apply { writeText("DB_PASSWORD=x") }
        java.nio.file.Files
            .createSymbolicLink(File(docs, "implement.md").toPath(), environ ?: secret.toPath())
        java.nio.file.Files
            .createSymbolicLink(File(docs, "plan.md").toPath(), secret.toPath())
        File(docs, "design.md").writeText("from disk")

        val read = reader.read("ACME-1", "core", "ACME-1-AI-x", listOf("implement.md", "plan.md", "design.md"))

        assertEquals(mapOf("design.md" to "from disk"), read)
        secret.parentFile.deleteRecursively()
    }
}
