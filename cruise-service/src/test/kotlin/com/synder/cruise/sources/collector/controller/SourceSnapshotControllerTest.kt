package com.synder.cruise.sources.collector.controller

import com.synder.cruise.delivery.service.TaskActionGuard
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.collector.FakeItems
import com.synder.cruise.sources.collector.FakeJira
import com.synder.cruise.sources.collector.FakeSnapshots
import com.synder.cruise.sources.collector.HeldRunner
import com.synder.cruise.sources.collector.PortalClones
import com.synder.cruise.sources.collector.SnapshotCollection
import com.synder.cruise.sources.collector.SnapshotFolder
import com.synder.cruise.sources.collector.agents
import com.synder.cruise.sources.collector.deliverySettings
import com.synder.cruise.sources.collector.domain.SnapshotReadingChoice
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceItem
import com.synder.cruise.sources.collector.domain.SourceItemKind
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.dto.CollectorState
import com.synder.cruise.sources.collector.dto.PhaseReadingChoiceBody
import com.synder.cruise.sources.collector.dto.PhaseReadingView
import com.synder.cruise.sources.collector.executions
import com.synder.cruise.sources.collector.kinds
import com.synder.cruise.sources.collector.noTransactions
import com.synder.cruise.sources.collector.repository.SnapshotReadingChoiceRepository
import com.synder.cruise.sources.collector.service.AgentSourcesService
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import com.synder.cruise.sources.collector.service.SourceCollectorService
import com.synder.cruise.sources.collector.service.SourceRequestBody
import com.synder.cruise.sources.collector.service.SourceRequestsService
import com.synder.cruise.sources.collector.service.SourceSnapshotReaderService
import com.synder.cruise.sources.collector.task
import com.synder.cruise.sources.collector.tasks
import com.synder.cruise.sources.collector.withId
import com.synder.cruise.sources.sourceSettingsOf
import java.nio.file.Path
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException

/** The Sources tab's API over the collector's fakes: what a person sees, what they may open, and what Refresh answers. */
class SourceSnapshotControllerTest {
    @TempDir lateinit var base: Path

    private val snapshots = FakeSnapshots()
    private val items = FakeItems()
    private val runner = HeldRunner()
    private val task = task()

    @AfterEach
    fun signOut() {
        SecurityContextHolder.clearContext()
    }

    /** The tasks switched on for the per-task mode. */
    private val chosen = mutableSetOf<UUID>()
    private val choices: SnapshotReadingChoiceRepository =
        Mockito.mock(SnapshotReadingChoiceRepository::class.java) { call ->
            when (call.method.name) {
                "existsById" -> call.arguments[0] in chosen
                "save" -> (call.arguments[0] as SnapshotReadingChoice).also { chosen += it.taskId }
                "deleteById" -> chosen.remove(call.arguments[0]).let { null }
                else -> null
            }
        }

