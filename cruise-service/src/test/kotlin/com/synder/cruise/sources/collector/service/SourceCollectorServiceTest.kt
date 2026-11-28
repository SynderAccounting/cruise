package com.synder.cruise.sources.collector.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.collector.CollectionOutcome
import com.synder.cruise.sources.collector.FakeJira
import com.synder.cruise.sources.collector.FakeSnapshots
import com.synder.cruise.sources.collector.HeldRunner
import com.synder.cruise.sources.collector.SnapshotCollection
import com.synder.cruise.sources.collector.SnapshotFolder
import com.synder.cruise.sources.collector.deliverySettings
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.noTransactions
import com.synder.cruise.sources.collector.task
import com.synder.cruise.sources.collector.tasks
import com.synder.cruise.sources.collector.withId
import com.synder.cruise.sources.sourceSettingsOf
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito

/** The collector around one collection: who may ask, what a phase start does, a claim, a restart, and the clean-up. */
class SourceCollectorServiceTest {
    @TempDir lateinit var base: Path

    private val snapshots = FakeSnapshots()
    private val runner = HeldRunner()
    private val task = task()
    private val jira = FakeJira(issue = null)
    private var outcome = CollectionOutcome(SnapshotStatus.READY, null, Instant.parse("2026-10-14T17:00:00Z"))
    private val collected = mutableListOf<Int>()

    private val collection: SnapshotCollection =
        Mockito.mock(SnapshotCollection::class.java) { call ->
            if (call.method.name != "run") return@mock null
            collected += (call.arguments[0] as SourceSnapshot).number
            outcome
        }

    private fun collectorSection(
        enabled: Boolean = true,
        onPhaseStart: Boolean = true,
    ) = ExampleSources.values
        .getValue(SourceSettingKeys.COLLECTOR)
        .replace("\"enabled\":false", "\"enabled\":$enabled")
        .replace("\"collectOnPhaseStart\":false", "\"collectOnPhaseStart\":$onPhaseStart")

    private fun collector(
        collectorSetting: String? = collectorSection(),
        vararg tasks: DeliveryTask = arrayOf(task),
    ): SourceCollectorService {
        val values = ExampleSources.values - SourceSettingKeys.COLLECTOR + listOfNotNull(collectorSetting?.let { SourceSettingKeys.COLLECTOR to it })
        return SourceCollectorService(
            snapshots = snapshots.repository,
            tasks = tasks(*tasks),
            sources = sourceSettingsOf(values),
            collection = collection,
            folder = SnapshotFolder(deliverySettings(base)),
            jira = jira.client,
            runner = runner,
            transactionManager = noTransactions(),
        )
    }

    private fun snapshot(
        number: Int,
        status: SnapshotStatus,
        jiraUpdatedAt: Instant? = null,
        taskId: UUID = task.id!!,
    ) = SourceSnapshot(taskId = taskId, number = number, trigger = SnapshotTrigger.REFRESH, requestedBy = "kate@acme.example", status = status)
        .withId()
        .also {
            it.jiraUpdatedAt = jiraUpdatedAt
            snapshots.rows += it
        }

    @Test
    fun `an off collector takes no request`() {
        assertThat(collector(collectorSection(enabled = false)).request(task, SnapshotTrigger.REFRESH, "kate@acme.example")).isNull()
        assertThat(collector(collectorSetting = null).request(task, SnapshotTrigger.REFRESH, "kate@acme.example")).isNull()
        assertThat(snapshots.rows).isEmpty()
    }

    @Test
    fun `a request queues the next snapshot and hands it to the collector's threads`() {
        snapshot(1, SnapshotStatus.READY)

        val queued = collector().request(task, SnapshotTrigger.REFRESH, "kate@acme.example")

        assertThat(queued?.number).isEqualTo(2)
        assertThat(queued?.status).isEqualTo(SnapshotStatus.QUEUED)
        assertThat(runner.work).hasSize(1)
        assertThat(collected).isEmpty()

        runner.runAll()

        assertThat(collected).containsExactly(2)
        assertThat(queued?.status).isEqualTo(SnapshotStatus.READY)
        assertThat(queued?.jiraUpdatedAt).isEqualTo(Instant.parse("2026-10-14T17:00:00Z"))
    }

    @Test
    fun `a request while one is collected gets that one, and queues nothing`() {
        val active = snapshot(3, SnapshotStatus.COLLECTING)

        assertThat(collector().request(task, SnapshotTrigger.REFRESH, "kate@acme.example")).isSameAs(active)
        assertThat(snapshots.rows).hasSize(1)
        assertThat(runner.work).isEmpty()
    }

    @Test
    fun `a request that loses the race to another gets the winner's snapshot`() {
        val collector = collector()
        snapshots.raceOnInsert = { snapshot(1, SnapshotStatus.QUEUED) }

        val got = collector.request(task, SnapshotTrigger.PHASE_START, "phase start")

        assertThat(got?.number).isEqualTo(1)
        assertThat(runner.work).isEmpty()
    }

    @Test
    fun `a phase start collects a task that has no snapshot, only when the setting says so`() {
        collector(collectorSection(onPhaseStart = false)).onPhaseStart(task)
        assertThat(snapshots.rows).isEmpty()

        collector().onPhaseStart(task)

        assertThat(snapshots.rows.single().trigger).isEqualTo(SnapshotTrigger.PHASE_START)
        assertThat(snapshots.rows.single().requestedBy).isEqualTo("phase start")
    }

    @Test
    fun `a phase start tries again after a failed snapshot`() {
        snapshot(1, SnapshotStatus.FAILED)

        collector().onPhaseStart(task)

        assertThat(snapshots.rows.map { it.number }).containsExactly(1, 2)
    }

