package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class PhaseTimelineTest {
    private val repository = mock(DeliveryTaskRepository::class.java)
    private val taskLog = taskLogSpy(repository)
    private val timeline = PhaseTimeline(taskWriter(repository), taskLog)
    private val earlier = Instant.parse("2026-09-01T09:00:00Z")

    private fun task(phase: DeliveryPhase): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "s", phase = phase)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        return task
    }

    @Test
    fun `a session in Preparation before Start QA does not make testing look begun`() {
        val t = task(DeliveryPhase.PREPARATION)

        timeline.stampStarted(t)
        timeline.stampCompleted(t)

        assertThat(t.phaseTimings).isEmpty()
        assertThat(taskLog.touchesOf(t)).hasSize(1)
    }

    /** The idle watchdog reads the row, so the stamp cannot wait for whoever saves the task next. */
    @Test
    fun `a start stamps the activity time on the row at once`() {
        val t = task(DeliveryPhase.IMPLEMENT)

        timeline.stampStarted(t)

        val at = taskLog.touchesOf(t).single()
        verify(repository).touchActivity(t.id!!, at)
        assertThat(t.phaseTimings.single().startedAt).isEqualTo(at)
    }

    @Test
    fun `a session while testing runs leaves the testing clock as the QA flow set it`() {
        val t = task(DeliveryPhase.TESTING)
        t.phaseTimings.add(DeliveryPhaseTiming(taskId = t.id!!, phase = DeliveryPhase.TESTING, startedAt = earlier))

        timeline.stampStarted(t)
        timeline.stampCompleted(t)

        val testing = t.phaseTimings.single()
        assertThat(testing.startedAt).isEqualTo(earlier)
        assertThat(testing.completedAt).isNull()
    }

    @Test
    fun `a round in Review still restarts the Review clock`() {
        val t = task(DeliveryPhase.REVIEW)
        t.phaseTimings.add(DeliveryPhaseTiming(taskId = t.id!!, phase = DeliveryPhase.REVIEW, startedAt = earlier, completedAt = earlier))

        timeline.stampStarted(t)

        val review = t.phaseTimings.single()
        assertThat(review.startedAt).isAfter(earlier)
        assertThat(review.completedAt).isNull()

        timeline.stampCompleted(t)

        assertThat(review.completedAt).isNotNull()
    }
}