    private fun controller(
        enabled: Boolean = true,
        phases: String = ExampleSources.values.getValue(SourceSettingKeys.PHASES),
    ): SourceSnapshotController {
        val collectorSetting =
            ExampleSources.values.getValue(SourceSettingKeys.COLLECTOR).replace("\"enabled\":false", "\"enabled\":$enabled")
        val sources =
            sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.COLLECTOR to collectorSetting) + (SourceSettingKeys.PHASES to phases))
        val folder = SnapshotFolder(deliverySettings(base))
        val collector =
            SourceCollectorService(
                snapshots.repository,
                tasks(task),
                sources,
                Mockito.mock(SnapshotCollection::class.java),
                folder,
                FakeJira(issue = null).client,
                runner,
                noTransactions(),
            )
        val kinds = kinds(sources, FakeJira(issue = null).client, folder)
        val agentSources =
            AgentSourcesService(
                executions(),
                tasks(task),
                snapshots.repository,
                items.repository,
                folder,
                sources,
                agents(),
                kinds,
                PortalClones(deliverySettings(base), sources),
            )
        return SourceSnapshotController(
            tasks(task),
            SourceSnapshotReaderService(snapshots.repository, items.repository, folder, sources),
            collector,
            SourceRequestsService(agentSources, items.repository, folder, kinds, runner),
            kinds,
            Mockito.mock(TaskActionGuard::class.java),
            SnapshotReadingService(sources, choices, snapshots.repository, collector, folder, noTransactions()),
        )
    }

    private fun snapshot(
        number: Int,
        status: SnapshotStatus,
    ) = SourceSnapshot(taskId = task.id!!, number = number, trigger = SnapshotTrigger.REFRESH, requestedBy = "kate@acme.example", status = status)
        .withId()
        .also { snapshots.rows += it }

    /** The status [error] was refused with, as its number: Spring 7 names 422 UNPROCESSABLE_CONTENT, older code ENTITY. */
    private fun status(error: () -> Unit): Int? = (runCatching(error).exceptionOrNull() as? ResponseStatusException)?.statusCode?.value()

    @Test
    fun `the tab gets the collector's state, the snapshots newest first, and the newest one's items`() {
        snapshot(1, SnapshotStatus.READY)
        val newest = snapshot(2, SnapshotStatus.PARTIAL)
        items.repository.save(
            SourceItem(
                snapshotId = newest.id!!,
                sourceId = "jira-attachment:9",
                kind = SourceItemKind.JIRA_ATTACHMENT,
                title = "dump.zip",
                status = SourceItemStatus.NOT_LOADED,
                reason = "attached to the issue",
                problem = "skipped: over 50 MB",
                loadedBy = "collector",
            ),
        )

        val response = controller().sources(task.id!!)

        assertThat(response.collector).isEqualTo(CollectorState(enabled = true, collectOnPhaseStart = false, problem = null))
        assertThat(response.snapshots.map { it.number }).containsExactly(2, 1)
        assertThat(response.current?.snapshot?.number).isEqualTo(2)
        val items = response.current?.items.orEmpty()
        assertThat(items.single().problem).isEqualTo("skipped: over 50 MB")
    }

    @Test
    fun `the tab says whether the task's phases read its snapshot — off until Settings says otherwise`() {
        assertThat(controller().sources(task.id!!).reading).isEqualTo(PhaseReadingView("off", chosen = false, reads = false, waitSeconds = 300))
        assertThat(controller(phases = """{"read":"all","waitSeconds":60}""").sources(task.id!!).reading)
            .isEqualTo(PhaseReadingView("all", chosen = false, reads = true, waitSeconds = 60))
    }

    @Test
    fun `in per-task a task is switched on and off by whoever presses it, and only then`() {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("kate@acme.example", "x")
        val perTask = controller(phases = """{"read":"per-task","waitSeconds":300}""")

        assertThat(perTask.choose(task.id!!, PhaseReadingChoiceBody(on = true)))
            .isEqualTo(PhaseReadingView("per-task", chosen = true, reads = true, waitSeconds = 300))
        assertThat(perTask.sources(task.id!!).reading!!.reads).isTrue()
        assertThat(perTask.choose(task.id!!, PhaseReadingChoiceBody(on = false)).reads).isFalse()
        assertThat(chosen).isEmpty()
        assertThat(status { controller().choose(task.id!!, PhaseReadingChoiceBody(on = true)) }).isEqualTo(HttpStatus.CONFLICT.value())
        assertThat(chosen).describedAs("nothing chosen while the setting alone decides").isEmpty()
    }

    @Test
    fun `a task with no snapshot has none to show`() {
        assertThat(controller().sources(task.id!!).current).isNull()
        assertThat(status { controller().sources(UUID.randomUUID()) }).isEqualTo(HttpStatus.NOT_FOUND.value())
        assertThat(status { controller().snapshot(task.id!!, 4) }).isEqualTo(HttpStatus.NOT_FOUND.value())
    }

    @Test
    fun `a file of the snapshot opens, markdown inline, and nothing outside it does`() {
        snapshot(1, SnapshotStatus.READY)
        val folder = SnapshotFolder(deliverySettings(base))
        val dir = folder.fresh("ACME-1", 1)
        folder.writeText(dir, "ticket.md", "# ACME-1")
        folder.writeText(dir, "attachments/page.html", "<script>alert(1)</script>")

        val ticket = controller().file(task.id!!, 1, "ticket.md")
        val html = controller().file(task.id!!, 1, "attachments/page.html")

        assertThat(ticket.headers.contentType.toString()).isEqualTo("text/markdown;charset=UTF-8")
        assertThat(ticket.headers.getFirst(HttpHeaders.CONTENT_DISPOSITION)).startsWith("inline")
        assertThat(html.headers.contentType).isEqualTo(MediaType.APPLICATION_OCTET_STREAM)
        assertThat(html.headers.getFirst(HttpHeaders.CONTENT_DISPOSITION)).startsWith("attachment")
        assertThat(status { controller().file(task.id!!, 1, "../../../../etc/passwd") }).isEqualTo(HttpStatus.NOT_FOUND.value())
        assertThat(status { controller().file(task.id!!, 2, "ticket.md") }).isEqualTo(HttpStatus.NOT_FOUND.value())
    }

    @Test
    fun `Refresh queues a new snapshot in the name of whoever pressed it`() {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("kate@acme.example", "")
        snapshot(1, SnapshotStatus.READY)

        val response = controller().refresh(task.id!!)

        assertThat(response.statusCode).isEqualTo(HttpStatus.ACCEPTED)
        assertThat(response.body?.number).isEqualTo(2)
        assertThat(response.body?.trigger).isEqualTo(SnapshotTrigger.REFRESH)
        assertThat(snapshots.rows.last().requestedBy).isEqualTo("kate@acme.example")
    }

    @Test
    fun `Refresh says why it cannot — one is being collected, or the collector is off`() {
        assertThat(status { controller(enabled = false).refresh(task.id!!) }).isEqualTo(422)

        snapshot(1, SnapshotStatus.COLLECTING)

        assertThat(status { controller().refresh(task.id!!) }).isEqualTo(HttpStatus.CONFLICT.value())
    }

    @Test
    fun `a collector setting that cannot be used is shown as off, with the reason`() {
        val sources = sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.COLLECTOR to "{broken"))
        val reader = SourceSnapshotReaderService(snapshots.repository, items.repository, SnapshotFolder(deliverySettings(base)), sources)

        val state = reader.collectorState()

        assertThat(state.enabled).isFalse()
        assertThat(state.problem).contains("sources.collector")
        assertThatThrownBy { sources.collector() }.isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `the tab says what a person may ask for, and a request is theirs`() {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("kate@acme.example", "")
        snapshot(1, SnapshotStatus.READY)
        val controller = controller()

        assertThat(controller.sources(task.id!!).kinds.map { it.kind }).containsExactly("jira", "figma")
        val answer = controller.request(task.id!!, SourceRequestBody("jira", "ACME-2", "the API part of the export"))

        assertThat(answer.statusCode.value()).isEqualTo(202)
        assertThat(runner.work).hasSize(1)
    }

    @Test
    fun `a task with no finished snapshot has none to add to`() {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("kate@acme.example", "")
        snapshot(1, SnapshotStatus.COLLECTING)

        assertThat(status { controller().request(task.id!!, SourceRequestBody("jira", "ACME-2", "why")) }).isEqualTo(409)
    }

    @Test
    fun `a finished snapshot is deleted with its files, the others stay`() {
        val folder = SnapshotFolder(deliverySettings(base))
        snapshot(1, SnapshotStatus.READY)
        snapshot(2, SnapshotStatus.FAILED)
        folder.writeText(folder.fresh("ACME-1", 1), "ticket.md", "# ACME-1")
        folder.writeText(folder.fresh("ACME-1", 2), "ticket.md", "# ACME-1")

        val answer = controller().delete(task.id!!, 1)

        assertThat(answer.statusCode.value()).isEqualTo(204)
        assertThat(snapshots.rows.map { it.number }).containsExactly(2)
        assertThat(base.resolve(".sources/ACME-1/snap-1")).doesNotExist()
        assertThat(base.resolve(".sources/ACME-1/snap-2/ticket.md")).exists()
    }

    @Test
    fun `a snapshot being collected, or one there is not, cannot be deleted`() {
        snapshot(1, SnapshotStatus.COLLECTING)

        assertThat(status { controller().delete(task.id!!, 1) }).isEqualTo(409)
        assertThat(status { controller().delete(task.id!!, 7) }).isEqualTo(404)
        assertThat(snapshots.rows).hasSize(1)
    }
}
