package com.synder.cruise.sources.collector.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.collector.FakeItems
import com.synder.cruise.sources.collector.FakeJira
import com.synder.cruise.sources.collector.FakeSnapshots
import com.synder.cruise.sources.collector.PortalClones
import com.synder.cruise.sources.collector.SnapshotFolder
import com.synder.cruise.sources.collector.SourceKind
import com.synder.cruise.sources.collector.agents
import com.synder.cruise.sources.collector.deliverySettings
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.execution
import com.synder.cruise.sources.collector.executions
import com.synder.cruise.sources.collector.kinds
import com.synder.cruise.sources.collector.snapshotFile
import com.synder.cruise.sources.collector.task
import com.synder.cruise.sources.collector.tasks
import com.synder.cruise.sources.collector.withId
import java.io.File
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.http.HttpHeaders
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException

/** An agent reads its task's snapshot through the run it holds — and only while it holds it. */
class AgentSourcesServiceTest {
    @TempDir lateinit var base: Path

    private val task = task()
    private val snapshots = FakeSnapshots()
    private val items = FakeItems()
    private val held = execution(task)

    @BeforeEach
    fun signIn() {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("mac-1", "")
    }

    @AfterEach
    fun signOut() {
        SecurityContextHolder.clearContext()
    }

    private fun sources(vararg runs: PhaseExecution = arrayOf(held)) =
        AgentSourcesService(
            executions(*runs),
            tasks(task),
            snapshots.repository,
            items.repository,
            SnapshotFolder(deliverySettings(base)),
            canonicalSourceSettings(),
            agents("mac-1" to "IMPLEMENT,TESTING"),
            kinds(canonicalSourceSettings(), FakeJira(null).client, SnapshotFolder(deliverySettings(base))),
            PortalClones(deliverySettings(base), canonicalSourceSettings()),
        )

    private fun snapshot(
        number: Int,
        status: SnapshotStatus,
    ) = SourceSnapshot(taskId = task.id!!, number = number, trigger = SnapshotTrigger.REFRESH, requestedBy = "kate@acme.example", status = status)
        .withId()
        .also {
            it.finishedAt = Instant.parse("2026-10-15T09:12:44Z")
            snapshots.rows += it
        }

    private fun item(
        snapshot: SourceSnapshot,
        sourceId: String,
        kind: SourceItemKind,
        status: SourceItemStatus = SourceItemStatus.LOADED,
        path: String? = null,
        title: String? = null,
        revision: String? = null,
        problem: String? = null,
        by: String = "collector",
        execution: UUID? = null,
    ) = items.repository.save(
        SourceItem(
            snapshotId = snapshot.id!!,
            sourceId = sourceId,
            kind = kind,
            title = title,
            path = path,
            revision = revision,
            status = status,
            reason = "why",
            problem = problem,
            loadedBy = by,
            executionId = execution,
        ),
    )

    private fun refusal(call: () -> Unit): Int? = (runCatching(call).exceptionOrNull() as? ResponseStatusException)?.statusCode?.value()

    @Test
    fun `the index is the newest finished snapshot, with its files, its gaps, its repositories and the run's budget`() {
        snapshot(1, SnapshotStatus.READY)
        val newest = snapshot(2, SnapshotStatus.PARTIAL)
        snapshot(3, SnapshotStatus.COLLECTING)
        item(newest, "jira:ACME-1", SourceItemKind.JIRA_ISSUE, path = "ticket.md", title = "ACME-1 — Export")
        item(newest, "repository:core", SourceItemKind.REPOSITORY, title = "core @ production", revision = "9f2c1e7")
        item(newest, "jira-attachment:9", SourceItemKind.JIRA_ATTACHMENT, status = SourceItemStatus.NOT_LOADED, problem = "skipped: over 50 MB")
        item(newest, "jira:ACME-2", SourceItemKind.JIRA_LINKED_ISSUE, path = "sources/jira/ACME-2.md", by = "RESEARCH #1", execution = held.id)

        val index = sources().index(held.id!!)

        assertThat(index.task).isEqualTo("ACME-1")
        assertThat(index.snapshot).isEqualTo(2)
        assertThat(index.status).isEqualTo(SnapshotStatus.PARTIAL)
        assertThat(index.items.map { it.id to it.kind }).containsExactly(
            "jira:ACME-1" to "jira-issue",
            "repository:core" to "repository",
            "jira:ACME-2" to "jira-linked-issue",
        )
        assertThat(index.items.last().by).isEqualTo("RESEARCH #1")
        assertThat(index.notLoaded.single().problem).isEqualTo("skipped: over 50 MB")
        assertThat(index.repos).containsExactly(AgentSourceRepo("core", "production", "9f2c1e7", CORE, archive = false))
        assertThat(index.requests).isEqualTo(
            AgentRequestBudget(
                used = 1,
                budget = 20,
                kinds = listOf(SourceKind("jira", "an issue key, like ACME-123"), SourceKind("figma", "a Figma link")),
            ),
        )
    }

