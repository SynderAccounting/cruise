package com.synder.cruise.sources.collector.service

import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.collector.FakeJira
import com.synder.cruise.sources.collector.FakeSnapshots
import com.synder.cruise.sources.collector.HeldRunner
import com.synder.cruise.sources.collector.SnapshotCollection
import com.synder.cruise.sources.collector.SnapshotFolder
import com.synder.cruise.sources.collector.deliverySettings
import com.synder.cruise.sources.collector.domain.SnapshotReadingChoice
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.noTransactions
import com.synder.cruise.sources.collector.repository.SnapshotReadingChoiceRepository
import com.synder.cruise.sources.collector.repository.SourceSnapshotRepository
import com.synder.cruise.sources.collector.task
import com.synder.cruise.sources.collector.tasks
import com.synder.cruise.sources.collector.withId
import com.synder.cruise.sources.sourceSettingsOf
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito

/** Which phases read the snapshot instead of the Jira excerpt, and how a phase start waits for one. */
class SnapshotReadingServiceTest {
    @TempDir lateinit var base: Path

    private val task = task()
    private val snapshots = FakeSnapshots()
    private val runner = HeldRunner()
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

    /** The clock moves only when the wait sleeps; [onSleep] is what happens meanwhile — a collection finishing, say. */
    private var clock = 0L
    private var onSleep: () -> Unit = {}

