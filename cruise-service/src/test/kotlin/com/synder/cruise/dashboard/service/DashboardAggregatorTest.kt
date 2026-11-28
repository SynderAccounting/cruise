package com.synder.cruise.dashboard.service

import com.synder.cruise.dashboard.dto.OverTimeUnit
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.repository.DeliveryTaskRow
import com.synder.cruise.delivery.service.TaskOwner
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test

class DashboardAggregatorTest {
    private data class Row(
        override val issueKey: String,
        override val phase: DeliveryPhase = DeliveryPhase.RESEARCH,
        override val phaseStatus: PhaseStatus = PhaseStatus.PENDING,
        override val queued: Boolean = false,
        override val startedAt: Instant? = null,
        override val completedAt: Instant? = null,
        override val createdAt: Instant? = Instant.parse("2026-11-01T00:00:00Z"),
        override val assigneeEmail: String? = null,
        override val assignee: String? = null,
        override val startedBy: String? = null,
        override val operatorEmail: String? = null,
        override val id: UUID? = UUID.randomUUID(),
        override val summary: String? = "Summary of $issueKey",
        override val tracker: TaskTracker = TaskTracker.JIRA,
    ) : DeliveryTaskRow

    private val nobody = TaskOwner(email = "nobody@example.com", displayName = null)

    private fun at(iso: String) = Instant.parse(iso)

    private fun day(iso: String) = LocalDate.parse(iso)

    private fun timing(
        task: Row,
        phase: DeliveryPhase,
        start: String?,
        end: String?,
    ) = DeliveryPhaseTiming(taskId = task.id!!, phase = phase, startedAt = start?.let(::at), completedAt = end?.let(::at))

    @Test
    fun `now counts what runs, waits, failed and has not started, and lists every task a person must act on`() {
        val rows =
            listOf(
                Row("A", phaseStatus = PhaseStatus.RUNNING),
                Row("B", phaseStatus = PhaseStatus.WAITING_APPROVAL),
                Row("C", phaseStatus = PhaseStatus.WAITING_APPROVAL),
                Row("D", phaseStatus = PhaseStatus.FAILED),
                Row("E", phaseStatus = PhaseStatus.PENDING, queued = true),
                Row("F", phaseStatus = PhaseStatus.PENDING),
            )

        val now = DashboardAggregator.now(rows, emptyList(), emptySet(), nobody)

        assertThat(now.running).isEqualTo(1)
        assertThat(now.waitingForPerson).isEqualTo(2)
        assertThat(now.failed).isEqualTo(1)
        assertThat(now.queued).isEqualTo(1)
        assertThat(now.notStarted).describedAs("a queued task is counted as queued, not as not started").isEqualTo(1)
        assertThat(now.waiting.map { it.issueKey }).containsExactlyInAnyOrder("B", "C", "D")
    }

    @Test
    fun `a task waits since its phase finished, the longest-waiting first`() {
        val fresh = Row("FRESH", phase = DeliveryPhase.REVIEW, phaseStatus = PhaseStatus.WAITING_APPROVAL)
        val old = Row("OLD", phase = DeliveryPhase.RESEARCH, phaseStatus = PhaseStatus.WAITING_APPROVAL)
        val untimed = Row("UNTIMED", phaseStatus = PhaseStatus.FAILED, startedAt = at("2026-11-10T00:00:00Z"))
        val timings =
            listOf(
                timing(fresh, DeliveryPhase.REVIEW, "2026-11-17T08:00:00Z", "2026-11-17T09:00:00Z"),
                // An earlier phase of the same task does not date the wait.
                timing(fresh, DeliveryPhase.IMPLEMENT, "2026-11-01T00:00:00Z", "2026-11-02T00:00:00Z"),
                timing(old, DeliveryPhase.RESEARCH, "2026-11-03T08:00:00Z", "2026-11-03T10:00:00Z"),
            )

        val waiting = DashboardAggregator.now(listOf(fresh, old, untimed), timings, emptySet(), nobody).waiting

        assertThat(waiting.map { it.issueKey }).containsExactly("OLD", "UNTIMED", "FRESH")
        assertThat(waiting.map { it.since }).containsExactly(
            at("2026-11-03T10:00:00Z"),
            at("2026-11-10T00:00:00Z"),
            at("2026-11-17T09:00:00Z"),
        )
    }

