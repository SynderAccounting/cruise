package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import java.time.Instant
import org.mockito.Mockito
import org.mockito.invocation.Invocation

/**
 * A real [TaskLog] over [tasks] (usually the test's own mocked repository), spied on.
 *
 * Real, because the entity has to read what was written: code later in the same flow does — the de-duplication in
 * [ReviewHandoffService], for one. Spied, because what a test should assert is what was SENT through it, the statement
 * on the row, rather than what the entity happens to hold.
 */
internal fun taskLogSpy(tasks: DeliveryTaskRepository = Mockito.mock(DeliveryTaskRepository::class.java)): TaskLog = Mockito.spy(TaskLog(tasks))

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
