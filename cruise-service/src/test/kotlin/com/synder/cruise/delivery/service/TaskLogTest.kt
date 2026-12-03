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
import org.mockito.Mockito.`when`

private fun anyInstant(): Instant = ArgumentMatchers.any(Instant::class.java) ?: Instant.EPOCH

private fun <T> eqTo(value: T): T = ArgumentMatchers.eq(value) ?: value

class TaskLogTest {
    private val repository = mock(DeliveryTaskRepository::class.java)
    private val taskLog = TaskLog(repository)

    private fun task(): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "s")
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        return task
    }

    @Test
    fun `an append is one statement on the row`() {
        val t = task()

        taskLog.append(t, "line\n")

        verify(repository).appendLog(t.id!!, "line\n")
        assertThat(t.lastActivityAt).isNull()
    }

    @Test
    fun `an append with activity stamps the activity time in the same statement`() {
        val t = task()
        val before = Instant.now()

        taskLog.append(t, "output\n", activity = true)

        val at = t.lastActivityAt!!
        assertThat(at).isAfterOrEqualTo(before)
        verify(repository).appendLogWithActivity(t.id!!, "output\n", at)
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

        taskLog.replace(t, null, LogArchiveReason.PHASE_MOVED_ON, phase = DeliveryPhase.PLAN)
        verify(repository).replaceLog(t.id!!, null, "PLAN", "PHASE_MOVED_ON")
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
    }

    /** A task nobody has saved yet has no row: no log to write to, and its activity time is the insert's to write. */
    @Test
    fun `a task that was never saved has no log to write to, and its activity time changes in memory`() {
        val t = DeliveryTask(issueKey = "ACME-2", summary = "s")
        val at = Instant.parse("2026-10-03T10:15:30Z")

        taskLog.append(t, "created\n")
        taskLog.touch(t, at)

        verifyNoInteractions(repository)
        assertThat(t.lastActivityAt).isEqualTo(at)
        assertThat(taskLog.text(t)).isEmpty()
        assertThat(taskLog.contains(t, "created")).isFalse()
    }

    /** The log is not on the entity: it is read from the row, whole when a session's completion needs it, or only asked about. */
    @Test
    fun `the log is read from its row - whole, or whether it holds a line`() {
        val t = task()
        `when`(repository.logOf(t.id!!)).thenReturn("before\nline\n")
        `when`(repository.logContains(t.id!!, "line")).thenReturn(true)

        assertThat(taskLog.text(t)).isEqualTo("before\nline\n")
        assertThat(taskLog.contains(t, "line")).isTrue()
        assertThat(taskLog.contains(t, "nowhere")).isFalse()
        assertThat(taskLog.text(task())).describedAs("a task with no log").isEmpty()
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