    @Test
    fun `a running task whose GitHub issue went away waits for a person, and says why`() {
        val gone = Row("GH-1", phaseStatus = PhaseStatus.RUNNING, tracker = TaskTracker.GITHUB)

        val now = DashboardAggregator.now(listOf(gone, Row("GH-2", phaseStatus = PhaseStatus.RUNNING)), emptyList(), setOf(gone.id!!), nobody)

        assertThat(now.waiting.map { it.issueKey }).containsExactly("GH-1")
        assertThat(now.waiting.single().reason).isEqualTo(DashboardAggregator.ISSUE_GONE)
        assertThat(now.waitingForPerson).isEqualTo(1)
    }

    @Test
    fun `mine is the viewer's by assignee, starter, operator or Jira name, in any case`() {
        val me = TaskOwner(email = "Ada@Example.com", displayName = "Ada Lovelace")

        assertThat(DashboardAggregator.isMine(Row("1", assigneeEmail = "ada@example.com"), me)).isTrue()
        assertThat(DashboardAggregator.isMine(Row("2", startedBy = "ADA@example.com"), me)).isTrue()
        assertThat(DashboardAggregator.isMine(Row("3", operatorEmail = "ada@example.com"), me)).isTrue()
        assertThat(DashboardAggregator.isMine(Row("4", assignee = "ada lovelace"), me)).isTrue()
        assertThat(DashboardAggregator.isMine(Row("5", assigneeEmail = "bob@example.com", assignee = "Bob"), me)).isFalse()
        assertThat(DashboardAggregator.isMine(Row("6"), TaskOwner(email = null, displayName = null))).isFalse()
    }

    @Test
    fun `a period longer than two months is counted by calendar month, the cut and the running ones partial`() {
        val today = day("2026-11-19")

        val result = DashboardAggregator.overTime(day("2026-07-15"), today, today, emptyList(), emptyList(), emptyList())

        assertThat(result.unit).isEqualTo(OverTimeUnit.MONTH)
        assertThat(result.buckets.map { it.from to it.to }).containsExactly(
            day("2026-07-15") to day("2026-07-31"),
            day("2026-08-01") to day("2026-08-31"),
            day("2026-09-01") to day("2026-09-30"),
            day("2026-10-01") to day("2026-10-31"),
            day("2026-11-01") to day("2026-11-19"),
        )
        assertThat(result.buckets.map { it.partial }).containsExactly(true, false, false, false, true)
    }

    @Test
    fun `two months or less is counted by week from the first day, the last week cut at the end`() {
        val today = day("2026-11-19")

        val result = DashboardAggregator.overTime(day("2026-11-01"), today, today, emptyList(), emptyList(), emptyList())

        assertThat(result.unit).isEqualTo(OverTimeUnit.WEEK)
        assertThat(result.buckets.map { it.from to it.to }).containsExactly(
            day("2026-11-01") to day("2026-11-07"),
            day("2026-11-08") to day("2026-11-14"),
            day("2026-11-15") to day("2026-11-19"),
        )
        assertThat(result.buckets.map { it.partial }).containsExactly(false, false, true)
    }

