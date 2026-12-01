package com.synder.cruise.sources.collector.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.collector.FakeItems
import com.synder.cruise.sources.collector.FakeJira
import com.synder.cruise.sources.collector.FakeSnapshots
import com.synder.cruise.sources.collector.HeldRunner
import com.synder.cruise.sources.collector.PortalClones
import com.synder.cruise.sources.collector.SnapshotFolder
import com.synder.cruise.sources.collector.agents
import com.synder.cruise.sources.collector.deliverySettings
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceItemStatus
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.execution
import com.synder.cruise.sources.collector.executions
import com.synder.cruise.sources.collector.kinds
import com.synder.cruise.sources.collector.sectionsWithOn
import com.synder.cruise.sources.collector.task
import com.synder.cruise.sources.collector.tasks
import com.synder.cruise.sources.collector.withId
import com.synder.cruise.sources.sourceSettingsOf
import java.nio.file.Path
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException

/** One more source for the snapshot, asked for by the agent's run — loaded on the collector's threads, within the run's budget. */
class SourceRequestsServiceTest {
    @TempDir lateinit var base: Path

    private val mapper = ObjectMapper()
    private val task = task()
    private val held = execution(task, phase = "RESEARCH")
    private val snapshots = FakeSnapshots()
    private val items = FakeItems()
    private val runner = HeldRunner()
    private val jira =
        FakeJira(
            issue = null,
            parents =
                mapOf(
                    "ACME-2" to mapper.readTree("""{"key": "ACME-2", "fields": {"summary": "API"}}"""),
                    "ACME-3" to mapper.readTree("""{"key": "ACME-3", "fields": {"summary": "DB"}}"""),
                ),
        )
    private val snapshot =
        SourceSnapshot(taskId = task.id!!, number = 1, trigger = SnapshotTrigger.REFRESH, requestedBy = "x", status = SnapshotStatus.READY)
            .withId()
            .also { snapshots.rows += it }

    @BeforeEach
    fun signIn() {
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("mac-1", "")
    }

    @AfterEach
    fun signOut() {
        SecurityContextHolder.clearContext()
    }

    private fun requests(
        perExecution: Int = 20,
        sections: Map<String, String> = ExampleSources.values,
    ): SourceRequestsService {
        val collector =
            ExampleSources.values.getValue(SourceSettingKeys.COLLECTOR).replace("\"perExecution\":20", "\"perExecution\":$perExecution")
        val sources = sourceSettingsOf(sections + (SourceSettingKeys.COLLECTOR to collector))
        val folder = SnapshotFolder(deliverySettings(base))
        folder.fresh("ACME-1", 1)
        val kinds = kinds(sources, jira.client, folder)
        val agentSources =
            AgentSourcesService(
                executions(held),
                tasks(task),
                snapshots.repository,
                items.repository,
                folder,
                sources,
                agents(),
                kinds,
                PortalClones(deliverySettings(base), sources),
            )
        return SourceRequestsService(agentSources, items.repository, folder, kinds, runner)
    }

    private fun status(call: () -> Unit): Int? = (runCatching(call).exceptionOrNull() as? ResponseStatusException)?.statusCode?.value()

    private fun ask(
        requests: SourceRequestsService,
        kind: String?,
        ref: String?,
        reason: String? = "compare with the API task",
    ) = requests.ask(held.id!!, SourceRequestBody(kind, ref, reason))

    @Test
    fun `a request is queued, then loaded into the snapshot in the run's name`() {
        val requests = requests()

        val answer = ask(requests, "jira", "ACME-2")

        assertThat(answer.statusCode.value()).isEqualTo(202)
        assertThat(answer.body).isEqualTo(SourceRequestAnswer("jira:ACME-2", "QUEUED"))
        runner.runAll()
        val item = items.rows.single()
        assertThat(item.sourceId).isEqualTo("jira:ACME-2")
        assertThat(item.loadedBy).isEqualTo("RESEARCH #1")
        assertThat(item.executionId).isEqualTo(held.id)
        assertThat(item.reason).isEqualTo("compare with the API task")
        assertThat(base.resolve(".sources/ACME-1/snap-1/sources/jira/ACME-2.md")).exists()
        assertThat(base.resolve(".sources/ACME-1/snap-1/sources/index.md")).content().contains("RESEARCH #1")
    }

    @Test
    fun `a source the snapshot has is answered at once and costs nothing`() {
        val requests = requests(perExecution = 1)
        ask(requests, "jira", "ACME-2")
        runner.runAll()

        val again = ask(requests, "jira", "ACME-2")

        assertThat(again.statusCode.value()).isEqualTo(200)
        assertThat(again.body?.status).isEqualTo("LOADED")
        assertThat(again.body?.item?.path).isEqualTo("sources/jira/ACME-2.md")
    }

