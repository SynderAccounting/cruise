package com.synder.cruise.settings.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingScopes
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.OncePerCaller
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantSource
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Which settings row applies to the work running now: the current project's, else its organization's, else the
 * platform's — the most specific row the current tenant may see ([visible], the one rule for both what a reader sees and
 * what it reads). The one place that knows the three levels; everything that reads a setting goes through it
 * ([DeliverySettingsResolver], [CredentialResolver]).
 *
 * A server's setting ([SettingScopes.PLATFORM_KEYS]) is read from its platform row alone: a stray organization or project
 * row of one must not redirect a binary, a timeout or the repositories' base. Any other setting read with no tenant — the
 * platform's own reads, or work nobody gave a tenant — sees the platform's rows only, which is rarely what was meant: that
 * read is reported once per calling chain ([OncePerCaller]), a path that needs a tenant. Work that runs as nobody
 * ([TenantContext.runAsNobody]) has no tenant by choice: it reads the platform's rows and is not reported.
 */
@Component
class SettingsLookup(
    private val repository: SettingsRepository,
    private val tenants: TenantSource,
    warn: (String) -> Unit,
) {
    /** The one Spring uses: reports go to the log. A test hands the primary constructor a function to collect them. */
    @Autowired
    constructor(
        repository: SettingsRepository,
        tenants: TenantSource,
    ) : this(repository, tenants, { message -> logger.warn { message } })

    private val reports = OncePerCaller(warn, machinery = READERS)

    /** The tenant settings are read for now — none for the platform's own reads, which see platform rows only. */
    fun tenant(): Tenant? = tenants.current()?.takeUnless { it.isPlatform }

    /** The row of [key] that applies now; null when no level the reader sees sets it. */
    fun effective(key: String): SettingsEntry? = pick(repository.findAllByKey(key), readerOf(key))

    /** [effective] of each of [keys], read in one query: the row of each that applies now, or null where no level sets it. */
    fun effectiveAll(keys: Collection<String>): Map<String, SettingsEntry?> {
        val rows = repository.findAllByKeyIn(keys).groupBy { it.key }
        return keys.associateWith { pick(rows[it].orEmpty(), readerOf(it)) }
    }

    /** Of [rows], the ones a reader in the current tenant may see: the platform's, its organization's and its project's. */
    fun visibleTo(rows: List<SettingsEntry>): List<SettingsEntry> {
        val tenant = tenant()
        return rows.filter { visible(it, tenant) }
    }

    /** What a cache files the value of [key] under: the tenant it was read for — none for a server's setting — and the key. */
    fun cacheKey(key: String): String = readerOf(key).let { "${it?.orgId}/${it?.projectId}|$key" }

    /**
     * Whose rows a read of [key] sees: the current tenant's, and nobody's for a server's setting, which is the platform's
     * alone. Every read passes here, cached or not, so a project's or an organization's setting read with no tenant — one
     * that sees the platform's rows only — is reported from wherever it is read.
     */
    private fun readerOf(key: String): Tenant? {
        if (key in SettingScopes.PLATFORM_KEYS) return null
        val tenant = tenant()
        if (tenant == null && !TenantContext.isNobody()) {
            reports.report(NO_TENANT) { chain ->
                "Setting $key, a project's or an organization's, was read with no tenant set, from $chain — only the " +
                    "platform's rows apply then, so it read the platform's value or the default in code"
            }
        }
        return tenant
    }

    companion object {
        private const val NO_TENANT = "a project's or an organization's setting read with no tenant"

        /** The settings' readers: their frames are the lookup's machinery, so a report names who asked them. */
        private val READERS =
            setOf(
                SettingsLookup::class.java.name,
                DeliverySettingsResolver::class.java.name,
                CredentialResolver::class.java.name,
            )

        /** The levels from the most specific to the widest: a project's row wins over its organization's, which wins over the platform's. */
        private val MOST_SPECIFIC_FIRST = listOf(SettingLevel.PROJECT, SettingLevel.ORG, SettingLevel.PLATFORM)

        /** Of [rows] (all of one key), the most specific one [tenant] sees; null when it sees none. */
        fun pick(
            rows: List<SettingsEntry>,
            tenant: Tenant?,
        ): SettingsEntry? {
            val seen = rows.filter { visible(it, tenant) }
            return MOST_SPECIFIC_FIRST.firstNotNullOfOrNull { level -> seen.firstOrNull { it.level == level } }
        }

        /**
         * Whether [tenant] sees [row]: a platform row always; an organization row when the organization is the tenant's; a
         * project row when both its project and its organization are the tenant's. A server's setting counts on the platform
         * level only. No tenant sees platform rows only.
         */
        private fun visible(
            row: SettingsEntry,
            tenant: Tenant?,
        ): Boolean =
            when (row.level) {
                SettingLevel.PLATFORM -> true
                SettingLevel.ORG ->
                    row.key !in SettingScopes.PLATFORM_KEYS &&
                        tenant != null &&
                        row.orgId == tenant.orgId
                SettingLevel.PROJECT ->
                    row.key !in SettingScopes.PLATFORM_KEYS &&
                        tenant?.projectId != null &&
                        row.orgId == tenant.orgId &&
                        row.projectId == tenant.projectId
            }
    }
}