    @Test
    fun `each bucket counts the tasks started and done on its days, in UTC, with their average end to end`() {
        val today = day("2026-11-19")
        val a = Row("A", startedAt = at("2026-09-01T00:00:00Z"), completedAt = at("2026-09-03T00:00:00Z"))
        val b = Row("B", startedAt = at("2026-09-20T00:00:00Z"), completedAt = at("2026-09-30T23:59:59Z"))
        val c = Row("C", startedAt = at("2026-09-28T00:00:00Z"), completedAt = at("2026-10-01T00:00:00Z"))
        val open = Row("D", startedAt = at("2026-10-05T00:00:00Z"))

        val result =
            DashboardAggregator.overTime(
                day("2026-09-01"),
                day("2026-10-31"),
                today,
                started = listOf(a, b, c, open),
                done = listOf(a, b, c),
                timings = emptyList(),
            )
        val months = DashboardAggregator.overTime(day("2026-08-01"), day("2026-10-31"), today, listOf(a, b, c, open), listOf(a, b, c), emptyList())

        assertThat(result.unit).describedAs("61 days").isEqualTo(OverTimeUnit.WEEK)
        assertThat(months.buckets.map { it.done }).containsExactly(0, 2, 1)
        assertThat(months.buckets.map { it.started }).containsExactly(0, 3, 1)
        assertThat(months.buckets[1].avgHours).isCloseTo((48.0 + (10 * 24 + 23 + 59 / 60.0)) / 2, within(1e-9))
        assertThat(months.buckets[0].avgHours).isNull()
        assertThat(months.done).isEqualTo(3)
        assertThat(months.started).isEqualTo(4)
        assertThat(result.buckets.sumOf { it.done }).isEqualTo(3)
    }

    @Test
    fun `the time of the done tasks splits into inside phases and between them, and the longest phases come first`() {
        val today = day("2026-11-19")
        // 48 h end to end: 10 h of research and 2 h of review inside, 36 h between.
        val a = Row("A", startedAt = at("2026-11-01T00:00:00Z"), completedAt = at("2026-11-03T00:00:00Z"))
        // 10 h end to end, but its timings add up to more: inside never exceeds the task's own time.
        val b = Row("B", startedAt = at("2026-11-05T00:00:00Z"), completedAt = at("2026-11-05T10:00:00Z"))
        val timings =
            listOf(
                timing(a, DeliveryPhase.RESEARCH, "2026-11-01T00:00:00Z", "2026-11-01T10:00:00Z"),
                timing(a, DeliveryPhase.REVIEW, "2026-11-02T22:00:00Z", "2026-11-03T00:00:00Z"),
                timing(b, DeliveryPhase.RESEARCH, "2026-11-05T00:00:00Z", "2026-11-05T12:00:00Z"),
                timing(b, DeliveryPhase.TESTING, "2026-11-05T00:00:00Z", null),
            )

        val result = DashboardAggregator.overTime(day("2026-11-01"), today, today, listOf(a, b), listOf(a, b), timings)

        assertThat(result.avgHours).isEqualTo(29.0)
        assertThat(result.insideHours).isEqualTo((12.0 + 10.0) / 2)
        assertThat(result.betweenHours).isEqualTo(29.0 - 11.0)
        assertThat(result.longestPhases.map { it.phase to it.avgHours }).containsExactly("RESEARCH" to 11.0, "REVIEW" to 2.0)
    }

    @Test
    fun `the longest phases name only the phases they are given, and nothing when nothing was done`() {
        val today = day("2026-11-19")
        val a = Row("A", startedAt = at("2026-11-01T00:00:00Z"), completedAt = at("2026-11-03T00:00:00Z"))
        val timings = listOf(timing(a, DeliveryPhase.TESTING, "2026-11-01T00:00:00Z", "2026-11-02T00:00:00Z"))
        val noQa = DeliveryPhase.entries.filter { it != DeliveryPhase.TESTING }

        assertThat(DashboardAggregator.overTime(day("2026-11-01"), today, today, listOf(a), listOf(a), timings, noQa).longestPhases).isEmpty()

        val empty = DashboardAggregator.overTime(day("2026-11-01"), today, today, emptyList(), emptyList(), emptyList())
        assertThat(empty.avgHours).isNull()
        assertThat(empty.insideHours).isNull()
        assertThat(empty.betweenHours).isNull()
    }
}