    /**
     * A repository the portal keeps a clone of is served as an archive, as it always was — the seed organization's
     * every one; one it keeps none of, the agent clones itself from the address its work order names, at the commit.
     */
    @Test
    fun `each repository says whether the portal serves its archive, and where the agent clones it`() {
        val newest = snapshot(1, SnapshotStatus.READY)
        item(newest, "repository:core", SourceItemKind.REPOSITORY, title = "core @ production", revision = "9f2c1e7")
        item(newest, "repository:accounting-ui", SourceItemKind.REPOSITORY, title = "accounting-ui @ production", revision = "4b1d00c")
        File(base.toFile(), "core/.git").mkdirs()

        val repos = sources().index(held.id!!).repos

        assertThat(repos).containsExactlyInAnyOrder(
            AgentSourceRepo("core", "production", "9f2c1e7", CORE, archive = true),
            AgentSourceRepo("accounting-ui", "production", "4b1d00c", "git@github.com:acme-org/accounting-ui.git", archive = false),
        )
    }

    @Test
    fun `only the agent holding the run reads through it`() {
        snapshot(1, SnapshotStatus.READY)
        val others = execution(task, agent = "mac-2")
        val waiting = execution(task, state = ExecutionState.PENDING, agent = null)
        val done = execution(task, state = ExecutionState.COMPLETED)

        assertThat(refusal { sources().index(UUID.randomUUID()) }).isEqualTo(404)
        assertThat(refusal { sources(others).index(others.id!!) }).isEqualTo(403)
        assertThat(refusal { sources(waiting).index(waiting.id!!) }).isEqualTo(409)
        assertThat(refusal { sources(done).index(done.id!!) }).isEqualTo(409)
    }

    @Test
    fun `a task with no finished snapshot has none to read - the agent works as before`() {
        snapshot(1, SnapshotStatus.COLLECTING)

        val error = runCatching { sources().index(held.id!!) }.exceptionOrNull() as ResponseStatusException

        assertThat(error.statusCode.value()).isEqualTo(404)
        assertThat(error.reason).contains("work as before")
    }

    @Test
    fun `a file is read by the path the index gives, and nothing outside the snapshot`() {
        snapshot(1, SnapshotStatus.READY)
        val folder = SnapshotFolder(deliverySettings(base))
        folder.writeText(folder.fresh("ACME-1", 1), "ticket.md", "# ACME-1")

        val answer = snapshotFile(sources().file(held.id!!, "ticket.md"))

        assertThat(answer.headers.getFirst(HttpHeaders.CONTENT_DISPOSITION)).startsWith("inline")
        assertThat(refusal { sources().file(held.id!!, "../../../../etc/passwd") }).isEqualTo(404)
        assertThat(refusal { sources(execution(task, agent = "mac-2")).file(held.id!!, "ticket.md") }).isEqualTo(404)
    }

    @Test
    fun `a QA agent reads a task in a QA phase it serves, by the task, with no budget to ask`() {
        snapshot(1, SnapshotStatus.READY)
        task.phase = DeliveryPhase.TESTING

        val index = sources().qaIndex(task.id!!)

        assertThat(index.snapshot).isEqualTo(1)
        assertThat(index.requests).isEqualTo(AgentRequestBudget(used = 0, budget = 0))
    }

    @Test
    fun `a QA agent reads nothing outside the QA phases it serves`() {
        snapshot(1, SnapshotStatus.READY)

        task.phase = DeliveryPhase.IMPLEMENT
        assertThat(refusal { sources().qaIndex(task.id!!) }).isEqualTo(409)

        task.phase = DeliveryPhase.PREPARATION
        assertThat(refusal { sources().qaIndex(task.id!!) }).isEqualTo(403)

        assertThat(refusal { sources().qaIndex(UUID.randomUUID()) }).isEqualTo(404)
    }

    private companion object {
        /** The example organization's agents' clone address for core: its git source's `agentCloneUrl`, its GitHub organization. */
        const val CORE = "git@github.com:acme-org/core.git"
    }
}
