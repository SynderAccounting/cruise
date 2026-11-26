package com.synder.cruise.dashboard.dto

import java.time.LocalDate

/** The Dashboard's "Over time": the tasks of a period, by month or by week, and where their time went. */
data class DashboardOverTime(
    /** The period, both days included, in UTC — [to] is never later than today. */
    val from: LocalDate,
    val to: LocalDate,
    val unit: OverTimeUnit,
    val buckets: List<OverTimeBucket>,
    val started: Int,
    val done: Int,
    /** Average hours from a task's start to its completion, over the tasks done in the period. Null when none was. */
    val avgHours: Double?,
    /** Of [avgHours]: the hours inside phases on average, by the phases' timings, and the rest — between them. */
    val insideHours: Double?,
    val betweenHours: Double?,
    /** The phases of the tasks done in the period, the longest on average first; a phase with no timing is left out. */
    val longestPhases: List<PhaseDuration>,
)
