package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.ClaudePauseKind
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Watches a Claude run for its credential running out. The CLI's own error reports and plain lines are read field by
 * field ([ClaudeEngine.cliReport]), never the agent's text or a tool's or hook's output, and matched against the
 * patterns read when the run starts: [DeliverySettingKeys.CLAUDE_CREDIT_EXHAUSTED_PATTERNS] for every run; for an API
 * key also [DeliverySettingKeys.CLAUDE_INVALID_KEY_PATTERNS] and [DeliverySettingKeys.CLAUDE_RATE_LIMIT_PATTERNS]; for
 * a subscription token [DeliverySettingKeys.CLAUDE_INVALID_TOKEN_PATTERNS].
 *
 * The first match records a pause of the credential ([ClaudeCreditPauses.record]) with its reset time read from the
 * matching field, and gives the run's log the pause's sentence. The failed run costs no attempt: a task's session
 * waits for the credential ([com.synder.cruise.delivery.service.SessionSink.onLimitReached]), a Chat turn says so.
 * A subscription's rate limit or overload passes by itself, so no pattern names one. A failed run whose error looks
 * like a limit but matches nothing is logged once at WARN with its words, as a hint for a new pattern.
 */
@Component
class ClaudeCreditWatch(
    private val settings: DeliverySettingsResolver,
    private val pauses: ClaudeCreditPauses,
    private val tenants: TenantSource,
    private val projects: ProjectRepository,
    /** Where the warnings go: the log; a test hands in its own. */
    private val warn: (String) -> Unit,
) {
    @Autowired
    constructor(
        settings: DeliverySettingsResolver,
        pauses: ClaudeCreditPauses,
        tenants: TenantSource,
        projects: ProjectRepository,
    ) : this(settings, pauses, tenants, projects, { message -> logger.warn { message } })

    /**
     * A watch over one Claude run of the open project whose [environment] holds a credential ([ClaudeProcessEnvironment.apply]).
     * Null when it holds neither, when no pattern is set, or when the patterns cannot be read (the run goes on unwatched).
     * [taskId] is the task whose session it is, for the pause's history.
     */
    fun watch(
        environment: Map<String, String>,
        taskId: UUID?,
    ): RunWatch? {
        val key = environment[ClaudeProcessEnvironment.API_KEY]?.takeIf { it.isNotBlank() }
        val secret = key ?: environment[ClaudeProcessEnvironment.TOKEN]?.takeIf { it.isNotBlank() } ?: return null
        val tenant = tenants.current()?.takeUnless { it.isPlatform }?.takeIf { it.projectId != null } ?: return null
        val kinds =
            if (key == null) {
                listOf(
                    ClaudePauseKind.USAGE_LIMIT to KEY,
                    ClaudePauseKind.INVALID_TOKEN to DeliverySettingKeys.CLAUDE_INVALID_TOKEN_PATTERNS,
                )
            } else {
                listOf(
                    ClaudePauseKind.CREDIT to KEY,
                    ClaudePauseKind.INVALID_KEY to DeliverySettingKeys.CLAUDE_INVALID_KEY_PATTERNS,
                    ClaudePauseKind.RATE_LIMIT to DeliverySettingKeys.CLAUDE_RATE_LIMIT_PATTERNS,
                )
            }
        val patterns =
            kinds.mapNotNull { (kind, setting) ->
                try {
                    Watched(kind, ClaudeCreditPatterns.compile(settings.getString(setting, ""), setting, warn)).takeIf { it.patterns.isNotEmpty() }
                } catch (e: Exception) {
                    warn("Could not read $setting — this Claude run is not watched for what it names: ${e.message}")
                    null
                }
            }
        if (patterns.isEmpty()) return null
        return Run(tenant, ClaudeSubscription.fingerprintOf(secret), patterns, taskId)
    }

    /** The open project's name; "the project" when it cannot be read, so a failed lookup never fails the run. */
    private fun projectName(tenant: Tenant): String =
        try {
            tenant.projectId?.let { projects.findById(it).orElse(null)?.name }
        } catch (_: Exception) {
            null
        } ?: "the project"

    private class Watched(
        val kind: ClaudePauseKind,
        val patterns: List<Regex>,
    ) {
        /**
         * The field of [report] one of the patterns matches; null for none. Only a subscription's usage limit reads a retry
         * the CLI is still making (it may yet pass). A rate limit and a refused token read only the run's own error
         * reports, never a plain line: a refused token holds every project on it until a manager acts.
         */
        fun matched(report: CliReport): String? {
            if (kind != ClaudePauseKind.USAGE_LIMIT && report.retry) return null
            if ((kind == ClaudePauseKind.RATE_LIMIT || kind == ClaudePauseKind.INVALID_TOKEN) && !report.error) return null
            return report.fields.firstOrNull { field -> patterns.any { it.containsMatchIn(field) } }
        }
    }

    private inner class Run(
        private val tenant: Tenant,
        private val fingerprint: String,
        private val watched: List<Watched>,
        private val taskId: UUID?,
    ) : RunWatch {
        private var paused = false

        private var kind: ClaudePauseKind? = null

        override val pausedKind: ClaudePauseKind? get() = kind

        /** The words of the first error report that looks like a limit and matched no pattern. */
        private var unmatched: String? = null

        override fun line(rawLine: String): String? {
            if (paused) return null
            val report = ClaudeEngine.cliReport(rawLine) ?: return null
            // Matched field by field (never the whole line), each kind in turn: the credit first.
            val hit = watched.firstNotNullOfOrNull { kind -> kind.matched(report)?.let { kind.kind to it } }
            if (hit == null) {
                // A hint for the log, from error reports only.
                if (unmatched == null && report.error && report.fields.any(LIMIT_LIKE::containsMatchIn)) unmatched = report.words.take(SHOWN)
                return null
            }
            paused = true
            val (kind, matched) = hit
            this.kind = kind
            return try {
                // A reset time the CLI gives is read from the field that matched only.
                val pause = pauses.record(tenant, fingerprint, report.words, taskId, resetIn = matched, kind = kind)
                ClaudeCreditPauses.sentence(projectName(tenant), pause)
            } catch (e: Exception) {
                // The run's own reading must go on.
                val what = if (ClaudeCreditPauses.onSubscription(kind)) "the Claude subscription" else "the Claude API key"
                warn("Could not record that $what of ${projectName(tenant)} must pause (${kind.name}, \"${report.words}\"): ${e.message}")
                null
            }
        }

        override fun ended(failed: Boolean) {
            val line = unmatched ?: return
            if (!failed || paused) return
            warn(
                "A Claude run of ${projectName(tenant)} failed with what looks like a limit, and no pattern of $KEY matches it: \"$line\". " +
                    "If it is the subscription's credit or usage running out, add a pattern for it (Settings → Server → Agent sessions); " +
                    "a rate limit or an overload passes by itself and needs none.",
            )
        }
    }

    private companion object {
        const val KEY = DeliverySettingKeys.CLAUDE_CREDIT_EXHAUSTED_PATTERNS

        const val SHOWN = 300

        /** A hint for the WARN only; never a reason to pause, only the patterns pause. */
        val LIMIT_LIKE = Regex("(?i)limit|credit|quota|billing")
    }
}