    private fun reading(
        read: String = "all",
        waitSeconds: Int = 300,
        collector: Boolean = true,
    ): SnapshotReadingService {
        val phases = """{"read":"$read","waitSeconds":$waitSeconds}"""
        val collectorSetting =
            ExampleSources.values.getValue(SourceSettingKeys.COLLECTOR).replace("\"enabled\":false", "\"enabled\":$collector")
        val sources =
            sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.PHASES to phases) + (SourceSettingKeys.COLLECTOR to collectorSetting))
        val folder = SnapshotFolder(deliverySettings(base))
        val sourceCollector =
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
        return SnapshotReadingService(sources, choices, snapshots.repository, sourceCollector, folder, noTransactions()).apply {
            sleep = { millis ->
                clock += millis
                onSleep()
            }
            now = { clock }
        }
    }

    private fun snapshot(
        number: Int,
        status: SnapshotStatus,
    ) = SourceSnapshot(taskId = task.id!!, number = number, trigger = SnapshotTrigger.REFRESH, requestedBy = "kate@acme.example", status = status)
        .withId()
        .also {
            it.finishedAt = Instant.parse("2026-10-18T09:00:00Z")
            snapshots.rows += it
        }

    @Test
    fun `off reads no snapshot, all reads every task's, per-task only the tasks switched on`() {
        assertThat(reading(read = "off").reads(task)).isFalse()
        assertThat(reading(read = "all").reads(task)).isTrue()
        val perTask = reading(read = "per-task")
        assertThat(perTask.reads(task)).isFalse()

        perTask.choose(task, on = true, by = "kate@acme.example")
        assertThat(perTask.reads(task)).isTrue()
        perTask.choose(task, on = false, by = "kate@acme.example")
        assertThat(perTask.reads(task)).isFalse()
    }

    @Test
    fun `a phase reading the excerpt is told nothing about snapshots`() {
        snapshot(1, SnapshotStatus.READY)

        assertThat(reading(read = "off").forPhase(task) {}).isNull()
    }

    @Test
    fun `a phase reads the newest finished snapshot at once, saying when Jira changed since`() {
        snapshot(1, SnapshotStatus.READY)
        snapshot(2, SnapshotStatus.PARTIAL).also { it.staleSince = Instant.parse("2026-10-18T10:00:00Z") }
        snapshot(3, SnapshotStatus.FAILED)

        val sources = reading().forPhase(task) {}!!

        assertThat(sources.snapshot!!.number).isEqualTo(2)
        assertThat(sources.snapshot!!.dir).isEqualTo(base.resolve(".sources/ACME-1/snap-2").toAbsolutePath())
        assertThat(sources.note).isEqualTo(
            "this phase reads snapshot 2 of ACME-1 (PARTIAL, collected 2026-10-18 09:00 UTC) — Jira changed since 2026-10-18 10:00 UTC",
        )
        assertThat(runner.work).isEmpty()
    }

    @Test
    fun `with none finished a phase asks for one and waits for it`() {
        onSleep = {
            snapshots.rows.singleOrNull()?.takeIf { clock >= 6_000 }?.let {
                it.status = SnapshotStatus.READY
                it.finishedAt = Instant.parse("2026-10-18T09:00:00Z")
            }
        }
        var looks = 0

        val sources = reading().forPhase(task) { looks++ }!!

        assertThat(sources.snapshot!!.number).isEqualTo(1)
        assertThat(snapshots.rows.single().trigger).isEqualTo(SnapshotTrigger.PHASE_START)
        assertThat(looks).isEqualTo(3)
    }

    @Test
    fun `past the wait, after a failed collection, or with the collector off, a phase reads the excerpt and says why`() {
        val late = reading(waitSeconds = 10).forPhase(task) {}!!
        assertThat(late.snapshot).isNull()
        assertThat(late.note).isEqualTo("snapshot 1 of ACME-1 was not ready in 10 s: this phase reads the Jira excerpt")

        snapshots.rows.clear()
        onSleep = {
            snapshots.rows
                .single()
                .also { it.status = SnapshotStatus.FAILED }
                .error = "Jira could not be read"
        }
        assertThat(reading().forPhase(task) {}!!.note)
            .isEqualTo("snapshot 1 of ACME-1 failed (Jira could not be read): this phase reads the Jira excerpt")

        snapshots.rows.clear()
        assertThat(reading(collector = false).forPhase(task) {}!!.note)
            .isEqualTo("ACME-1 has no finished snapshot, and the source collector is off: this phase reads the Jira excerpt")
        assertThat(reading(waitSeconds = 0).forPhase(task) {}!!.note)
            .isEqualTo("ACME-1 has no finished snapshot, and phases wait for none: this phase reads the Jira excerpt")
    }

    @Test
    fun `a database that fails a look leaves the phase on the excerpt, saying why`() {
        val failing: SourceSnapshotRepository =
            Mockito.mock(SourceSnapshotRepository::class.java) { throw IllegalStateException("connection reset") }
        val sources = sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.PHASES to """{"read":"all","waitSeconds":300}"""))
        val reading =
            SnapshotReadingService(
                sources,
                choices,
                failing,
                Mockito.mock(SourceCollectorService::class.java),
                SnapshotFolder(deliverySettings(base)),
                noTransactions(),
            )

        val phase = reading.forPhase(task) {}!!

        assertThat(phase.snapshot).isNull()
        assertThat(phase.note).isEqualTo("the snapshot of ACME-1 could not be looked up (connection reset): this phase reads the Jira excerpt")
    }

    @Test
    fun `a start cancelled while it waits stops there`() {
        val cancelled = IllegalStateException("the start was cancelled")

        assertThatThrownBy { reading().forPhase(task) { throw cancelled } }.isSameAs(cancelled)
    }

    @Test
    fun `an agent is pointed at the newest finished snapshot only when the task's phases read it`() {
        snapshot(1, SnapshotStatus.READY)

        assertThat(reading().toRead(task)!!.number).isEqualTo(1)
        assertThat(reading(read = "off").toRead(task)).isNull()
        snapshots.rows.clear()
        assertThat(reading().toRead(task)).isNull()
    }

    @Test
    fun `a phase handed to an agent asks for a snapshot when none is finished, and never waits for it`() {
        val asked = reading().askFor(task)!!

        assertThat(asked.number).isEqualTo(1)
        assertThat(asked.trigger).isEqualTo(SnapshotTrigger.PHASE_START)
        assertThat(clock).describedAs("nothing slept").isZero()
        assertThat(reading(read = "off").askFor(task)).isNull()
        asked.status = SnapshotStatus.READY
        assertThat(reading().askFor(task)).describedAs("a finished one is there").isNull()
    }

    @Test
    fun `an agent's queue holds a run back while its snapshot is collected, for waitSeconds at most`() {
        val queuedAt = Instant.ofEpochMilli(0)
        val collecting = snapshot(1, SnapshotStatus.COLLECTING)

        assertThat(reading().holdsBack(task, queuedAt)).isTrue()
        clock = 300_000
        assertThat(reading().holdsBack(task, queuedAt)).describedAs("past the wait").isFalse()
        clock = 0
        assertThat(reading(waitSeconds = 0).holdsBack(task, queuedAt)).isFalse()
        assertThat(reading(read = "off").holdsBack(task, queuedAt)).isFalse()
        collecting.status = SnapshotStatus.FAILED
        assertThat(reading().holdsBack(task, queuedAt)).describedAs("nothing is being collected").isFalse()
        collecting.status = SnapshotStatus.READY
        assertThat(reading().holdsBack(task, queuedAt)).describedAs("a finished one is there").isFalse()
    }

    @Test
    fun `a setting the portal cannot read is off`() {
        val sources = sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.PHASES to """{"read":"sometimes"}"""))
        val reading =
            SnapshotReadingService(
                sources,
                choices,
                snapshots.repository,
                Mockito.mock(SourceCollectorService::class.java),
                SnapshotFolder(deliverySettings(base)),
                noTransactions(),
            )

        assertThat(reading.mode()).isEqualTo(PhaseReadMode.OFF)
        assertThat(reading.reads(task)).isFalse()
    }
}
