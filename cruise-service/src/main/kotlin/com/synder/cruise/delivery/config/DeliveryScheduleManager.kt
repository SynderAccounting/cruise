package com.synder.cruise.delivery.config

import com.synder.cruise.delivery.config.jobs.PhaseWatchdogJob
import com.synder.cruise.delivery.config.jobs.QueueJob
import com.synder.cruise.delivery.config.jobs.RepoRefreshJob
import com.synder.cruise.delivery.config.jobs.ReviewMonitorJob
import com.synder.cruise.delivery.config.jobs.SourceSyncJob
import com.synder.cruise.delivery.config.jobs.TaskChannelStatusJob
import com.synder.cruise.settings.service.SettingValidator
import java.util.Date
import mu.KotlinLogging
import org.quartz.Job
import org.quartz.JobBuilder
import org.quartz.JobDetail
import org.quartz.JobKey
import org.quartz.Scheduler
import org.quartz.SimpleScheduleBuilder
import org.quartz.Trigger
import org.quartz.TriggerBuilder
import org.quartz.TriggerKey
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException

private val logger = KotlinLogging.logger {}

/**
 * Registers and schedules the delivery background jobs against the (RAM-backed) Quartz
 * [Scheduler] that Spring Boot autoconfigures.
 *
 * Intervals are read from [DeliverySettingsResolver] so they can be tuned at runtime; calling
 * [reschedule] with one of the interval setting keys rebuilds that job's trigger with the new
 * value (used by the settings layer in a later task).
 *
 * Also the check an interval passes before it is stored ([validate]): Quartz refuses a negative or zero interval, and a
 * job that cannot be scheduled stops the portal from starting. One stored anyway — by SQL, or by an older portal that did
 * not check it — runs its job at the default instead ([intervalFor]).
 */
