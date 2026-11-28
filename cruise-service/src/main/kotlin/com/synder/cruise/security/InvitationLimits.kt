package com.synder.cruise.security

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.service.SettingValidator
import com.synder.cruise.shared.exception.TooManyRequestsException
import com.synder.cruise.tenancy.DomainLists
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/**
 * Invitation rate limits, read from the Server tab's Invitations settings on every call, so a change applies at once. Each
 * is a whole number from 0; 0 stops invitations (the emergency brake), and an unusable value reads as its default.
 *
 * [send] counts per organization in an hour, then per mailbox in a day across all organizations, against harassment
 * through Cruise's sender ([addressKey]). The hourly ceiling over all organizations is the platform's, and a day of it caps
 * the per-address window. The organization is counted first, so one spreading invitations over many addresses spends its
 * own allowance before anybody's.
 *
 * The windows are in-memory [KeyedRateLimit]s; their counts restart when a number they are built from changes, or on restart.
 */
@Component
class InvitationLimits(
    private val settings: DeliverySettingsResolver,
    private val now: () -> Instant,
) : SettingValidator {
    @Autowired
    constructor(settings: DeliverySettingsResolver) : this(settings, Instant::now)

    private val byOrganization = Rebuilt { perKey, overall -> KeyedRateLimit(perKey, overall, HOUR, now) }
    private val byAddress = Rebuilt { perKey, overall -> KeyedRateLimit(perKey, overall, DAY, now) }

    /** Open invitations an organization may hold (the caller counts them in the database); 0 when invitations are stopped. */
    fun maxOpen(): Int = valueOf(PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG)

    /** Counts an invitation email or a new link of [orgId] to [email]; [TooManyRequestsException] (429) past any limit. */
    fun send(
        orgId: UUID,
        email: String,
    ) {
        val overall = valueOf(PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_OVERALL)
        val perOrganization = valueOf(PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_PER_ORG)
        val perAddress = valueOf(PlatformSettingKeys.INVITATIONS_SENDS_PER_DAY_PER_ADDRESS)
        count(byOrganization.of(perOrganization, overall), orgId.toString())
        count(byAddress.of(perAddress, aDayOf(overall)), addressKey(email))
    }

    /**
     * One mailbox however it is spelled: lower case, the local part without a `+tag`, and on Google's consumer domains
     * ([PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS]) without dots, so `j.ordan+1@gmail.com` is `jordan@gmail.com`. Only the
     * count is keyed so; the invitation keeps the address as typed.
     */
    internal fun addressKey(email: String): String {
        val address = email.trim().lowercase()
        val at = address.lastIndexOf('@')
        if (at <= 0) return address
        val domain = address.substring(at + 1)
        val local = address.substring(0, at).substringBefore('+').ifEmpty { address.substring(0, at) }
        val mailbox = if (DomainLists.includes(consumerDomains(), address)) local.replace(".", "") else local
        return "$mailbox@$domain"
    }

    private fun consumerDomains(): List<String> =
        settings
            .getString(PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS, "")
            .takeIf { it.isNotBlank() }
            ?.let(DomainLists::parse)
            .orEmpty()

    /** A whole number from 0, or empty for the default. */
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key !in DEFAULTS || value.isBlank()) return value
        val number =
            value.trim().toIntOrNull()?.takeIf { it >= 0 }
                ?: throw IllegalArgumentException("$key is a whole number from 0 (0 stops invitations), not \"${value.trim().take(SHOWN)}\"")
        return number.toString()
    }

    private fun valueOf(key: String): Int {
        val default = DEFAULTS.getValue(key)
        return settings.getInt(key, default).takeIf { it >= 0 } ?: default
    }

    /** A day of the hourly [overall], capped at [Int.MAX_VALUE]. */
    private fun aDayOf(overall: Int): Int = (overall.toLong() * HOURS_A_DAY).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    private fun count(
        limit: KeyedRateLimit,
        key: String,
    ) {
        limit.acquire(key)?.let { throw TooManyRequestsException(it) }
    }

    /** Rebuilds the limiter, restarting its counts, only when one of its two numbers changes. */
    private class Rebuilt(
        private val build: (Int, Int) -> KeyedRateLimit,
    ) {
        private var numbers: Pair<Int, Int>? = null
        private var limit: KeyedRateLimit? = null

        @Synchronized
        fun of(
            perKey: Int,
            overall: Int,
        ): KeyedRateLimit {
            val wanted = perKey to overall
            val current = limit
            if (current != null && numbers == wanted) return current
            return build(perKey, overall).also {
                limit = it
                numbers = wanted
            }
        }
    }

    companion object {
        private val HOUR: Duration = Duration.ofHours(1)
        private val DAY: Duration = Duration.ofDays(1)
        private const val HOURS_A_DAY = 24
        private const val SHOWN = 40

        /** What the seeded setting holds, and what an unset or unusable value reads as. */
        val DEFAULTS: Map<String, Int> =
            mapOf(
                PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG to 100,
                PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_PER_ORG to 50,
                PlatformSettingKeys.INVITATIONS_SENDS_PER_DAY_PER_ADDRESS to 5,
                PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_OVERALL to 500,
            )
    }
}
