package com.synder.cruise.dashboard.dto

/**
 * The Dashboard's "now": what runs, waits and failed, and the tasks a person has to act on. Read from the unfinished tasks'
 * own columns only, so it answers before anything slower on the page — the connections, the period's numbers.
 */
data class DashboardNow(
    val running: Int,
    /** Tasks that wait for a person and have not failed: an approval, people testing, a GitHub issue gone. */
    val waitingForPerson: Int,
    val queued: Int,
    val failed: Int,
    /** Unfinished tasks no phase of which has started and that wait in no queue. */
    val notStarted: Int,
    /** Every task that needs a person — those of [waitingForPerson] and the failed ones —, the longest-waiting first. */
    val waiting: List<WaitingTask>,
)