    @Test
    fun `past the run's budget a request is refused`() {
        val requests = requests(perExecution = 1)
        ask(requests, "jira", "ACME-2")
        runner.runAll()

        assertThat(status { ask(requests, "jira", "ACME-3") }).isEqualTo(429)
    }

    @Test
    fun `a request still loading counts against the budget, and is never queued twice`() {
        val requests = requests(perExecution = 1)

        ask(requests, "jira", "ACME-2")
        val same = ask(requests, "jira", "ACME-2")

        assertThat(same.statusCode.value()).isEqualTo(202)
        assertThat(runner.work).hasSize(1)
        assertThat(status { ask(requests, "jira", "ACME-3") }).isEqualTo(429)

        runner.runAll()

        assertThat(items.rows.map { it.sourceId }).containsExactly("jira:ACME-2")
        assertThat(status { ask(requests, "jira", "ACME-3") }).isEqualTo(429)
    }

    @Test
    fun `a source that failed may be asked for again`() {
        jira.failing = setOf("ACME-2")
        val requests = requests()
        ask(requests, "jira", "ACME-2")
        runner.runAll()
        assertThat(items.rows.single().status).isEqualTo(SourceItemStatus.NOT_LOADED)
        jira.failing = emptySet()

        ask(requests, "jira", "ACME-2")
        runner.runAll()

        assertThat(items.rows.single().status).isEqualTo(SourceItemStatus.LOADED)
    }

    @Test
    fun `what the collector cannot load is refused, saying why`() {
        val requests = requests()

        assertThat(status { ask(requests, "confluence", "123") }).isEqualTo(400)
        assertThat(status { ask(requests, "jira", "not a key") }).isEqualTo(400)
        assertThat(status { ask(requests, "jira", "ACME-1") }).isEqualTo(400)
        assertThat(status { ask(requests, "figma", "https://example.com/design") }).isEqualTo(400)
        assertThat(status { ask(requests, "jira", "ACME-2", reason = " ") }).isEqualTo(400)
        assertThat(runner.work).isEmpty()
    }

    @Test
    fun `a Figma link a rule knows is queued as that design`() {
        val answer = ask(requests(), "figma", "https://www.figma.com/design/AbCdEfGhIj12/App?node-id=1-23")

        assertThat(answer.body?.id).isEqualTo("figma:AbCdEfGhIj12:1:23")
    }

    @Test
    fun `log queries are capped per run on top of its budget`() {
        val on = sectionsWithOn(SourceSettingKeys.DATA_API, SourceSettingKeys.CLOUDWATCH)
        val oneQuery = on.getValue(SourceSettingKeys.CLOUDWATCH).replace("\"perExecution\":10", "\"perExecution\":1")
        val requests = requests(sections = on + (SourceSettingKeys.CLOUDWATCH to oneQuery))

        assertThat(ask(requests, "job-logs", "700100200").body?.id).isEqualTo("logs:job-logs:700100200")
        assertThat(status { ask(requests, "job-logs", "700100201") }).isEqualTo(429)
        assertThat(status { ask(requests, "job-logs", "1') | fields @message") }).isEqualTo(400)
    }

    @Test
    fun `a person asks the newest finished snapshot for one more source, under their own name`() {
        val requests = requests()

        val answer = requests.askAsPerson(task, "kate@acme.example", SourceRequestBody("jira", "ACME-2", "the API part of the export"))

        assertThat(answer.statusCode.value()).isEqualTo(202)
        runner.runAll()
        val item = items.rows.single()
        assertThat(item.loadedBy).isEqualTo("kate@acme.example")
        assertThat(item.executionId).isNull()
        assertThat(item.reason).isEqualTo("the API part of the export")
        assertThat(base.resolve(".sources/ACME-1/snap-1/sources/index.md")).content().contains("kate@acme.example")
    }

    @Test
    fun `a person's budget is their own in the snapshot, apart from any run's`() {
        val requests = requests(perExecution = 1)
        requests.askAsPerson(task, "kate@acme.example", SourceRequestBody("jira", "ACME-2", "why"))
        runner.runAll()

        assertThat(status { requests.askAsPerson(task, "kate@acme.example", SourceRequestBody("jira", "ACME-3", "why")) }).isEqualTo(429)
        assertThat(requests.askAsPerson(task, "ann@acme.example", SourceRequestBody("jira", "ACME-3", "why")).statusCode.value()).isEqualTo(202)
        assertThat(ask(requests, "jira", "ACME-3").statusCode.value()).isEqualTo(202)
    }

