package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.ClaudeCreditPause
import com.synder.cruise.delivery.domain.ClaudePauseKind
import com.synder.cruise.delivery.repository.ClaudeCreditPauseRepository
import com.synder.cruise.tenancy.Tenant
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import mu.KotlinLogging
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronizationManager

private val logger = KotlinLogging.logger {}

/**
 * The pauses of Claude credentials: subscriptions whose credit ran out or whose token the API refused and
 * also API keys whose credit ran out, that the API refused, or whose rate limit the CLI stopped retrying
 * ([ClaudePauseKind]). A pause names the credential by its fingerprint ([ClaudeCredential.fingerprint]) — a token's or a
 * key's: while one is open, no project of the organization whose Claude runs sign in with that credential starts a Claude
 * session — the queue holds its tasks, the monitors leave their work for later, a person's start is refused with
 * [sentence] — instead of failing task after task. It ends when a manager resumes it ([resume]), or replaces the token or
 * the key: a new one has a fingerprint of its own, with no pause. And by itself (auto-resume), by its kind: a plan's usage
 * limits reset, and a key's credit can be topped up, so such a pause ends at the reset time the CLI gave, or the server's
 * retry minutes after it began ([resumeAt]); a run that still finds the limit records a new one, twice as long as the last
 * while the limit keeps being found within a day, at most a day — a key's rate limit (or an overload) the same way; a
 * refused key or token until a manager acts.
 *
 * Read fresh at every ask — one row, by an index — never cached: a resume counts at the next start.
 */
