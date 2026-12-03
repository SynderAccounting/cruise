package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.mockito.ArgumentMatchers
import org.mockito.Mockito
import org.mockito.invocation.Invocation
import org.mockito.invocation.InvocationOnMock

/**
 * A real [TaskLog] over [tasks] (usually the test's own mocked repository), spied on.
 *
 * Real, because it is what decides the statements; spied, because what a test should assert is what was SENT through it,
 * the statement on the row. A test of code that reads back what it wrote earlier — the de-duplication in
 * [ReviewHandoffService], for one — gives the mock a log to keep ([keepLogsIn]).
 */
internal fun taskLogSpy(tasks: DeliveryTaskRepository = Mockito.mock(DeliveryTaskRepository::class.java)): TaskLog = Mockito.spy(TaskLog(tasks))

/**
 * Makes mocked [tasks] keep each task's log as its row would: what is appended by id is there to read back, whole
 * ([TaskLog.text]) or asked about ([TaskLog.contains]).
 */
internal fun keepLogsIn(tasks: DeliveryTaskRepository) {
    val logs = ConcurrentHashMap<UUID, StringBuilder>()
    val append = { call: InvocationOnMock ->
        logs.getOrPut(call.getArgument(0)) { StringBuilder() }.append(call.getArgument<String>(1))
        1
    }
    val anyId = { ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0) }
    val anyText = { ArgumentMatchers.anyString() ?: "" }
    Mockito
        .lenient()
        .doAnswer(append)
        .`when`(tasks)
        .appendLog(anyId(), anyText())
    Mockito.lenient().doAnswer(append).`when`(tasks).appendLogWithActivity(
        anyId(),
        anyText(),
        ArgumentMatchers.any(Instant::class.java) ?: Instant.EPOCH,
    )
    Mockito
        .lenient()
        .doAnswer { logs[it.getArgument(0)]?.toString() }
        .`when`(tasks)
        .logOf(anyId())
    Mockito
        .lenient()
        .doAnswer { logs[it.getArgument(0)]?.contains(it.getArgument<String>(1)) == true }
        .`when`(tasks)
        .logContains(anyId(), anyText())
}

/** What was appended to [task] through this spy — by that entity, another copy of it, or its id — in call order. */
internal fun TaskLog.appendedTo(task: DeliveryTask): List<String> = callsOn(task, "append").map { it.arguments[1] as String }

/** Everything appended to [task] through this spy, run together: what "the log says …" means now. */
internal fun TaskLog.textAppendedTo(task: DeliveryTask): String = appendedTo(task).joinToString("")

/** The appends to [task] that also stamped its activity time — a session's or an agent's output. */
internal fun TaskLog.activityAppendsTo(task: DeliveryTask): List<String> =
    callsOn(task, "append").filter { it.arguments[2] == true }.map { it.arguments[1] as String }

/** What [task]'s log was replaced with through this spy, in call order; null is a wipe. */
internal fun TaskLog.replacementsOf(task: DeliveryTask): List<String?> = callsOn(task, "replace").map { it.arguments[1] as String? }

/** The activity times set on [task] through this spy's touch, in call order. */
internal fun TaskLog.touchesOf(task: DeliveryTask): List<Instant> = callsOn(task, "touch").map { it.arguments[1] as Instant }

private fun TaskLog.callsOn(
    task: DeliveryTask,
    method: String,
): List<Invocation> = Mockito.mockingDetails(this).invocations.filter { it.method.name == method && concerns(it.arguments[0], task) }

private fun concerns(
    target: Any?,
    task: DeliveryTask,
): Boolean = target === task || (task.id != null && (target == task.id || (target as? DeliveryTask)?.id == task.id))
