package com.synder.cruise.security.service

import java.time.Duration
import java.util.Date
import org.quartz.JobBuilder
import org.quartz.JobKey
import org.quartz.Scheduler
import org.quartz.SimpleScheduleBuilder
import org.quartz.TriggerBuilder
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/** Puts [EmailTokenSweepJob] on the portal's Quartz scheduler once the portal is up: every day, the first a while after the start. */
@Component
class EmailTokenSweepSchedule(
    private val scheduler: Scheduler,
) {
    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        val job =
            JobBuilder
                .newJob(EmailTokenSweepJob::class.java)
                .withIdentity(JOB_KEY)
                .storeDurably()
                .build()
        val trigger =
            TriggerBuilder
                .newTrigger()
                .withIdentity(JOB_KEY.name, JOB_KEY.group)
                .forJob(JOB_KEY)
                .startAt(Date(System.currentTimeMillis() + FIRST_RUN_AFTER.toMillis()))
                .withSchedule(
                    SimpleScheduleBuilder
                        .simpleSchedule()
                        .withIntervalInMilliseconds(EVERY.toMillis())
                        .repeatForever()
                        .withMisfireHandlingInstructionNextWithRemainingCount(),
                ).build()
        scheduler.addJob(job, true)
        if (scheduler.checkExists(trigger.key)) scheduler.rescheduleJob(trigger.key, trigger) else scheduler.scheduleJob(trigger)
    }

    companion object {
        val JOB_KEY: JobKey = JobKey.jobKey("email-token-sweep", "platform")
        val EVERY: Duration = Duration.ofDays(1)
        private val FIRST_RUN_AFTER: Duration = Duration.ofMinutes(15)
    }
}
