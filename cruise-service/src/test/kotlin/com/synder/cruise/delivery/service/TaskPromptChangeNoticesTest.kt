package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.snapshot.TaskPromptsChanged
import com.synder.cruise.delivery.snapshot.domain.SnapshotReason
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

/**
 * A task's owner is told when the prompt text its next session starts from changes (second security review, 3A): the
 * session runs that text, with a shell, under the owner's GitHub token.
 */
class TaskPromptChangeNoticesTest {
    private val tasks = mock(DeliveryTaskRepository::class.java)
    private val taskLog = taskLogSpy(tasks)
    private val notifier = mock(NotifierService::class.java)
    private val telling = TaskPromptChangeNotices(tasks, portalUsers("dev@acme.example", "lena@acme.example"), taskLog, notifier)

    private val task =
        DeliveryTask(issueKey = "ACME-9", phases = "IMPLEMENT", phase = DeliveryPhase.IMPLEMENT, operatorEmail = "dev@acme.example").also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
            `when`(tasks.findById(it.id!!)).thenReturn(Optional.of(it))
        }

    private fun changed(
        by: String?,
        reason: SnapshotReason = SnapshotReason.EDIT,
    ) = TaskPromptsChanged(task.id!!, 3, reason, by, listOf("IMPLEMENT", "REVIEW"))

    @Test
    fun `a change by somebody else is a line in the task's log and a message to its owner`() {
        telling.on(changed("lena@acme.example"))

        assertThat(taskLog.textAppendedTo(task))
            .contains("--- PROMPT CHANGED: lena@acme.example changed this task's Implement, Review prompt (the task's settings v3) ---")
        verify(notifier).notify(
            NotificationEvent(EventType.PROMPT_CHANGED, task, mapOf("what" to "lena@acme.example changed this task's Implement, Review prompt")),
        )
    }

    @Test
    fun `the owner's own change is logged, and nobody is messaged`() {
        telling.on(changed("DEV@acme.example", SnapshotReason.USE_PROJECT))

        assertThat(taskLog.textAppendedTo(task)).contains("DEV@acme.example gave this task its project's Implement, Review prompt")
        verifyNoInteractions(notifier)
    }

    @Test
    fun `a project save applied to the task says so`() {
        telling.on(changed("lena@acme.example", SnapshotReason.PROJECT_APPLIED))

        assertThat(taskLog.textAppendedTo(task)).contains("lena@acme.example applied the project's Implement, Review prompt to this task")
    }
}
