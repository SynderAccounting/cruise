package com.synder.cruise.delivery.service

import java.io.File
import java.util.UUID
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.atomic.AtomicBoolean

data class AgentSession(
    val key: UUID,
    val process: Process,
    val thread: Thread,
    val onDone: ((UUID, Boolean) -> Unit)?,
    val aborting: AtomicBoolean = AtomicBoolean(false),
    /** Post-session cleanup, run once on every ending. */
    val cleanup: CleanupRunner = CleanupRunner(null),
    /** Stops the session at its wall clock (`delivery.session-max-minutes`); null with no limit. */
    val deadline: ScheduledFuture<*>? = null,
    val projectId: UUID? = null,
    /** The managed Gradle home its builds run in ([AgentBuildEnvironment]); null when none. */
    val gradleHome: File? = null,
    /** Whether it runs in the session sandbox, whose PID namespace takes its Gradle daemons down with it. */
    val sandboxed: Boolean = false,
    val orgId: UUID? = null,
    /** Its output on the way to its log ([SessionLogBuffer]); an abort writes what is pending before its own stop. */
    val output: SessionLogBuffer? = null,
)
