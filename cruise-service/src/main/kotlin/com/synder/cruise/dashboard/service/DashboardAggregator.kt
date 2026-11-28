package com.synder.cruise.dashboard.service

import com.synder.cruise.dashboard.dto.DashboardNow
import com.synder.cruise.dashboard.dto.DashboardOverTime
import com.synder.cruise.dashboard.dto.OverTimeBucket
import com.synder.cruise.dashboard.dto.OverTimeUnit
import com.synder.cruise.dashboard.dto.PhaseDuration
import com.synder.cruise.dashboard.dto.WaitingTask
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRow
import com.synder.cruise.delivery.service.TaskOwner
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Pure aggregation of tasks' columns and phase timings into the Dashboard's numbers. No I/O — given the rows (and, where it
 * matters, today), it computes the "now" part and a period's "over time". Kept apart from [DashboardService] so the logic
 * is deterministic and unit-testable.
 */
object DashboardAggregator {
    /** A period of up to this many days is counted by week; a longer one, by month. */
    const val WEEKLY_UP_TO_DAYS = 62L

    private const val DAYS_IN_WEEK = 7L

    const val ISSUE_GONE = "Its GitHub issue was closed or deleted while it runs"

    /**
     * The "now" of the unfinished tasks [active]: the counts, and the tasks a person has to act on — waiting for an
     * approval, failed, or (among [issueGone]) running on a GitHub issue that went away — the longest-waiting first. Their
     * [timings] date the wait; [viewer] says which are "mine".
     */
    fun now(
        active: List<DeliveryTaskRow>,
        timings: List<DeliveryPhaseTiming>,
        issueGone: Set<UUID>,
        viewer: TaskOwner,
    ): DashboardNow {
        val timingOf = timings.associateBy { it.taskId to it.phase }
        val waiting =
            active
                .filter { needsPerson(it, issueGone) }
                .map { row ->
                    val timing = row.id?.let { timingOf[it to row.phase] }
                    WaitingTask(
                        id = row.id.toString(),
                        issueKey = row.issueKey,
                        summary = row.summary,
                        phase = row.phase.name,
                        phaseStatus = row.phaseStatus.name,
                        since = timing?.completedAt ?: timing?.startedAt ?: row.startedAt ?: row.createdAt,
                        reason = if (row.id in issueGone) ISSUE_GONE else null,
                        mine = isMine(row, viewer),
                    )
                }.sortedWith(compareBy(nullsLast()) { it.since })
        return DashboardNow(
            running = active.count { it.phaseStatus == PhaseStatus.RUNNING },
            waitingForPerson = waiting.count { it.phaseStatus != PhaseStatus.FAILED.name },
            queued = active.count { it.queued },
            failed = active.count { it.phaseStatus == PhaseStatus.FAILED },
            notStarted = active.count { it.phaseStatus == PhaseStatus.PENDING && !it.queued },
            waiting = waiting,
        )
    }

    private fun needsPerson(
        row: DeliveryTaskRow,
        issueGone: Set<UUID>,
    ): Boolean =
        row.phase != DeliveryPhase.DONE &&
            (row.phaseStatus == PhaseStatus.WAITING_APPROVAL || row.phaseStatus == PhaseStatus.FAILED || row.id in issueGone)

    /** "Mine" as the Delivery list matches it: assigned to [viewer], started by them, run under their name, or their Jira name. */
    fun isMine(
        row: DeliveryTaskRow,
        viewer: TaskOwner,
    ): Boolean {
        val email = viewer.email?.trim()?.takeIf { it.isNotEmpty() }
        val name = viewer.displayName?.trim()?.takeIf { it.isNotEmpty() }
        val byEmail = email != null && listOf(row.assigneeEmail, row.startedBy, row.operatorEmail).any { it.equals(email, ignoreCase = true) }
        val byName = name != null && row.assignee.equals(name, ignoreCase = true)
        return byEmail || byName
    }

    /**
     * The period [from]–[to] (both included, UTC; [to] no later than [today]): the tasks [started] and [done] in it, by week
     * when it is two months or shorter and by month otherwise, with the average time from start to completion, and where
     * the done tasks' time went — inside their phases by [timings], between them the rest — and which of [phases] took
     * longest.
     */
    fun overTime(
        from: LocalDate,
        to: LocalDate,
        today: LocalDate,
        started: List<DeliveryTaskRow>,
        done: List<DeliveryTaskRow>,
        timings: List<DeliveryPhaseTiming>,
        phases: List<DeliveryPhase> = DeliveryPhase.entries,
    ): DashboardOverTime {
        val unit = if (ChronoUnit.DAYS.between(from, to) + 1 <= WEEKLY_UP_TO_DAYS) OverTimeUnit.WEEK else OverTimeUnit.MONTH
        val spans = if (unit == OverTimeUnit.WEEK) weeks(from, to, today) else months(from, to, today)
        val buckets =
            spans.map { span ->
                val doneIn = done.filter { span.holds(it.completedAt) }
                OverTimeBucket(
                    from = span.from,
                    to = span.to,
                    started = started.count { span.holds(it.startedAt) },
                    done = doneIn.size,
                    avgHours = doneIn.mapNotNull(::endToEndHours).averageOrNull(),
                    partial = span.partial,
                )
            }
        val split = timeSplit(done, timings)
        return DashboardOverTime(
            from = from,
            to = to,
            unit = unit,
            buckets = buckets,
            started = started.size,
            done = done.size,
            avgHours = done.mapNotNull(::endToEndHours).averageOrNull(),
            insideHours = split?.first,
            betweenHours = split?.second,
            longestPhases = longestPhases(done, timings, phases),
        )
    }

