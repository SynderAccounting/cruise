package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class DeliveryTaskWriterTest {
    private val repository = mock(DeliveryTaskRepository::class.java)
    private val transactions = RecordedTransactions()
    private val writer = DeliveryTaskWriter(repository, transactions)

    /** A task in the database, as the writer reads it: under its row lock. */
    private fun stored(): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-1", summary = "s")
        giveId(task)
        `when`(repository.findByIdForUpdate(task.id!!)).thenReturn(task)
        return task
    }

    private fun giveId(task: DeliveryTask) =
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())

    @Test
    fun `a new task is stored, completed with what needs its id in the same transaction, and comes back`() {
        val task = DeliveryTask(issueKey = "ACME-2", summary = "s")
        `when`(repository.save(task)).thenAnswer {
            giveId(task)
            task
        }
        val seen = mutableListOf<String>()

        val created =
            writer.create(task) {
                seen += transactions.events
                it.repoTargets.add(DeliveryRepoTarget(taskId = it.id!!, repo = "core", branch = "ACME-2-s"))
            }

        assertThat(created).isSameAs(task)
        assertThat(created.repoTargets.map { it.repo }).containsExactly("core")
        assertThat(seen).describedAs("completed inside the transaction that stores it").containsExactly("begin")
        assertThat(transactions.events).containsExactly("begin", "commit")
    }

    @Test
    fun `a task that is stored already is not created again`() {
        val task = stored()

        assertThatThrownBy { writer.create(task) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("ACME-1")
        verify(repository, never()).save(task)
    }

    @Test
    fun `the change runs on the task as it is loaded now, in a transaction of its own, and its answer comes back`() {
        val task = stored()
        val seen = mutableListOf<String>()

        val answer =
            writer.update(task.id!!) {
                seen += transactions.events
                it.jiraStatus = "In Review"
                "done"
            }

        assertThat(answer).isEqualTo("done")
        assertThat(task.jiraStatus).isEqualTo("In Review")
        assertThat(seen).describedAs("loaded and changed inside the transaction, not before it").containsExactly("begin")
        assertThat(transactions.events).containsExactly("begin", "commit")
    }

    /** A plain read would let a second writer load the same row meanwhile, and the later commit undo the earlier one. */
    @Test
    fun `the task is read under its row lock, never by a plain read`() {
        val task = stored()

        writer.update(task.id!!) { it.jiraStatus = "In Review" }

        verify(repository).findByIdForUpdate(task.id!!)
        verify(repository, never()).findById(task.id!!)
        assertThat(task.jiraStatus).isEqualTo("In Review")
    }

    @Test
    fun `a task that is gone runs nothing and answers null`() {
        val id = UUID.randomUUID()
        `when`(repository.findByIdForUpdate(id)).thenReturn(null)
        var ran = false

        val answer = writer.update(id) { ran = true }

        assertThat(answer).isNull()
        assertThat(ran).isFalse()
    }

    @Test
    fun `a change that throws rolls its transaction back and the caller hears why`() {
        val task = stored()

        assertThatThrownBy { writer.update(task.id!!) { throw IllegalStateException("not in this phase") } }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("not in this phase")
        assertThat(transactions.events).containsExactly("begin", "rollback")
    }
}