    /**
     * What a person has asked for and not yet got was kept under their name alone, whatever the snapshot: the same source
     * asked for in another task's snapshot while the first was still loading was answered as queued and never loaded there.
     */
    @Test
    fun `a source a person asked for in one snapshot is still loaded into another that they ask it for meanwhile`() {
        val other = otherTasksSnapshot()
        val requests = requests()

        requests.askAsPerson(task, "kate@acme.example", SourceRequestBody("jira", "ACME-2", "why"))
        val meanwhile = requests.askAsPerson(other.first, "kate@acme.example", SourceRequestBody("jira", "ACME-2", "why"))

        assertThat(meanwhile.statusCode.value()).isEqualTo(202)
        runner.runAll()
        assertThat(items.rows.map { it.snapshotId to it.sourceId })
            .containsExactlyInAnyOrder(snapshot.id!! to "jira:ACME-2", other.second.id!! to "jira:ACME-2")
    }

    /** Nor does what is still loading into one snapshot count against the person's budget in another. */
    @Test
    fun `a person's requests still loading into one snapshot do not count against their budget in another`() {
        val other = otherTasksSnapshot()
        val requests = requests(perExecution = 1)

        requests.askAsPerson(task, "kate@acme.example", SourceRequestBody("jira", "ACME-2", "why"))

        assertThat(requests.askAsPerson(other.first, "kate@acme.example", SourceRequestBody("jira", "ACME-3", "why")).statusCode.value())
            .isEqualTo(202)
        assertThat(status { requests.askAsPerson(task, "kate@acme.example", SourceRequestBody("jira", "ACME-3", "why")) }).isEqualTo(429)
    }

    /** So for a run: a refresh it asked for finishes while a source it asked for is still loading into the older snapshot. */
    @Test
    fun `a source a run asked for is still loaded into the newer snapshot it asks it for meanwhile`() {
        val requests = requests()
        ask(requests, "jira", "ACME-2")
        val newer =
            SourceSnapshot(taskId = task.id!!, number = 2, trigger = SnapshotTrigger.REFRESH, requestedBy = "x", status = SnapshotStatus.READY)
                .withId()
                .also { snapshots.rows += it }
        SnapshotFolder(deliverySettings(base)).fresh("ACME-1", 2)

        val meanwhile = ask(requests, "jira", "ACME-2")

        assertThat(meanwhile.statusCode.value()).isEqualTo(202)
        runner.runAll()
        assertThat(items.rows.map { it.snapshotId to it.sourceId })
            .containsExactlyInAnyOrder(snapshot.id!! to "jira:ACME-2", newer.id!! to "jira:ACME-2")
    }

    /** Another task, ACME-9, with a finished snapshot of its own and that snapshot's folder. */
    private fun otherTasksSnapshot(): Pair<DeliveryTask, SourceSnapshot> {
        val other = task(key = "ACME-9")
        val otherSnapshot =
            SourceSnapshot(taskId = other.id!!, number = 1, trigger = SnapshotTrigger.REFRESH, requestedBy = "x", status = SnapshotStatus.READY)
                .withId()
                .also { snapshots.rows += it }
        SnapshotFolder(deliverySettings(base)).fresh("ACME-9", 1)
        return other to otherSnapshot
    }

    @Test
    fun `a run may ask again for a source that failed, even at its budget - it is replaced, not added to`() {
        jira.failing = setOf("ACME-2")
        val requests = requests(perExecution = 1)
        ask(requests, "jira", "ACME-2")
        runner.runAll()
        assertThat(items.rows.single().status).isEqualTo(SourceItemStatus.NOT_LOADED)
        jira.failing = emptySet()

        assertThat(ask(requests, "jira", "ACME-2").statusCode.value()).isEqualTo(202)
        runner.runAll()

        assertThat(items.rows.single().status).isEqualTo(SourceItemStatus.LOADED)
        assertThat(status { ask(requests, "jira", "ACME-3") }).isEqualTo(429)
    }

    @Test
    fun `so may a person`() {
        jira.failing = setOf("ACME-2")
        val requests = requests(perExecution = 1)
        val again = { requests.askAsPerson(task, "kate@acme.example", SourceRequestBody("jira", "ACME-2", "why")) }
        again()
        runner.runAll()
        jira.failing = emptySet()

        assertThat(again().statusCode.value()).isEqualTo(202)
        runner.runAll()

        assertThat(items.rows.single().status).isEqualTo(SourceItemStatus.LOADED)
        assertThat(items.rows.single().loadedBy).isEqualTo("kate@acme.example")
    }
}
