package com.synder.cruise.dashboard.dto

/** How a period is cut into [OverTimeBucket]s: by month, or — for up to two months — by week. */
enum class OverTimeUnit {
    MONTH,
    WEEK,
}