@Component
class DeliveryScheduleManager(
    private val scheduler: Scheduler,
    private val resolver: DeliverySettingsResolver,
) : SettingValidator {
    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        schedule(QUEUE_JOB_KEY, QueueJob::class.java, DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS, QUEUE_INITIAL_DELAY_MS)
        schedule(
            REVIEW_JOB_KEY,
            ReviewMonitorJob::class.java,
            DeliverySettingKeys.REVIEW_CHECK_INTERVAL_MS,
            REVIEW_INITIAL_DELAY_MS,
        )
        schedule(
            SOURCE_SYNC_JOB_KEY,
            SourceSyncJob::class.java,
            DeliverySettingKeys.JIRA_SYNC_INTERVAL_MS,
            SOURCE_SYNC_INITIAL_DELAY_MS,
        )
        schedule(
            WATCHDOG_JOB_KEY,
            PhaseWatchdogJob::class.java,
            DeliverySettingKeys.PHASE_WATCHDOG_INTERVAL_MS,
            WATCHDOG_INITIAL_DELAY_MS,
        )
        schedule(
            REPO_REFRESH_JOB_KEY,
            RepoRefreshJob::class.java,
            DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS,
            REPO_REFRESH_INITIAL_DELAY_MS,
        )
        // Not a setting: the status in a task's channel is promised within a minute of a change.
        scheduleEvery(
            TASK_CHANNEL_STATUS_JOB_KEY,
            TaskChannelStatusJob::class.java,
            TASK_CHANNEL_STATUS_INTERVAL_MS,
            TASK_CHANNEL_STATUS_INITIAL_DELAY_MS,
        )
        logger.info { "Delivery Quartz jobs scheduled (queue, review-monitor, jira-sync, phase-watchdog, repo-refresh, task-channel-status)" }
    }

    /**
     * The interval (ms) [settingKey]'s job runs at: its setting, or the default while none is set. A stored value that is
     * no interval ([isInterval]) is logged as an ERROR and the default runs instead: it never stops the portal from
     * starting, nor a save from rescheduling the job.
     */
    fun intervalFor(settingKey: String): Long {
        val default = defaultIntervalFor(settingKey)
        val stored = resolver.getString(settingKey, "").trim()
        if (stored.isEmpty()) return default
        if (isInterval(settingKey, stored)) return stored.toLong()
        logger.error {
            "Setting $settingKey is stored as \"${stored.take(MAX_ECHOED)}\", not ${accepted(settingKey)}: " +
                "its job runs every $default ms, the default, until the setting is fixed"
        }
        return default
    }

    /**
     * Settings' check on an interval before it is stored: [accepted], trimmed — or empty, which runs the job at its
     * default. Anything else is refused (422), naming what is accepted. Any other setting is returned as it is.
     */
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key !in INTERVAL_KEYS) return value
        val trimmed = value.trim()
        if (trimmed.isNotEmpty() && !isInterval(key, trimmed)) {
            throw ResponseStatusException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "$key takes ${accepted(key)}, not \"${trimmed.take(MAX_ECHOED)}\"",
            )
        }
        return trimmed
    }

    /** Whether [value] is an interval [settingKey]'s job may run at: a whole number of milliseconds in its range. */
    private fun isInterval(
        settingKey: String,
        value: String,
    ): Boolean = value.toLongOrNull()?.let { it in minIntervalFor(settingKey)..MAX_INTERVAL_MS } ?: false

    /** What [settingKey] takes, as a refusal and the log say it. */
    private fun accepted(settingKey: String): String {
        val min = minIntervalFor(settingKey)
        return "a whole number of milliseconds from $min (${min / 1000} seconds) to $MAX_INTERVAL_MS (a day)"
    }

    /**
     * Builds a [org.quartz.SimpleTrigger] that fires forever at [intervalMs]. Pure — performs no
     * scheduler calls — so it is unit-testable in isolation.
     */
    fun buildTrigger(
        jobKey: JobKey,
        intervalMs: Long,
    ): Trigger = buildTrigger(jobKey, intervalMs, 0L)

    /**
     * Reschedules the job mapped to [settingKey] with a freshly resolved interval. No-op if
     * [settingKey] is not one of the [INTERVAL_KEYS].
     */
    fun reschedule(settingKey: String) {
        val jobKey = jobKeyFor(settingKey) ?: return
        val triggerKey = TriggerKey.triggerKey(jobKey.name, jobKey.group)
        val interval = intervalFor(settingKey)
        // First fire one full NEW interval out, so saving settings never triggers an immediate
        // off-cadence fire (e.g. an early Claude session for the review-monitor job).
        val newTrigger = buildTrigger(jobKey, interval, interval)
        scheduler.rescheduleJob(triggerKey, newTrigger)
        logger.info { "Rescheduled ${jobKey.name} to ${interval}ms" }
    }

    private fun schedule(
        jobKey: JobKey,
        jobClass: Class<out Job>,
        settingKey: String,
        initialDelayMs: Long,
    ) = scheduleEvery(jobKey, jobClass, intervalFor(settingKey), initialDelayMs)

    private fun scheduleEvery(
        jobKey: JobKey,
        jobClass: Class<out Job>,
        intervalMs: Long,
        initialDelayMs: Long,
    ) {
        val jobDetail: JobDetail =
            JobBuilder
                .newJob(jobClass)
                .withIdentity(jobKey)
                .storeDurably()
                .build()
        val trigger = buildTrigger(jobKey, intervalMs, initialDelayMs)
        scheduler.addJob(jobDetail, true)
        if (scheduler.checkExists(trigger.key)) {
            scheduler.rescheduleJob(trigger.key, trigger)
        } else {
            scheduler.scheduleJob(trigger)
        }
    }

    private fun buildTrigger(
        jobKey: JobKey,
        intervalMs: Long,
        initialDelayMs: Long,
    ): Trigger {
        val schedule =
            SimpleScheduleBuilder
                .simpleSchedule()
                .withIntervalInMilliseconds(intervalMs)
                .repeatForever()
                // A missed fire (after a @DisallowConcurrentExecution overlap or pause) is skipped;
                // the job simply resumes at the next slot instead of an immediate catch-up burst.
                .withMisfireHandlingInstructionNextWithRemainingCount()
        return TriggerBuilder
            .newTrigger()
            .withIdentity(jobKey.name, jobKey.group)
            .forJob(jobKey)
            .startAt(Date(System.currentTimeMillis() + initialDelayMs))
            .withSchedule(schedule)
            .build()
    }

    private fun defaultIntervalFor(settingKey: String): Long =
        when (settingKey) {
            DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS -> QUEUE_DEFAULT_INTERVAL_MS
            DeliverySettingKeys.REVIEW_CHECK_INTERVAL_MS -> REVIEW_DEFAULT_INTERVAL_MS
            DeliverySettingKeys.JIRA_SYNC_INTERVAL_MS -> JIRA_SYNC_DEFAULT_INTERVAL_MS
            DeliverySettingKeys.PHASE_WATCHDOG_INTERVAL_MS -> WATCHDOG_DEFAULT_INTERVAL_MS
            DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS -> REPO_REFRESH_DEFAULT_INTERVAL_MS
            else -> 0L
        }

    /** The shortest interval [settingKey]'s job may run at: a minute, but ten seconds for the queue, polled every 30 by default. */
    private fun minIntervalFor(settingKey: String): Long =
        if (settingKey == DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS) QUEUE_MIN_INTERVAL_MS else MIN_INTERVAL_MS

    private fun jobKeyFor(settingKey: String): JobKey? =
        when (settingKey) {
            DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS -> QUEUE_JOB_KEY
            DeliverySettingKeys.REVIEW_CHECK_INTERVAL_MS -> REVIEW_JOB_KEY
            DeliverySettingKeys.JIRA_SYNC_INTERVAL_MS -> SOURCE_SYNC_JOB_KEY
            DeliverySettingKeys.PHASE_WATCHDOG_INTERVAL_MS -> WATCHDOG_JOB_KEY
            DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS -> REPO_REFRESH_JOB_KEY
            else -> null
        }

    companion object {
        const val GROUP = "delivery"

        val QUEUE_JOB_KEY: JobKey = JobKey.jobKey("queue-poll", GROUP)
        val REVIEW_JOB_KEY: JobKey = JobKey.jobKey("review-monitor", GROUP)
        val SOURCE_SYNC_JOB_KEY: JobKey = JobKey.jobKey("source-sync", GROUP)
        val WATCHDOG_JOB_KEY: JobKey = JobKey.jobKey("phase-watchdog", GROUP)
        val REPO_REFRESH_JOB_KEY: JobKey = JobKey.jobKey("repo-refresh", GROUP)
        val TASK_CHANNEL_STATUS_JOB_KEY: JobKey = JobKey.jobKey("task-channel-status", GROUP)

        /** How often the status pinned in the task channels is brought up to date (ms), and when it first is. */
        const val TASK_CHANNEL_STATUS_INTERVAL_MS = 60_000L
        const val TASK_CHANNEL_STATUS_INITIAL_DELAY_MS = 75_000L

        /** The settings whose saved value reschedules a job ([reschedule]) — and is checked before it is stored ([validate]). */
        val INTERVAL_KEYS: Set<String> =
            setOf(
                DeliverySettingKeys.QUEUE_POLL_INTERVAL_MS,
                DeliverySettingKeys.REVIEW_CHECK_INTERVAL_MS,
                DeliverySettingKeys.JIRA_SYNC_INTERVAL_MS,
                DeliverySettingKeys.PHASE_WATCHDOG_INTERVAL_MS,
                DeliverySettingKeys.REPO_REFRESH_INTERVAL_MS,
            )

        // The range an interval setting takes (ms): from a minute — ten seconds for the queue — to a day.
        const val MIN_INTERVAL_MS = 60_000L
        const val QUEUE_MIN_INTERVAL_MS = 10_000L
        const val MAX_INTERVAL_MS = 86_400_000L

        /** How much of a refused value a message echoes: enough to recognise it, never a pasted document. */
        private const val MAX_ECHOED = 50

        // Built-in interval defaults (ms) — mirror the former @Scheduled values.
        const val QUEUE_DEFAULT_INTERVAL_MS = 30_000L
        const val REVIEW_DEFAULT_INTERVAL_MS = 600_000L
        const val JIRA_SYNC_DEFAULT_INTERVAL_MS = 900_000L
        const val WATCHDOG_DEFAULT_INTERVAL_MS = 120_000L
        const val REPO_REFRESH_DEFAULT_INTERVAL_MS = 1_800_000L

        // Initial delays (ms) — mirror the former @Scheduled initialDelay values.
        const val QUEUE_INITIAL_DELAY_MS = 45_000L
        const val REVIEW_INITIAL_DELAY_MS = 60_000L
        const val SOURCE_SYNC_INITIAL_DELAY_MS = 30_000L
        const val WATCHDOG_INITIAL_DELAY_MS = 90_000L
        const val REPO_REFRESH_INITIAL_DELAY_MS = 120_000L
    }
}
