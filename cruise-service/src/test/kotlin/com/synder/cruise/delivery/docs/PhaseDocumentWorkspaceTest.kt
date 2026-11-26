package com.synder.cruise.delivery.docs

import com.synder.cruise.delivery.service.GitExecutor
import com.synder.cruise.delivery.service.GitResult
import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

/** Kotlin-safe helper — bypasses null-return problem of ArgumentMatchers.any() in Kotlin. */
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

class PhaseDocumentWorkspaceTest {
    private val store: PhaseDocumentStore = mock(PhaseDocumentStore::class.java)
    private val gitExecutor: GitExecutor = mock(GitExecutor::class.java)
    private val workspace = PhaseDocumentWorkspace(store, gitExecutor)

    @TempDir lateinit var dir: File

    @Test
    fun `harvest stores the phase documents it finds and ignores anything else`() {
        `when`(store.enabled()).thenReturn(true)
        File(dir, "plan.md").writeText("the plan")
        File(dir, "qa-results.md").writeText("the run")
        File(dir, "scratch.md").writeText("not a phase document")
        File(dir, "notes.txt").writeText("not markdown")

        val stored = workspace.harvest("CRUISE-1", "backend", dir)

        assertThat(stored).isEqualTo(2)
        verify(store).save("CRUISE-1", "backend", "plan.md", "the plan")
        verify(store).save("CRUISE-1", "backend", "qa-results.md", "the run")
        verify(store, never()).save("CRUISE-1", "backend", "scratch.md", "not a phase document")
    }

    @Test
    fun `harvest does nothing when the store is off`() {
        `when`(store.enabled()).thenReturn(false)
        File(dir, "plan.md").writeText("the plan")

        assertThat(workspace.harvest("CRUISE-1", "backend", dir)).isEqualTo(0)
        verify(store, never()).save(anyString(), anyString(), anyString(), anyString())
    }

    @Test
    fun `stage writes every stored document into the directory`() {
        `when`(store.enabled()).thenReturn(true)
        `when`(store.list("CRUISE-1", "backend")).thenReturn(listOf("plan.md", "design.md"))
        `when`(store.read("CRUISE-1", "backend", "plan.md")).thenReturn("the plan")
        `when`(store.read("CRUISE-1", "backend", "design.md")).thenReturn("the design")
        `when`(gitExecutor.run(anyOfType(File::class.java), anyList())).thenReturn(GitResult(false, 1, "not tracked"))

        val staged = workspace.stage("CRUISE-1", "backend", dir)

        assertThat(staged).isEqualTo(2)
        assertThat(File(dir, "plan.md").readText()).isEqualTo("the plan")
        assertThat(File(dir, "design.md").readText()).isEqualTo("the design")
    }

    /** S3 taken off the targets: the agent still gets the documents only S3 holds — unless it has a copy of its own. */
    @Test
    fun `stage takes from the retired store what nothing newer has`() {
        val retired = mock(PhaseDocumentStore::class.java)
        `when`(store.retired()).thenReturn(retired)
        `when`(store.list("CRUISE-1", "backend")).thenReturn(listOf("research.md"))
        `when`(store.read("CRUISE-1", "backend", "research.md")).thenReturn("the research")
        `when`(retired.list("CRUISE-1", "backend")).thenReturn(listOf("research.md", "design.md", "plan.md"))
        `when`(retired.read("CRUISE-1", "backend", "research.md")).thenReturn("the research from before the switch")
        `when`(retired.read("CRUISE-1", "backend", "design.md")).thenReturn("the design only S3 has")
        `when`(retired.read("CRUISE-1", "backend", "plan.md")).thenReturn("the plan from before the switch")
        `when`(gitExecutor.run(anyOfType(File::class.java), anyList())).thenReturn(GitResult(false, 1, "not tracked"))
        File(dir, "plan.md").writeText("the plan the last session wrote")

        val staged = workspace.stage("CRUISE-1", "backend", dir)

        assertThat(staged).isEqualTo(2)
        assertThat(File(dir, "research.md").readText()).isEqualTo("the research")
        assertThat(File(dir, "design.md").readText()).isEqualTo("the design only S3 has")
        assertThat(File(dir, "plan.md").readText()).isEqualTo("the plan the last session wrote")
    }

    @Test
    fun `stage leaves a document the branch already tracks alone`() {
        `when`(store.enabled()).thenReturn(true)
        `when`(store.list("CRUISE-1", "backend")).thenReturn(listOf("plan.md"))
        `when`(store.read("CRUISE-1", "backend", "plan.md")).thenReturn("the stored plan")
        // git ls-files --error-unmatch succeeds: the file is tracked on this branch (a legacy task).
        `when`(gitExecutor.run(anyOfType(File::class.java), anyList())).thenReturn(GitResult(true, 0, "plan.md"))
        File(dir, "plan.md").writeText("the branch's plan")

        val staged = workspace.stage("CRUISE-1", "backend", dir)

        assertThat(staged).isEqualTo(0)
        assertThat(File(dir, "plan.md").readText()).isEqualTo("the branch's plan")
    }

    /** A session's link among the documents is neither harvested nor written through: a staged copy replaces the link. */
    @Test
    fun `harvest takes no linked document, and stage replaces a link rather than writing through it`() {
        `when`(store.enabled()).thenReturn(true)
        val docs = File(dir, "wc/docs/CRUISE-1").apply { mkdirs() }
        val secret = File(dir, "other-project/secret.txt").apply { parentFile.mkdirs() }.apply { writeText("another project's") }
        java.nio.file.Files
            .createSymbolicLink(File(docs, "plan.md").toPath(), secret.toPath())
        File(docs, "design.md").writeText("the design")

        assertThat(workspace.harvest("CRUISE-1", "backend", docs)).isEqualTo(1)
        verify(store).save("CRUISE-1", "backend", "design.md", "the design")
        verify(store, never()).save("CRUISE-1", "backend", "plan.md", "another project's")

        `when`(store.list("CRUISE-1", "backend")).thenReturn(listOf("plan.md"))
        `when`(store.read("CRUISE-1", "backend", "plan.md")).thenReturn("the stored plan")
        `when`(gitExecutor.run(anyOfType(File::class.java), anyList())).thenReturn(GitResult(false, 1, "not tracked"))

        workspace.stage("CRUISE-1", "backend", docs)

        assertThat(
            java.nio.file.Files
                .isSymbolicLink(File(docs, "plan.md").toPath()),
        ).isFalse()
        assertThat(File(docs, "plan.md")).hasContent("the stored plan")
        assertThat(secret).hasContent("another project's")
    }
}
