package com.synder.cruise.delivery.service

/** Runs an accepted start's preparation off the caller's thread ([PhaseStartPool]; in place in a test). */
fun interface PhaseStartRunner {
    fun submit(work: Runnable)

    /** [count] workers are still at the work of starts given up on ([PhaseStarts.expire]): each holds a thread but no slot. */
    fun stranded(count: Int) {}

    /** Whether the portal is shutting down: a worker cut short leaves its task to the startup reconciler. */
    val shuttingDown: Boolean get() = false
}
