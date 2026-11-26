package com.synder.cruise.dashboard.dto

import java.time.LocalDate

/** A month or a week of a period: the tasks started and done in it, both days included. */
data class OverTimeBucket(
    val from: LocalDate,
    val to: LocalDate,
    val started: Int,
    val done: Int,
    /** Average hours from start to completion of the tasks done in it; null when none was. */
    val avgHours: Double?,
    /** Whether the period cuts it or it is still going — drawn lighter: its numbers are not a whole month's or week's. */
    val partial: Boolean,
)