    /** A bucket's days, both included, and whether the period cuts it or it is still going. */
    private data class Span(
        val from: LocalDate,
        val to: LocalDate,
        val partial: Boolean,
    ) {
        fun holds(at: Instant?): Boolean {
            val day = at?.atZone(ZoneOffset.UTC)?.toLocalDate() ?: return false
            return !day.isBefore(from) && !day.isAfter(to)
        }
    }

    /** Seven days at a time from [from]; the last week ends at [to]. A shorter week, or the one with [today] in it, is partial. */
    private fun weeks(
        from: LocalDate,
        to: LocalDate,
        today: LocalDate,
    ): List<Span> =
        generateSequence(from) { it.plusDays(DAYS_IN_WEEK) }
            .takeWhile { !it.isAfter(to) }
            .map { start ->
                val end = minOf(start.plusDays(DAYS_IN_WEEK - 1), to)
                Span(start, end, partial = ChronoUnit.DAYS.between(start, end) < DAYS_IN_WEEK - 1 || !end.isBefore(today))
            }.toList()

    /** Each calendar month [from]–[to] touches, cut to the period; one the period cuts, or that is still going, is partial. */
    private fun months(
        from: LocalDate,
        to: LocalDate,
        today: LocalDate,
    ): List<Span> =
        generateSequence(YearMonth.from(from)) { it.plusMonths(1) }
            .takeWhile { !it.atDay(1).isAfter(to) }
            .map { month ->
                val start = maxOf(month.atDay(1), from)
                val end = minOf(month.atEndOfMonth(), to)
                val cut = start != month.atDay(1) || end != month.atEndOfMonth()
                val running = !month.atEndOfMonth().isBefore(today) && !end.isBefore(today)
                Span(start, end, partial = cut || running)
            }.toList()

    /**
     * Of the average time from start to completion of [done], the hours inside phases — the sum of each task's phase
     * timings, never more than its own end-to-end — and the rest, between phases. Null when no task has both ends.
     */
    private fun timeSplit(
        done: List<DeliveryTaskRow>,
        timings: List<DeliveryPhaseTiming>,
    ): Pair<Double, Double>? {
        val byTask = timings.groupBy { it.taskId }
        val tasks =
            done.mapNotNull { row ->
                val total = endToEndHours(row) ?: return@mapNotNull null
                val inside =
                    byTask[row.id]
                        .orEmpty()
                        .filter { it.phase != DeliveryPhase.DONE }
                        .mapNotNull(::timingHours)
                        .sum()
                total to minOf(inside, total)
            }
        if (tasks.isEmpty()) return null
        val total = tasks.map { it.first }.average()
        val inside = tasks.map { it.second }.average()
        return inside to (total - inside)
    }

    /** The average hours of each of [phases] over the timings of [done], the longest first; a phase with none is left out. */
    private fun longestPhases(
        done: List<DeliveryTaskRow>,
        timings: List<DeliveryPhaseTiming>,
        phases: List<DeliveryPhase>,
    ): List<PhaseDuration> {
        val ids = done.mapNotNull { it.id }.toSet()
        val own = timings.filter { it.taskId in ids }
        // DONE is where tasks arrive, not a phase they work through.
        return phases
            .filter { it != DeliveryPhase.DONE }
            .mapNotNull { phase ->
                own
                    .filter { it.phase == phase }
                    .mapNotNull(::timingHours)
                    .averageOrNull()
                    ?.let { PhaseDuration(phase.name, it) }
            }.sortedByDescending { it.avgHours }
    }

    private fun endToEndHours(row: DeliveryTaskRow): Double? {
        val start = row.startedAt ?: return null
        val end = row.completedAt ?: return null
        return hoursBetween(start, end).takeIf { it >= 0 }
    }

    private fun timingHours(timing: DeliveryPhaseTiming): Double? {
        val start = timing.startedAt ?: return null
        val end = timing.completedAt ?: return null
        return hoursBetween(start, end).takeIf { it >= 0 }
    }

    private fun List<Double>.averageOrNull(): Double? = if (isEmpty()) null else average()

    private fun hoursBetween(
        start: Instant,
        end: Instant,
    ): Double = Duration.between(start, end).toMinutes() / 60.0
}