@Component
class ClaudeCreditPauses(
    private val repository: ClaudeCreditPauseRepository,
    private val credentials: ClaudeCredentials,
    private val settings: DeliverySettingsResolver,
) {
    /**
     * The open pause of the token [fingerprint] names in organization [orgId]; null while it runs. One whose moment to end
     * by itself has passed is over, and is marked so here ([endByItself], in a transaction of its own) — but not inside a
     * read-only transaction: the next check outside one does, or the token's next pause ([record]).
     */
    fun openOf(
        orgId: UUID,
        fingerprint: String,
    ): ClaudeCreditPause? {
        val pause = repository.findFirstByOrgIdAndTokenFingerprintAndResumedAtIsNull(orgId, fingerprint) ?: return null
        if (pause.isOpenAt(Instant.now())) return pause
        if (!TransactionSynchronizationManager.isCurrentTransactionReadOnly()) endByItself(pause)
        return null
    }

    /**
     * The open pause of the credential [tenant]'s Claude runs sign in with — the subscription or the API key, as its method
     * says; null when it has none, or it runs.
     */
    fun openFor(tenant: Tenant): ClaudeCreditPause? = credentials.inUse(tenant)?.let { openOf(tenant.orgId, it.fingerprint) }

    /**
     * Records that the credential [fingerprint] names — the one a Claude run of [tenant] signed in with — must pause for
     * [kind]: its subscription's limit was reached, or its API key ran out of credit, was refused, or hit its rate limit.
     * [reason] is what the CLI said, [taskId] the task whose session found it out. A pause of it that is open already
     * stands: a second run that finds the credit gone, or two at the same moment, add nothing. Answers the open pause. A
     * new one ends by itself as its kind says ([endsAt]): for a limit or credit when [resumeAt] says, a reset time read from
     * [resetIn] — the CLI's field that matched — backing off from the credential's last pause when that one ended by itself
     * not long ago.
     */
    fun record(
        tenant: Tenant,
        fingerprint: String,
        reason: String?,
        taskId: UUID?,
        resetIn: String? = reason,
        kind: ClaudePauseKind = ClaudePauseKind.USAGE_LIMIT,
    ): ClaudeCreditPause {
        // A pause of it past its moment is marked ended there, which makes way for this one (uq_claude_credit_pauses_open).
        openOf(tenant.orgId, fingerprint)?.let { return it }
        // The credential's last pause of the same kind: a rate limit's pause never doubles the next credit pause.
        val previous =
            repository.findFirstByOrgIdAndTokenFingerprintAndKindAndResumedAtIsNotNullOrderByResumedAtDesc(tenant.orgId, fingerprint, kind)
        // The project's own credential, or its organization's: the pause says whose, for the page that lists them.
        val own =
            credentials.inUse(tenant)?.takeIf { it.fingerprint == fingerprint && it.source == ClaudeSubscription.Source.PROJECT }
        val now = Instant.now()
        val pause =
            ClaudeCreditPause(
                orgId = tenant.orgId,
                projectId = own?.let { tenant.projectId },
                tokenFingerprint = fingerprint,
                kind = kind,
                pausedAt = now,
                resumeAt = endsAt(kind, resetIn, retryMinutes(), now, previous),
                reason = reason?.take(REASON_LENGTH),
                detectedTaskId = taskId,
            )
        return try {
            repository.saveAndFlush(pause).also {
                val until = it.resumeAt?.let { at -> "until $at" } ?: "until a manager resumes it"
                logger.warn { "${whatOf(kind, fingerprint)} of organization ${tenant.orgId} ${happened(kind)}: ${reason.orEmpty()} — paused $until" }
            }
        } catch (e: DataIntegrityViolationException) {
            // Another run recorded it a moment ago (uq_claude_credit_pauses_open): its pause is this one.
            openOf(tenant.orgId, fingerprint) ?: throw e
        }
    }

    /**
     * Ends the open pause of the token [fingerprint] names in organization [orgId], as [by]; false when none was open — one
     * that ended by itself included, which [openOf] marks so.
     */
    @Transactional
    fun resume(
        orgId: UUID,
        fingerprint: String,
        by: UUID?,
    ): Boolean {
        val pause = openOf(orgId, fingerprint) ?: return false
        pause.resumedAt = Instant.now()
        pause.resumedBy = by
        repository.save(pause)
        logger.info { "Claude credential $fingerprint of organization $orgId resumed" }
        return true
    }

    /** [DeliverySettingKeys.CLAUDE_PAUSE_RETRY_MINUTES]; a value that is no whole number in its range reads as the default. */
    private fun retryMinutes(): Int =
        ClaudePauseRetry.minutesOf(settings.getString(DeliverySettingKeys.CLAUDE_PAUSE_RETRY_MINUTES, ""))
            ?: ClaudePauseRetry.DEFAULT_MINUTES

    /**
     * Marks [pause], whose moment to end by itself has passed, as its history says it ended: resumed at that moment, by
     * nobody. A failure is only logged: the pause is over whether or not this is written.
     */
    private fun endByItself(pause: ClaudeCreditPause) {
        val subscription = "${whatOf(pause.kind, pause.tokenFingerprint)} of organization ${pause.orgId}"
        try {
            if (repository.endByItself(pause.id!!, Instant.now()) > 0) logger.info { "$subscription resumed by itself at ${pause.resumeAt}" }
        } catch (e: Exception) {
            logger.warn { "Could not mark the pause of $subscription ended by itself: ${e.message}" }
        }
    }

    companion object {
        /** `claude_credit_pauses.reason`'s length. */
        const val REASON_LENGTH = 500

        /**
         * A reset time the CLI gives that a machine can read: epoch seconds after a `|`, as in the classic "Claude AI usage
         * limit reached|1761451200". A time written for people ("resets 11am (UTC)") is never read.
         */
        private val EPOCH_RESET = Regex("""\|(\d{10})(?!\d)""")

        /** The furthest a reset time from the CLI may lie ahead: a week, a plan's longest limit — never a pause for good. */
        private val MAX_RESET_AHEAD: Duration = Duration.ofDays(7)

        /** How recently the token's last pause must have ended by itself for the next one to back off from it. */
        private val BACKOFF_WINDOW: Duration = Duration.ofHours(24)

        /** The longest a backed-off pause lasts. */
        private val MAX_BACKOFF: Duration = Duration.ofHours(24)

        /**
         * What a run that Claude's limit ended says, once: the task log's line where its phase waits for the subscription
         * instead of failing, and a Chat turn's note in its chat.
         */
        const val LIMIT_REACHED = "Claude's limit was reached — the task waits for the subscription to resume."

        /** [LIMIT_REACHED] for a run that signed in with an API key: its key, not a subscription, is what it waits for. */
        const val API_KEY_LIMIT_REACHED = "Claude's API key was paused — the task waits for the key to resume."

        /** [LIMIT_REACHED] for a run whose subscription token the API refused: nothing ends that but a new token. */
        const val TOKEN_REFUSED = "Claude's subscription token was refused — the task waits for a manager to replace the token."

        /**
         * What a run that a pause of [kind] ended says, once ([LIMIT_REACHED]): a subscription's usage limit — or no kind
         * known — as it always did, a refused token as the token's, an API key's credit, refusal or rate limit as the key's.
         */
        fun limitReached(kind: ClaudePauseKind?): String =
            when (kind) {
                null, ClaudePauseKind.USAGE_LIMIT -> LIMIT_REACHED
                ClaudePauseKind.INVALID_TOKEN -> TOKEN_REFUSED
                ClaudePauseKind.CREDIT, ClaudePauseKind.INVALID_KEY, ClaudePauseKind.RATE_LIMIT -> API_KEY_LIMIT_REACHED
            }

        /** Whether a pause of [kind] is a subscription's — its usage limit, or its token refused — rather than an API key's. */
        fun onSubscription(kind: ClaudePauseKind): Boolean = kind == ClaudePauseKind.USAGE_LIMIT || kind == ClaudePauseKind.INVALID_TOKEN

        /** A pause's moment to end by itself, as a sentence names it: the server knows no reader's zone, so it says UTC. */
        private val RESUMES_AT = DateTimeFormatter.ofPattern("MMM d, HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC)

        /**
         * What a Claude start of [project] is refused with while its subscription is paused for its usage limit — and what
         * its task's log says: when the pause ends by itself ([resumeAt]), or, with none, that only a manager ends it.
         */
        fun sentence(
            project: String,
            resumeAt: Instant?,
        ): String = sentence(project, ClaudePauseKind.USAGE_LIMIT, resumeAt)

        /** [sentence] for [pause], by its kind: a subscription's limit, or an API key's credit, refusal or rate limit. */
        fun sentence(
            project: String,
            pause: ClaudeCreditPause,
        ): String = sentence(project, pause.kind, pause.resumeAt)

        /**
         * What a Claude start of [project] is refused with while its credential is paused for [kind] — and what its task's
         * log says: why, then when the pause ends by itself ([resumeAt]), or, with none, that only a manager ends it — by a
         * resume, or a new token or key.
         */
        fun sentence(
            project: String,
            kind: ClaudePauseKind,
            resumeAt: Instant?,
        ): String {
            val why =
                when (kind) {
                    ClaudePauseKind.USAGE_LIMIT -> "Claude's usage limit was reached"
                    ClaudePauseKind.CREDIT -> "Claude's API key ran out of credit"
                    ClaudePauseKind.INVALID_KEY -> "Claude's API key was refused as invalid"
                    ClaudePauseKind.RATE_LIMIT -> "Claude's API key hit its rate limit, or the API was overloaded"
                    ClaudePauseKind.INVALID_TOKEN -> "Claude's subscription token was refused as invalid"
                }
            val replaced = if (onSubscription(kind)) "the token" else "the key"
            return "$why — $project's queue is paused" +
                (
                    resumeAt?.let { "; it resumes by itself at ${RESUMES_AT.format(it)}, or a manager can resume it now" }
                        ?: " until a manager resumes it or replaces $replaced"
                )
        }

        /**
         * When a pause of [kind] recorded at [now] ends by itself: a subscription's limit and a key's credit as [resumeAt]
         * says — the CLI's reset time, else the retry minutes, backing off from [previous], the credential's last pause of
         * the same kind; a rate limit after the retry minutes, backing off the same way; a refused key or token never — a
         * manager replaces it or resumes it. Null with [retryMinutes] 0 for every kind: only a manager's resume ends it.
         */
        fun endsAt(
            kind: ClaudePauseKind,
            resetIn: String?,
            retryMinutes: Int,
            now: Instant,
            previous: ClaudeCreditPause? = null,
        ): Instant? =
            when (kind) {
                ClaudePauseKind.USAGE_LIMIT, ClaudePauseKind.CREDIT -> resumeAt(resetIn, retryMinutes, now, previous)
                ClaudePauseKind.RATE_LIMIT -> resumeAt(null, retryMinutes, now, previous)
                ClaudePauseKind.INVALID_KEY, ClaudePauseKind.INVALID_TOKEN -> null
            }

        /** The credential [fingerprint] names, for the log: a subscription's for its usage limit or refused token, an API key's otherwise. */
        private fun whatOf(
            kind: ClaudePauseKind,
            fingerprint: String,
        ): String = if (onSubscription(kind)) "Claude subscription $fingerprint" else "Claude API key $fingerprint"

        /** What befell the credential, for the log. */
        private fun happened(kind: ClaudePauseKind): String =
            when (kind) {
                ClaudePauseKind.USAGE_LIMIT, ClaudePauseKind.CREDIT -> "ran out of credit"
                ClaudePauseKind.INVALID_KEY, ClaudePauseKind.INVALID_TOKEN -> "was refused as invalid"
                ClaudePauseKind.RATE_LIMIT -> "hit its rate limit, or the API was overloaded"
            }

        /**
         * When a pause recorded at [now] ends by itself: at the reset time [resetIn] — the CLI's field that matched — gives in
         * epoch seconds, when it is still to come, and at most [MAX_RESET_AHEAD] away; else after [retryAfter]. Null with
         * [retryMinutes] 0: only a manager's resume ends it.
         */
        fun resumeAt(
            resetIn: String?,
            retryMinutes: Int,
            now: Instant,
            previous: ClaudeCreditPause? = null,
        ): Instant? {
            if (retryMinutes <= 0) return null
            val reset = resetIn?.let(EPOCH_RESET::find)?.let { Instant.ofEpochSecond(it.groupValues[1].toLong()) }?.takeIf { it.isAfter(now) }
            return reset?.let { minOf(it, now.plus(MAX_RESET_AHEAD)) } ?: now.plus(retryAfter(retryMinutes, now, previous))
        }

        /**
         * How long a pause with no reset time from the CLI lasts: [retryMinutes] — or, when the token's [previous] pause ended
         * by itself less than [BACKOFF_WINDOW] ago and the limit was found again, twice as long as that one lasted, at most
         * [MAX_BACKOFF] and never less than [retryMinutes]: a limit that holds is probed with real work less and less often.
         */
        private fun retryAfter(
            retryMinutes: Int,
            now: Instant,
            previous: ClaudeCreditPause?,
        ): Duration {
            val base = Duration.ofMinutes(retryMinutes.toLong())
            val last = previous?.takeIf { it.endedByItself() } ?: return base
            val ended = last.resumedAt ?: return base
            if (Duration.between(ended, now) >= BACKOFF_WINDOW) return base
            return maxOf(base, minOf(Duration.between(last.pausedAt, ended).multipliedBy(2), MAX_BACKOFF))
        }
    }
}