    @Test
    fun `a phase start marks a snapshot stale when Jira changed since, and collects nothing`() {
        val read = snapshot(1, SnapshotStatus.READY, jiraUpdatedAt = Instant.parse("2026-10-14T17:00:00Z"))
        jira.updatedAt = Instant.parse("2026-10-14T18:00:00Z")

        collector().onPhaseStart(task)
        runner.runAll()

        assertThat(read.staleSince).isNotNull()
        assertThat(snapshots.rows).hasSize(1)
    }

    @Test
    fun `an unchanged issue leaves its snapshot as it was`() {
        val read = snapshot(1, SnapshotStatus.READY, jiraUpdatedAt = Instant.parse("2026-10-14T17:00:00Z"))
        jira.updatedAt = Instant.parse("2026-10-14T17:00:00Z")

        collector().onPhaseStart(task)
        runner.runAll()

        assertThat(read.staleSince).isNull()
    }

    @Test
    fun `nothing a phase start does about sources can fail the phase`() {
        jira.failing = setOf("updated")
        snapshot(1, SnapshotStatus.READY, jiraUpdatedAt = Instant.parse("2026-10-14T17:00:00Z"))

        collector().onPhaseStart(DeliveryTask(issueKey = "ACME-9"))
        collector().onPhaseStart(task)
        runner.runAll()
    }

    @Test
    fun `only the thread that claims a snapshot collects it`() {
        val taken = snapshot(1, SnapshotStatus.COLLECTING)

        collector().collect(taken.id!!)

        assertThat(collected).isEmpty()
    }

    @Test
    fun `a collection that throws is a failed snapshot, with the reason`() {
        val queued = snapshot(1, SnapshotStatus.QUEUED)
        val throwing: SnapshotCollection =
            Mockito.mock(SnapshotCollection::class.java) { call -> if (call.method.name == "run") error("disk full") else null }
        val collector =
            SourceCollectorService(
                snapshots.repository,
                tasks(task),
                sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.COLLECTOR to collectorSection())),
                throwing,
                SnapshotFolder(deliverySettings(base)),
                jira.client,
                runner,
                noTransactions(),
            )

        collector.collect(queued.id!!)

        assertThat(queued.status).isEqualTo(SnapshotStatus.FAILED)
        assertThat(queued.error).isEqualTo("the collection failed: disk full")
    }

    @Test
    fun `a snapshot deleted while it was collected leaves no folder behind`() {
        val queued = snapshot(1, SnapshotStatus.QUEUED)
        val folder = base.resolve(".sources/ACME-1/snap-1")
        val deleting: SnapshotCollection =
            Mockito.mock(SnapshotCollection::class.java) { call ->
                if (call.method.name != "run") return@mock null
                Files.createDirectories(folder)
                snapshots.rows.clear()
                outcome
            }
        val collector =
            SourceCollectorService(
                snapshots.repository,
                tasks(task),
                sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.COLLECTOR to collectorSection())),
                deleting,
                SnapshotFolder(deliverySettings(base)),
                jira.client,
                runner,
                noTransactions(),
            )

        collector.collect(queued.id!!)

        assertThat(folder).doesNotExist()
    }

    @Test
    fun `after a restart a cut-short collection starts again and the sweep is scheduled hourly`() {
        val cut = snapshot(1, SnapshotStatus.COLLECTING).also { it.startedAt = Instant.now() }
        val collector = collector()

        collector.recover()
        collector.sweepEvery { collector.sweepQuietly() }

        assertThat(cut.status).isEqualTo(SnapshotStatus.QUEUED)
        assertThat(cut.startedAt).isNull()
        assertThat(runner.schedules).containsExactly(Duration.ofHours(1))
        runner.runAll()
        assertThat(collected).containsExactly(1)
    }

    @Test
    fun `the hourly sweep survives an Error from the pass it is given`() {
        collector().sweepEvery { throw OutOfMemoryError("boom") }

        assertThatCode { runner.scheduled.single().run() }.doesNotThrowAnyException()
    }

    @Test
    fun `after a restart with the collector switched off nothing waits forever`() {
        val queued = snapshot(1, SnapshotStatus.QUEUED)

        collector(collectorSection(enabled = false)).recover()

        assertThat(queued.status).isEqualTo(SnapshotStatus.FAILED)
        assertThat(queued.error).isEqualTo("the source collector is off")
        assertThat(runner.work).isEmpty()
    }

    @Test
    fun `the sweep removes expired snapshots and every folder nobody owns`() {
        val expired = snapshot(1, SnapshotStatus.READY)
        snapshot(2, SnapshotStatus.READY)
        snapshots.expired = listOf(expired)
        val folder = SnapshotFolder(deliverySettings(base))
        listOf(1, 2, 7).forEach { folder.fresh("ACME-1", it) }
        folder.fresh("ACME-404", 1)

        collector().sweep()

        assertThat(snapshots.rows.map { it.number }).containsExactly(2)
        assertThat(folder.numbers("ACME-1")).containsExactly(2)
        assertThat(folder.keys()).containsExactly("ACME-1")
    }

    @Test
    fun `without a usable setting the sweep still removes what nobody owns, and expires nothing`() {
        snapshots.expired = listOf(snapshot(1, SnapshotStatus.READY))
        val folder = SnapshotFolder(deliverySettings(base))
        folder.fresh("ACME-404", 1)

        collector(collectorSetting = "{broken").sweep()

        assertThat(snapshots.rows).hasSize(1)
        assertThat(folder.keys()).isEmpty()
    }
}
