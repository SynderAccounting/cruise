package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LogArchiveReason
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

private fun anyInstant(): Instant = ArgumentMatchers.any(Instant::class.java) ?: Instant.EPOCH

private fun <T> eqTo(value: T): T = ArgumentMatchers.eq(value) ?: value

class TaskLogTest {
    private val repository = mock(DeliveryTaskRepository::class.java)
    private val taskLog = TaskLog(repository)

    private fun task(log: String? = "before\n"): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "s", logOutput = log)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        return task
    }

    @Test
    fun `an append is one statement on the row, and the entity reads what it wrote`() {
        val t = task()

        taskLog.append(t, "line\n")

        verify(repository).appendLog(t.id!!, "line\n")
        assertThat(t.logOutput).isEqualTo("before\nline\n")
        assertThat(t.lastActivityAt).isNull()
    }

    @Test
    fun `an append to an empty log starts it`() {
        val t = task(log = null)

        taskLog.append(t, "first\n")

        verify(repository).appendLog(t.id!!, "first\n")
        assertThat(t.logOutput).isEqualTo("first\n")
    }

    @Test
    fun `an append with activity stamps the activity time in the same statement`() {
        val t = task()
        val before = Instant.now()

        taskLog.append(t, "output\n", activity = true)

        val at = t.lastActivityAt!!
        assertThat(at).isAfterOrEqualTo(before)
        verify(repository).appendLogWithActivity(t.id!!, "output\n", at)
        assertThat(t.logOutput).isEqualTo("before\noutput\n")
    }

    @Test
    fun `an append by id writes the row without loading anything`() {
        val id = UUID.randomUUID()

        taskLog.append(id, "chunk\n")
        taskLog.append(id, "more\n", activity = true)

        verify(repository).appendLog(id, "chunk\n")
        verify(repository).appendLogWithActivity(eqTo(id), eqTo("more\n"), anyInstant())
    }

    @Test
    fun `a replace sets the whole log, and null clears it — archiving the one it replaces as whose and why`() {
        val t = task()

        taskLog.replace(t, "--- FULL REWORK ---\n", LogArchiveReason.FULL_REWORK)
        verify(repository).replaceLog(t.id!!, "--- FULL REWORK ---\n", t.phase.name, "FULL_REWORK")
        assertThat(t.logOutput).isEqualTo("--- FULL REWORK ---\n")

        taskLog.replace(t, null, LogArchiveReason.PHASE_MOVED_ON, phase = DeliveryPhase.PLAN)
        verify(repository).replaceLog(t.id!!, null, "PLAN", "PHASE_MOVED_ON")
        assertThat(t.logOutput).isNull()
    }

    @Test
    fun `a touch moves only the activity time`() {
        val t = task()
        val at = Instant.parse("2026-10-03T10:15:30Z")

        taskLog.touch(t, at)
        taskLog.touch(t.id!!, at.plusSeconds(1))

        verify(repository).touchActivity(t.id!!, at)
        verify(repository).touchActivity(t.id!!, at.plusSeconds(1))
        assertThat(t.lastActivityAt).isEqualTo(at)
        assertThat(t.logOutput).isEqualTo("before\n")
    }

    /** A task nobody has saved yet has no row to update: its first insert writes what the entity holds. */
    @Test
    fun `a task that was never saved only changes in memory`() {
        val t = DeliveryTask(issueKey = "ACME-2", summary = "s")
        val at = Instant.parse("2026-10-03T10:15:30Z")

        taskLog.append(t, "created\n")
        taskLog.touch(t, at)

        verifyNoInteractions(repository)
        assertThat(t.logOutput).isEqualTo("created\n")
        assertThat(t.lastActivityAt).isEqualTo(at)
    }

    /** An offset no log could reach is refused before the database is asked, where `after + 1` would overflow. */
    @Test
    fun `an offset outside a log's reach is refused, and nothing is read`() {
        val id = UUID.randomUUID()

        listOf(-1, Int.MAX_VALUE).forEach { after ->
            assertThatThrownBy { taskLog.since(id, after = after, epoch = 0) }.isInstanceOf(IllegalArgumentException::class.java)
        }
        verifyNoInteractions(repository)
    }
}
