package com.synder.cruise.delivery.external

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.dto.AgentDocument
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/**
 * What an agent's document has to become. An analysis document: a copy in the store — the portal's own when no store
 * is selected — and nothing in git, because the branch does not exist until IMPLEMENT's handoff creates it with these
 * documents on it. A document of pushed work: the store, and one commit on GitHub when the branch is a target. After a
 * start-over: the branch's documents put back where the agent's reset took them.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentDocumentWriterTest {
    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var taskGitHubIdentityService: TaskGitHubIdentityService

    @Mock lateinit var documentStore: PhaseDocumentStore

    @Mock lateinit var storageTargets: DocumentStorageTargets

    @Mock lateinit var gitHubClient: GitHubClient

    private lateinit var writer: AgentDocumentWriter

    @BeforeEach
    fun setUp() {
        writer = AgentDocumentWriter(settings, taskGitHubIdentityService, documentStore, storageTargets, gitHubClient)
        // The branch is a target unless a test says otherwise — an unstubbed mock would answer false and
        // quietly turn every commit assertion below into a test of nothing.
        `when`(storageTargets.git()).thenReturn(true)
        `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
        // The identity wrapper is a pass-through here; what it sets is the git author, tested elsewhere.
        `when`(taskGitHubIdentityService.onBehalfOfOwner(anyOfType(DeliveryTask::class.java), anyBlock()))
            .thenAnswer { invocation -> (invocation.arguments[1] as () -> Any).invoke() }
    }

    private fun task(): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-77", phase = DeliveryPhase.RESEARCH)
        val idField = BaseEntity::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(task, UUID.randomUUID())
        task.repoTargets =
            mutableListOf(
                DeliveryRepoTarget(taskId = task.id!!, repo = "backend", branch = "ACME-77-AI-x"),
                DeliveryRepoTarget(taskId = task.id!!, repo = "web", branch = "ACME-77-AI-x"),
            )
        return task
    }

    // ── Analysis documents: kept by the portal, never committed ────────────────

    @Test
    fun `an analysis document is kept in the store and never goes to git, whatever the targets`() {
        val written = writer.write(task(), DeliveryPhase.RESEARCH, listOf(AgentDocument(repo = "backend", content = "# Overview\n")))

        assertThat(written.map { it.toString() }).containsExactly("backend/research.md")
        verify(documentStore).saveOwnCopy("ACME-77", "backend", "research.md", "# Overview\n")
        verify(gitHubClient, never()).putFileContent(anyString(), anyString(), anyString(), anyString(), anyString(), anyString())
    }

    @Test
    fun `one document per repository, each kept under its own repository`() {
        val written =
            writer.write(
                task(),
                DeliveryPhase.PLAN,
                listOf(AgentDocument(repo = "backend", content = "backend plan"), AgentDocument(repo = "web", content = "frontend plan")),
            )

        assertThat(written.map { it.toString() }).containsExactly("backend/plan.md", "web/plan.md")
        verify(documentStore).saveOwnCopy("ACME-77", "backend", "plan.md", "backend plan")
        verify(documentStore).saveOwnCopy("ACME-77", "web", "plan.md", "frontend plan")
    }

    @Test
    fun `a document with no repository goes to the primary one`() {
        writer.write(task(), DeliveryPhase.DESIGN, listOf(AgentDocument(content = "# Solution Overview\n")))

        verify(documentStore).saveOwnCopy("ACME-77", "backend", "design.md", "# Solution Overview\n")
        verify(documentStore, never()).saveOwnCopy(anyString(), eqRepo("web"), anyString(), anyString())
    }

    /** Refused before anything is kept: half a result applied is worse than a rejected one. */
    @Test
    fun `a repository outside the work order is refused and nothing is kept`() {
        assertThatThrownBy {
            writer.write(
                task(),
                DeliveryPhase.RESEARCH,
                listOf(AgentDocument(repo = "backend", content = "ok"), AgentDocument(repo = "accounting", content = "?")),
            )
        }.hasMessageContaining("not a repository of this work order")

        verify(documentStore, never()).saveOwnCopy(anyString(), anyString(), anyString(), anyString())
    }

    @Test
    fun `a filename trying to escape the docs directory falls back to the phase's own`() {
        writer.write(task(), DeliveryPhase.RESEARCH, listOf(AgentDocument(filename = "../../etc/passwd", content = "x")))

        verify(documentStore).saveOwnCopy("ACME-77", "backend", "research.md", "x")
    }

    @Test
    fun `a store that refuses one document keeps the others`() {
        doThrow(RuntimeException("bucket on fire"))
            .`when`(documentStore)
            .saveOwnCopy(anyString(), eqRepo("web"), anyString(), anyString())

        val written =
            writer.write(
                task(),
                DeliveryPhase.PLAN,
                listOf(AgentDocument(repo = "backend", content = "backend plan"), AgentDocument(repo = "web", content = "frontend plan")),
            )

        assertThat(written.map { it.toString() }).containsExactly("backend/plan.md")
    }

    // ── Work already pushed: IMPLEMENT's document and a review round's ──────────
    // The agent's commits are on origin, so the branch's copy goes on as one GitHub commit.

    @Test
    fun `a pushed branch gets its document as one commit on GitHub`() {
        val task = task()

        val written =
            writer.writeOnPushedBranch(
                task,
                DeliveryPhase.IMPLEMENT,
                task.repoTargets,
                listOf(AgentDocument(repo = "backend", content = "# Executive Summary\n")),
            )

        assertThat(written.map { it.toString() }).containsExactly("backend/implement.md")
        verify(gitHubClient).putFileContent(
            "acme-org",
            "backend",
            "docs/ACME-77/implement.md",
            "ACME-77-AI-x",
            "# Executive Summary\n",
            "ACME-77: Implement phase complete",
        )
    }

    @Test
    fun `a review round's document goes to the round's repository and reads as the review summary`() {
        val task = task()
        val ui = task.repoTargets.single { it.repo == "web" }

        val written = writer.writeOnPushedBranch(task, DeliveryPhase.REVIEW, listOf(ui), listOf(AgentDocument(content = "# Review Summary\n")))

        assertThat(written.map { it.toString() }).containsExactly("web/review.md")
        verify(gitHubClient).putFileContent(
            "acme-org",
            "web",
            "docs/ACME-77/review.md",
            "ACME-77-AI-x",
            "# Review Summary\n",
            "ACME-77: Review phase summary",
        )
    }

    @Test
    fun `a round cannot file a document for a repository it was not given`() {
        val task = task()
        val ui = task.repoTargets.single { it.repo == "web" }

        assertThatThrownBy {
            writer.writeOnPushedBranch(task, DeliveryPhase.REVIEW, listOf(ui), listOf(AgentDocument(repo = "backend", content = "x")))
        }.hasMessageContaining("not a repository of this work order")

        verify(gitHubClient, never()).putFileContent(anyString(), anyString(), anyString(), anyString(), anyString(), anyString())
    }

    @Test
    fun `with only a store selected a pushed branch gets no commit`() {
        `when`(documentStore.enabled()).thenReturn(true)
        `when`(storageTargets.git()).thenReturn(false)
        val task = task()

        val written =
            writer.writeOnPushedBranch(task, DeliveryPhase.IMPLEMENT, task.repoTargets, listOf(AgentDocument(content = "# Executive Summary\n")))

        assertThat(written.map { it.toString() }).containsExactly("backend/implement.md")
        verify(documentStore).save("ACME-77", "backend", "implement.md", "# Executive Summary\n")
        verify(gitHubClient, never()).putFileContent(anyString(), anyString(), anyString(), anyString(), anyString(), anyString())
    }

    @Test
    fun `a commit GitHub refuses drops that document and keeps the others`() {
        val task = task()
        doThrow(RuntimeException("403 Resource not accessible by personal access token"))
            .`when`(gitHubClient)
            .putFileContent(anyString(), eqRepo("web"), anyString(), anyString(), anyString(), anyString())

        val written =
            writer.writeOnPushedBranch(
                task,
                DeliveryPhase.IMPLEMENT,
                task.repoTargets,
                listOf(AgentDocument(repo = "backend", content = "backend"), AgentDocument(repo = "web", content = "frontend")),
            )

        assertThat(written.map { it.toString() }).containsExactly("backend/implement.md")
    }

    @Test
    fun `the scope check on its own refuses what a write would refuse`() {
        val task = task()

        assertThatThrownBy {
            writer.requireInScope(task.repoTargets, listOf(AgentDocument(repo = "accounting", content = "?")))
        }.hasMessageContaining("expected one of backend, web")
    }

    // ── After a start-over: the branch's documents put back ────────────────────

    @Test
    fun `after a start-over a document the branch lost is put back and a stale review summary removed`() {
        val task = task()
        val target = task.repoTargets.first()
        `when`(gitHubClient.findFileContent("acme-org", "backend", "docs/ACME-77/plan.md", "ACME-77-AI-x")).thenReturn(null)
        `when`(
            gitHubClient.deleteFileContent(
                "acme-org",
                "backend",
                "docs/ACME-77/review.md",
                "ACME-77-AI-x",
                "ACME-77: drop review.md of the discarded attempt",
            ),
        ).thenReturn(true)

        val touched = writer.ensureOnBranch(task, target, mapOf("plan.md" to "# P"), listOf("review.md"))

        verify(gitHubClient).putFileContent(
            "acme-org",
            "backend",
            "docs/ACME-77/plan.md",
            "ACME-77-AI-x",
            "# P",
            "ACME-77: restore plan.md after a full rework",
        )
        assertThat(touched).containsExactly("plan.md", "-review.md")
    }

    @Test
    fun `a document the branch already has word for word costs no commit`() {
        val task = task()
        `when`(gitHubClient.findFileContent("acme-org", "backend", "docs/ACME-77/plan.md", "ACME-77-AI-x")).thenReturn("# P")

        assertThat(writer.ensureOnBranch(task, task.repoTargets.first(), mapOf("plan.md" to "# P"), emptyList())).isEmpty()
        verify(gitHubClient, never()).putFileContent(anyString(), anyString(), anyString(), anyString(), anyString(), anyString())
    }

    @Test
    fun `with the branch not a storage target nothing is put back`() {
        `when`(storageTargets.git()).thenReturn(false)
        val task = task()

        assertThat(writer.ensureOnBranch(task, task.repoTargets.first(), mapOf("plan.md" to "# P"), listOf("review.md"))).isEmpty()
        verify(gitHubClient, never()).findFileContent(anyString(), anyString(), anyString(), anyString())
    }

    private fun eqRepo(repo: String): String = ArgumentMatchers.eq(repo) ?: repo

    /**
     * `any()` for the lambda parameter. Mockito's matchers answer null, which a Kotlin cast to a
     * non-nullable function type refuses — so register the matcher and hand the call a placeholder.
     */
    private fun anyBlock(): () -> Any {
        ArgumentMatchers.any(Function0::class.java)
        return { Unit }
    }
}
