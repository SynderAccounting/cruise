package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

/** Kotlin-safe wrapper: ArgumentMatchers.any() returns null in Java interop but Mockito intercepts the call. */
private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

@ExtendWith(MockitoExtension::class)
class DeliveryQueueServiceTest {
    @Mock
    lateinit var taskRepository: DeliveryTaskRepository

    @Mock
    lateinit var deliveryService: DeliveryService

    @Mock
    lateinit var agentSessionManager: AgentSessionManager

    @Mock
    lateinit var deliverySettingsResolver: DeliverySettingsResolver

    private lateinit var deliveryQueueService: DeliveryQueueService

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    @BeforeEach
    fun setUp() {
        deliveryQueueService =
            DeliveryQueueService(taskRepository, deliveryService, agentSessionManager, deliverySettingsResolver, taskLog, taskWriter(taskRepository))
    }

    /** Queued PENDING task with [repos] repo targets; the id is set via reflection (BaseEntity.id is val). */
    private fun queuedTask(
        issueKey: String = "ACME-42",
        repos: List<String> = listOf("backend"),
    ): DeliveryTask {
        val task =
            DeliveryTask(
                issueKey = issueKey,
                phase = DeliveryPhase.RESEARCH,
                phaseStatus = PhaseStatus.PENDING,
                queued = true,
                queuedAt = Instant.now(),
            )
        val idField = BaseEntity::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(task, UUID.randomUUID())
        repos.forEach { repo ->
            task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = repo, branch = "$issueKey-AI"))
        }
        return task
    }

    private fun aSlotIsFree() {
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
    }

    @Test
    fun `processQueue dispatches when active sessions is below max-concurrent-sessions`() {
        val task = queuedTask()

        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(2)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(3)
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(task))

        deliveryQueueService.processQueue()

        verify(deliveryService).startPhase(task.id!!)
        // Every 30 s: the queued tasks are what is loaded, not every task with its whole log.
        verify(taskRepository, never()).findAll()
        // A task the gate lets start — every task of the seed organization but an archived project's or a paused subscription's —
        // starts as it always did, and its log hears nothing of the queue.
        assertTrue(taskLog.appendedTo(task).isEmpty())
    }

    @Test
    fun `the oldest queued task that is waiting to start goes first`() {
        val older = queuedTask("ACME-1").apply { queuedAt = Instant.now().minusSeconds(600) }
        val newer = queuedTask("ACME-2")
        val running = queuedTask("ACME-3").apply { phaseStatus = PhaseStatus.RUNNING }.apply { queuedAt = Instant.now().minusSeconds(900) }
        aSlotIsFree()
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(newer, running, older))

        deliveryQueueService.processQueue()

        verify(deliveryService).startPhase(older.id!!)
        verify(deliveryService, never()).startPhase(newer.id!!)
        verify(deliveryService, never()).startPhase(running.id!!)
    }

    /**
     * The local-session gate: a task whose start it would refuse is not taken — not started, not counted as a
     * failed start, left queued as it was — and the next one that may start goes instead.
     */
    @Test
    fun `a task the local-session gate refuses stays queued, uncounted, and the next one starts`() {
        val refused = queuedTask("ACME-1").apply { queuedAt = Instant.now().minusSeconds(600) }
        val next = queuedTask("ACME-2")
        aSlotIsFree()
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(next, refused))
        `when`(deliveryService.localStartRefusal(refused)).thenReturn("Sessions of Acme do not run on this server")

        deliveryQueueService.processQueue()
        deliveryQueueService.processQueue()

        verify(deliveryService, never()).startPhase(refused.id!!)
        verify(deliveryService, times(2)).startPhase(next.id!!)
        assertTrue(refused.queued)
        assertEquals(0, refused.queueStartFailures)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    /** A held task's log says why — once per reason, and again when the reason changes. */
    @Test
    fun `a held task's log says why once per reason, and again when the reason changes`() {
        val held = queuedTask("ACME-1")
        aSlotIsFree()
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(held))
        `when`(deliveryService.localStartRefusal(held)).thenReturn("Sessions of Acme do not run on this server")

        deliveryQueueService.processQueue()
        deliveryQueueService.processQueue()
        `when`(deliveryService.localStartRefusal(held)).thenReturn("Web is archived: none of its work runs on this server")
        deliveryQueueService.processQueue()

        assertEquals(
            listOf(
                "\n--- Queued, not started: Sessions of Acme do not run on this server ---\n",
                "\n--- Queued, not started: Web is archived: none of its work runs on this server ---\n",
            ),
            taskLog.appendedTo(held),
        )
    }

    /**
     * A pass runs as one project ([forgetLeft]'s doc): a held task of another project must survive it, whatever this
     * pass's own queue looks like. Without the `hold.projectId == project` guard, project A's pass — seeing none of
     * its own tasks queued any more — would forget every hold in the map, project B's included, and B's task would be
     * told its unchanged reason a second time instead of staying quiet about it.
     */
    @Test
    fun `a pass of one project forgets only that project's holds, not another project's`() {
        val projectA = Tenant(UUID.randomUUID(), UUID.randomUUID())
        val projectB = Tenant(UUID.randomUUID(), UUID.randomUUID())
        val taskA = queuedTask("AIS-A").apply { projectId = projectA.projectId }
        val taskB = queuedTask("AIS-B").apply { projectId = projectB.projectId }
        aSlotIsFree()
        `when`(deliveryService.localStartRefusal(taskA)).thenReturn("Sessions of A do not run on this server")
        `when`(deliveryService.localStartRefusal(taskB)).thenReturn("Sessions of B do not run on this server")

        // Pass 1: project A holds taskA.
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(taskA))
        TenantContext.run(projectA) { deliveryQueueService.processQueue() }
        // Pass 2: project B holds taskB.
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(taskB))
        TenantContext.run(projectB) { deliveryQueueService.processQueue() }
        // Pass 3: project A's own queue is empty now (taskA left it) — must prune only A's hold, not B's.
        `when`(taskRepository.findByQueuedTrue()).thenReturn(emptyList())
        TenantContext.run(projectA) { deliveryQueueService.processQueue() }
        // Pass 4: taskB comes back with the SAME reason. If its hold survived pass 3, this logs nothing new.
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(taskB))
        TenantContext.run(projectB) { deliveryQueueService.processQueue() }

        assertEquals(1, taskLog.appendedTo(taskB).size, "project A's pass must not have forgotten project B's hold")
    }

    /** A task that left the queue — started, dequeued, deleted — is forgotten: back in the queue, it is told its reason again. */
    @Test
    fun `a task that left the queue is told its reason again when it comes back`() {
        val held = queuedTask("ACME-1")
        aSlotIsFree()
        `when`(deliveryService.localStartRefusal(held)).thenReturn("Sessions of Acme do not run on this server")
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(held))
        deliveryQueueService.processQueue()
        `when`(taskRepository.findByQueuedTrue()).thenReturn(emptyList())
        deliveryQueueService.processQueue()
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(held))

        deliveryQueueService.processQueue()

        assertEquals(2, taskLog.appendedTo(held).size)
    }

    /** Enqueue of a task the queue would never start is a 409 with the gate's sentence, and queues nothing. */
    @Test
    fun `enqueue by hand refuses a task the queue would never start, and queues nothing`() {
        val task = queuedTask().apply { queued = false }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliveryService.enqueueRefusal(task)).thenReturn("Sessions of Acme do not run on this server")

        val refused = assertThrows(LocalSessionRefused::class.java) { deliveryQueueService.enqueueByHand(task.id!!) }

        assertEquals("Sessions of Acme do not run on this server", refused.message)
        assertFalse(task.queued)
    }

    /** A paused or missing Claude subscription is waited for in the queue: Enqueue takes the task, the card says why it waits. */
    @Test
    fun `enqueue by hand takes a task the queue only has to wait for`() {
        val task = queuedTask().apply { queued = false }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        deliveryQueueService.enqueueByHand(task.id!!)

        assertTrue(task.queued)
    }

    /**
     * A phase whose session Claude's limit ended waits ahead of every queued task, with its counters as they
     * were, and is continued — as Retry & continue would — not started afresh, once the gate lets its project run Claude.
     */
    @Test
    fun `a phase that Claude's limit ended goes first, and is continued rather than started again`() {
        val earlier = queuedTask("ACME-1").apply { queuedAt = Instant.now().minusSeconds(600) }
        val limited =
            queuedTask("ACME-2").apply {
                queued = false
                queuedAt = null
                phaseStatus = PhaseStatus.RUNNING
                queueStartFailures = 2
            }

        DeliveryQueueService.waitForSubscription(limited)

        assertEquals(PhaseStatus.PENDING, limited.phaseStatus)
        assertTrue(limited.queued)
        assertEquals(2, limited.queueStartFailures, "no failed start counted")
        aSlotIsFree()
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(earlier, limited))

        deliveryQueueService.processQueue()

        verify(deliveryService).continuePhase(limited.id!!)
        verify(deliveryService, never()).startPhase(anyUuid())
        assertEquals(1, deliveryQueueService.getQueuePosition(limited.id!!))
    }

    /**
     * A start that got as far as writing FAILED and why (a refused hand-over to an external agent, a session that could not
     * start) keeps that. The copy loaded before the start used to be saved back here, PENDING and queued again, so the task
     * was retried every 30 s for good and its card never said FAILED.
     */
    @Test
    fun `a start that failed the phase leaves it failed and out of the queue`() {
        val next = queuedTask()
        val now = queuedTask().apply { phaseStatus = PhaseStatus.FAILED }.apply { queued = false }.apply { queuedAt = null }
        sameId(now, next)
        aSlotIsFree()
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(next))
        `when`(taskRepository.findById(next.id!!)).thenReturn(Optional.of(now))
        `when`(deliveryService.startPhase(next.id!!)).thenThrow(IllegalStateException("HANDOFF TO THE EXTERNAL AGENT FAILED"))

        deliveryQueueService.processQueue()

        assertEquals(PhaseStatus.FAILED, now.phaseStatus)
        assertFalse(now.queued)
        assertEquals(null, now.queuedAt)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    /** Refused before anything was written — a repository not cloned yet: try again later. */
    @Test
    fun `a start refused before it changed anything goes back to the end of the queue`() {
        val next = queuedTask().apply { queuedAt = Instant.now().minusSeconds(600) }
        val now = queuedTask().apply { queuedAt = next.queuedAt }
        sameId(now, next)
        aSlotIsFree()
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(next))
        `when`(taskRepository.findById(next.id!!)).thenReturn(Optional.of(now))
        `when`(deliveryService.startPhase(next.id!!)).thenThrow(IllegalStateException("Repository not initialized: backend"))

        deliveryQueueService.processQueue()

        assertTrue(now.queued)
        assertTrue(now.queuedAt!!.isAfter(next.queuedAt), "behind everything queued meanwhile")
        assertEquals(PhaseStatus.PENDING, now.phaseStatus)
        assertEquals(1, now.queueStartFailures)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    /**
     * Another start took the last free slot between the pass's look and this start: nothing of the task was wrong, and the
     * refusal wrote nothing. It used to count as a failed start, so a task kept waiting on a busy server could give up and
     * fail. It stays queued where it was, uncounted, and starts once a slot is free.
     */
    @Test
    fun `a start refused for want of a free slot stays queued where it was, and counts no failed start`() {
        val next =
            queuedTask().apply {
                queuedAt = Instant.now().minusSeconds(600)
                queueStartFailures = 4
            }
        val queuedAt = next.queuedAt
        aSlotIsFree()
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(next))
        // What a write after the refusal would find: the task as the pass loaded it.
        Mockito.lenient().`when`(taskRepository.findById(next.id!!)).thenReturn(Optional.of(next))
        `when`(deliveryService.startPhase(next.id!!)).thenThrow(NoFreeSessionSlot(2))

        deliveryQueueService.processQueue()

        assertTrue(next.queued)
        assertEquals(queuedAt, next.queuedAt, "its place in the queue")
        assertEquals(PhaseStatus.PENDING, next.phaseStatus)
        assertEquals(4, next.queueStartFailures)
        assertTrue(taskLog.appendedTo(next).isEmpty(), taskLog.textAppendedTo(next))
    }

    /** It used to go back into the queue every 30 s for good, with nothing but a server log line to say so. */
    @Test
    fun `a start that keeps failing leaves the queue after five tries, and the log says why`() {
        val next = queuedTask()
        val now = queuedTask().apply { queueStartFailures = 4 }
        sameId(now, next)
        aSlotIsFree()
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(next))
        `when`(taskRepository.findById(next.id!!)).thenReturn(Optional.of(now))
        `when`(deliveryService.startPhase(next.id!!)).thenThrow(IllegalStateException("Repository not initialized: backend"))

        deliveryQueueService.processQueue()

        assertFalse(now.queued, "out of the queue")
        assertEquals(null, now.queuedAt)
        assertEquals(PhaseStatus.FAILED, now.phaseStatus)
        assertEquals(5, now.queueStartFailures)
        val log = taskLog.textAppendedTo(now)
        assertTrue(log.contains("AUTO-START GAVE UP"), log)
        assertTrue(log.contains("Repository not initialized: backend"), log)
    }

    @Test
    fun `processQueue fails a task with no repo targets instead of re-queueing it forever`() {
        val task = queuedTask(repos = emptyList())

        aSlotIsFree()
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(task))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        deliveryQueueService.processQueue()

        verify(deliveryService, never()).startPhase(anyUuid())
        assertFalse(task.queued, "must not go back into the queue")
        assertEquals(null, task.queuedAt)
        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertTrue(taskLog.textAppendedTo(task).contains(DeliveryQueueService.NO_REPOS_MESSAGE), "reason is visible in the log")
    }

    @Test
    fun `enqueue refuses a task with no repo targets`() {
        val task = queuedTask(repos = emptyList()).apply { queued = false }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        val e = assertThrows(IllegalStateException::class.java) { deliveryQueueService.enqueue(task.id!!) }

        assertEquals(DeliveryQueueService.NO_REPOS_MESSAGE, e.message)
        assertFalse(task.queued)
    }

    @Test
    fun `enqueue gives the task a fresh count of failed starts`() {
        val task =
            queuedTask().apply {
                queued = false
                queueStartFailures = 5
            }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        deliveryQueueService.enqueue(task.id!!)

        assertTrue(task.queued)
        assertEquals(0, task.queueStartFailures)
    }

    @Test
    fun `enqueue accepts a task that has repo targets`() {
        val task = queuedTask().apply { queued = false }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        deliveryQueueService.enqueue(task.id!!)

        assertTrue(task.queued)
        assertNotNull(task.queuedAt)
    }

    @Test
    fun `processQueue returns early when at capacity`() {
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(3)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(3)

        deliveryQueueService.processQueue()

        verify(deliveryService, never()).startPhase(anyUuid())
        verify(taskRepository, never()).findByQueuedTrue()
    }

    /**
     * Session limits: a project whose organization holds as many slots as its own limit allows starts none of its
     * tasks that would run here, and says nothing of them — as with every slot of the server in use — while the server
     * still has slots another organization may take.
     */
    @Test
    fun `an organization at its own limit starts none of its tasks that would run here, silently`() {
        val task = queuedTask()
        aSlotIsFree()
        `when`(agentSessionManager.organizationFull()).thenReturn(true)
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(task))
        `when`(deliveryService.runsHere(task)).thenReturn(true)

        deliveryQueueService.processQueue()

        verify(deliveryService, never()).startPhase(anyUuid())
        verify(deliveryService, never()).localStartRefusal(anyOfType(DeliveryTask::class.java))
        assertTrue(task.queued)
        assertEquals(0, task.queueStartFailures)
        assertTrue(taskLog.appendedTo(task).isEmpty())
    }

    /** A task whose phase goes to an external agent takes no slot here: its organization's limit does not hold it back. */
    @Test
    fun `an organization at its own limit still starts a task bound for an external agent`() {
        val local = queuedTask("ACME-1").apply { queuedAt = Instant.now().minusSeconds(600) }
        val external = queuedTask("ACME-2")
        aSlotIsFree()
        `when`(agentSessionManager.organizationFull()).thenReturn(true)
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(local, external))
        `when`(deliveryService.runsHere(local)).thenReturn(true)
        `when`(deliveryService.runsHere(external)).thenReturn(false)

        deliveryQueueService.processQueue()

        verify(deliveryService).startPhase(external.id!!)
        verify(deliveryService, never()).startPhase(local.id!!)
        assertTrue(taskLog.appendedTo(local).isEmpty())
    }

    @Test
    fun `the queue position counts only queued tasks, oldest first`() {
        val older = queuedTask("ACME-1").apply { queuedAt = Instant.now().minusSeconds(600) }
        val newer = queuedTask("ACME-2")
        `when`(taskRepository.findByQueuedTrue()).thenReturn(listOf(newer, older))

        assertEquals(2, deliveryQueueService.getQueuePosition(newer.id!!))
        assertEquals(null, deliveryQueueService.getQueuePosition(UUID.randomUUID()))
        verify(taskRepository, never()).findAll()
    }

    /** Gives [copy] the id of [of]: two copies of one task, loaded at different moments. */
    private fun sameId(
        copy: DeliveryTask,
        of: DeliveryTask,
    ) {
        val idField = BaseEntity::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(copy, of.id)
    }
}
