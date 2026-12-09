package com.synder.cruise.delivery.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.Mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.quartz.JobKey
import org.quartz.Scheduler
import org.quartz.SimpleTrigger
import org.quartz.Trigger
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

@ExtendWith(MockitoExtension::class)
class DeliveryScheduleManagerTest {
    @Mock lateinit var scheduler: Scheduler

    @Mock lateinit var resolver: DeliverySettingsResolver

    private fun manager() = DeliveryScheduleManager(scheduler, resolver)

    @Test
    fun `intervalFor jira sync returns the stored value`() {
        `when`(resolver.getString(DeliverySettingKeys.JIRA_SYNC_INTERVAL_MS, "")).thenReturn("123456")
        assertEquals(123456L, manager().intervalFor(DeliverySettingKeys.JIRA_SYNC_INTERVAL_MS))
    }

    @Test
    fun `intervalFor queue poll returns the stored value`() {
        `when`(resolver.getString(DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS, "")).thenReturn(" 17777 ")
        assertEquals(17777L, manager().intervalFor(DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS))
    }

    @Test
    fun `buildTrigger produces a SimpleTrigger repeating forever at the given interval`() {
        val trigger = manager().buildTrigger(JobKey.jobKey("any", "delivery"), 5000L)
        val simple = assertInstanceOf(SimpleTrigger::class.java, trigger)
        assertEquals(5000L, simple.repeatInterval)
        assertEquals(SimpleTrigger.REPEAT_INDEFINITELY, simple.repeatCount)
        assertEquals(SimpleTrigger.MISFIRE_INSTRUCTION_RESCHEDULE_NEXT_WITH_REMAINING_COUNT, simple.misfireInstruction)
    }

    /** Saved, −1 or 0 was committed and then stopped the next start: Quartz refuses the trigger, and Spring Boot the start. */
    @Test
    fun `an interval that is no positive number is refused for each interval key`() {
        assertEquals(5, DeliveryScheduleManager.INTERVAL_KEYS.size)
        for (key in DeliveryScheduleManager.INTERVAL_KEYS) {
            for (value in listOf("-1", "0", "soon", "1.5", "1", "9999", "86400001")) {
                val refusal = assertThrows(ResponseStatusException::class.java, { manager().validate(key, value) }, "$key = $value")
                assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, refusal.statusCode)
            }
        }
        assertEquals(
            "delivery.jira-sync-interval-ms takes a whole number of milliseconds from 60000 (60 seconds) to 86400000 (a day), not \"-1\"",
            assertThrows(ResponseStatusException::class.java) { manager().validate(DeliverySettingKeys.JIRA_SYNC_INTERVAL_MS, "-1") }.reason,
        )
    }

    /** From a minute to a day — the queue, polled every 30 seconds by default, from ten seconds. Empty runs the job at its default. */
    @Test
    fun `an interval in its range is stored trimmed, an empty one as it is, any other setting untouched`() {
        for (key in DeliveryScheduleManager.INTERVAL_KEYS) {
            assertEquals("60000", manager().validate(key, " 60000 "), key)
            assertEquals("86400000", manager().validate(key, "86400000"), key)
            assertEquals("", manager().validate(key, ""), key)
        }
        assertEquals("10000", manager().validate(DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS, "10000"))
        assertThrows(ResponseStatusException::class.java) { manager().validate(DeliverySettingKeys.REVIEW_CHECK_INTERVAL_MS, "59999") }
        assertEquals("-1", manager().validate(DeliverySettingKeys.MAX_TURNS_PER_PHASE, "-1"))
    }

    /** A bad interval stored by SQL, or by an older portal, is logged and its job runs at the default: the portal still starts. */
    @Test
    fun `a stored interval that is no interval starts its job at the default`() {
        val stored =
            mapOf(
                DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS to "-1",
                DeliverySettingKeys.REVIEW_CHECK_INTERVAL_MS to "0",
                DeliverySettingKeys.JIRA_SYNC_INTERVAL_MS to "soon",
                DeliverySettingKeys.PHASE_WATCHDOG_INTERVAL_MS to "1",
                DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS to "",
            )
        stored.forEach { (key, value) -> `when`(resolver.getString(key, "")).thenReturn(value) }

        manager().start()

        val triggers = ArgumentCaptor.forClass(Trigger::class.java)
        verify(scheduler, times(6)).scheduleJob(triggers.capture())
        assertEquals(
            mapOf(
                "queue-poll" to DeliveryScheduleManager.QUEUE_DEFAULT_INTERVAL_MS,
                "review-monitor" to DeliveryScheduleManager.REVIEW_DEFAULT_INTERVAL_MS,
                "source-sync" to DeliveryScheduleManager.JIRA_SYNC_DEFAULT_INTERVAL_MS,
                "phase-watchdog" to DeliveryScheduleManager.WATCHDOG_DEFAULT_INTERVAL_MS,
                "repo-refresh" to DeliveryScheduleManager.REPO_REFRESH_DEFAULT_INTERVAL_MS,
                "task-channel-status" to DeliveryScheduleManager.TASK_CHANNEL_STATUS_INTERVAL_MS,
            ),
            triggers.allValues.associate { it.key.name to (it as SimpleTrigger).repeatInterval },
        )
    }
}
