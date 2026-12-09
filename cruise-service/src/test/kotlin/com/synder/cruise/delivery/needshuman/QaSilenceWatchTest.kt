package com.synder.cruise.delivery.needshuman

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.isQaPhase
import com.synder.cruise.delivery.external.QaAgentActivity
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanFlag
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.needshuman.repository.NeedsHumanFlagRepository
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import com.synder.cruise.delivery.needshuman.service.QaSilenceWatch
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.CardSettings
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

/** A QA agent at work and silent past the project's minutes stops its task, once a silence; Cruise clears it when it is over. */
class QaSilenceWatchTest {
    private val tasks = Mockito.mock(DeliveryTaskRepository::class.java)
    private val activity = QaAgentActivity()
    private val settings = Mockito.mock(DeliverySettingsResolver::class.java)
    private var raised = false

    /** Answers as the real flags do: a flag raised since the agent was last heard once one is raised. */
    private val needsHumanFlagsService: NeedsHumanFlagsService =
        Mockito.mock(NeedsHumanFlagsService::class.java) { invocation ->
            when (invocation.method.name) {
                "raisedSince" -> raised
                "raise" -> true.also { raised = true }
                else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
            }
        }
    private val flagRepository = Mockito.mock(NeedsHumanFlagRepository::class.java)
    private val watch = QaSilenceWatch(tasks, activity, settings, needsHumanFlagsService, flagRepository)
    private val task =
        DeliveryTask(issueKey = "ACME-142", summary = "Refund memo", phase = DeliveryPhase.PREPARATION).also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
        }
    private val detail = "forge-qa has not been heard from for 45 minutes, more than the 30 the project allows. Its last note: checking refunds."

    init {
        Mockito.`when`(settings.getInt(DeliverySettingKeys.QA_AGENT_SILENCE_MINUTES, CardSettings.DEFAULT_QA_SILENCE_MINUTES)).thenReturn(30)
        Mockito.`when`(tasks.findByPhaseIn(DeliveryPhase.entries.filter { it.isQaPhase })).thenReturn(listOf(task))
        Mockito.`when`(tasks.findAllById(setOf(task.id!!))).thenReturn(listOf(task))
        Mockito.`when`(flagRepository.findByReasonAndClearedAtIsNull(NeedsHumanReason.QA_AGENT_SILENT)).thenReturn(emptyList())
        activity.heard(task.id!!, DeliveryPhase.PREPARATION, "forge-qa", "checking refunds")
    }

    private val later = Instant.now().plus(Duration.ofMinutes(45))

    @Test
    fun `an agent silent past the project's minutes stops the task with its last note, and once a silence`() {
        watch.sweep(later)
        watch.sweep(later.plusSeconds(120))

        verify(needsHumanFlagsService, Mockito.times(1)).raise(task, NeedsHumanReason.QA_AGENT_SILENT, detail, "forge-qa", null, null, false)
    }

    @Test
    fun `a silence flag clears when the agent is heard again or the task is handed to people`() {
        val flag =
            NeedsHumanFlag(task.id!!, NeedsHumanReason.QA_AGENT_SILENT, detail, "forge-qa").also {
                it.createdAt =
                    Instant.now().minusSeconds(600)
            }
        Mockito.`when`(flagRepository.findByReasonAndClearedAtIsNull(NeedsHumanReason.QA_AGENT_SILENT)).thenReturn(listOf(flag))

        watch.sweep()
        verify(needsHumanFlagsService).clearByCruise(task, NeedsHumanReason.QA_AGENT_SILENT, "the QA agent was heard from again")

        task.qaHandedOverAt = Instant.now()
        watch.sweep()
        verify(needsHumanFlagsService).clearByCruise(task, NeedsHumanReason.QA_AGENT_SILENT, "the QA agent no longer works on the task")
        verify(needsHumanFlagsService, never()).raise(task, NeedsHumanReason.QA_AGENT_SILENT, detail, "forge-qa", null, null, false)
        verify(tasks, never()).findById(task.id!!)
    }
}
