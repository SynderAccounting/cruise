package com.synder.cruise.settings.service

import com.synder.cruise.delivery.config.DeliveryScheduleManager
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.SettingsWrittenNow
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.OutboundAddressSettings
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingSaved
import com.synder.cruise.settings.domain.SettingScopes
import com.synder.cruise.settings.domain.SettingsCatalog
import com.synder.cruise.settings.domain.SettingsCatalogEntry
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.dto.MASKED_VALUE
import com.synder.cruise.settings.dto.SettingChange
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.dto.SettingsResponse
import com.synder.cruise.settings.dto.UpdateSettingsRequest
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.shared.crypto.DataEncryptionStartup
import com.synder.cruise.shared.crypto.SecretPlaces
import com.synder.cruise.shared.crypto.service.EncryptionService
import com.synder.cruise.shared.exception.NotFoundException
import java.util.UUID
import mu.KotlinLogging
import org.hibernate.exception.ConstraintViolationException
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.DependsOn
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

private val logger = KotlinLogging.logger {}

/** Why the settings API shows and changes no server setting: the platform admin panel does. */
const val SERVER_SETTINGS_MOVED = "Server settings are changed at /admin/settings"

/** How a message names a [SettingLevel]. */
private val SettingLevel.label: String
    get() =
        when (this) {
            SettingLevel.PLATFORM -> "platform"
            SettingLevel.ORG -> "organization"
            SettingLevel.PROJECT -> "project"
        }

/**
 * The settings API's rows on their three levels ([SettingScopes]), and who sees and changes which:
 * - the server's settings (platform rows) are the platform admin panel's alone (`/admin/settings`: [putPlatform],
 *   [updatePlatformRow], for a platform ADMIN) — on the settings API nobody finds one by id, and nobody changes one there:
 *   their values are the server's own, the repositories' base path among them;
 * - an organization's settings and its projects' are found by id by its MANAGER alone; on the pages a project's own are its
 *   PROJECT_MANAGER's and LEAD's too ([mayChange]). A platform ADMIN who does not manage the organization finds none of them by id.
 *
 * A row of another organization or another project than the open one is there for nobody ([SettingsLookup.visibleTo]).
 *
 * A secret's row is encrypted and decrypted by [EncryptionService], the portal's one cipher. Not made before
 * [DataEncryptionStartup] has checked that every stored secret opens with the data key.
 */
@Service
@DependsOn(DataEncryptionStartup.BEAN)
class SettingsService(
    private val repository: SettingsRepository,
    private val encryptionService: EncryptionService,
    private val deliverySettingsResolver: DeliverySettingsResolver,
    private val deliveryScheduleManager: DeliveryScheduleManager,
    /**
     * Every check a value passes before it is stored — executors, the QA hand-over's Jira fields, the source connectors, the
     * jobs' intervals.
     */
    private val validators: List<SettingValidator>,
    /** Every check a setting passes before it is deleted — the source connectors' settings, which the portal cannot do without. */
    private val deleteGuards: List<SettingDeleteGuard>,
    /** Which rows the current tenant sees, and the tenant a new row is placed in. */
    private val lookup: SettingsLookup,
    /** Told of every value saved ([SettingSaved]); null only in tests. */
    private val events: ApplicationEventPublisher? = null,
) {
    @Transactional(readOnly = true)
    fun getById(id: UUID): SettingsResponse = findOrThrow(id).toResponse()

    /**
     * Changes row [id], for a caller who may change its level. A key the catalog knows is stored encrypted or not by the
     * catalog's word, as [put] stores it: a secret's row kept in the clear is encrypted now. A key the catalog does not know
     * keeps the row's own flag.
     */
    @Transactional
    fun update(
        id: UUID,
        request: UpdateSettingsRequest,
    ): SettingsResponse {
        val entry = findOrThrow(id)
        requireMayChange(entry.level, entry.key, "change")
        if (entry.level == SettingLevel.PROJECT) requireAddressesKept(entry.key, request.value, decrypted(entry))
        requireNotPortalWritten(entry.key)
        return change(entry, request)
    }

    /** Row [entry] changed as [request] asks, the caller already allowed to: what [update] and [updatePlatformRow] share. */
    private fun change(
        entry: SettingsEntry,
        request: UpdateSettingsRequest,
    ): SettingsResponse {
        requireAllowed(entry.category, entry.key, request.value)
        requireOrganizationDefault(entry.key, entry.level, request.value)
        // A mistyped executor or Jira field would otherwise be stored and read as "local" or "off" without a word.
        val value = validated(entry.key, request.value)
        entry.encrypted = SettingsCatalog.entry(entry.key)?.encrypted ?: entry.encrypted
        entry.value = if (entry.encrypted) encryptionService.encrypt(value) else value
        entry.description = request.description ?: entry.description
        val saved = repository.save(entry)
        changed(saved.key)
        events?.publishEvent(SettingSaved(saved.key, saved.level, saved.orgId, saved.projectId))
        return saved.toResponse()
    }

    /**
     * Sets [key] on [level] in the open organization or project — the row there changed, or made — for the settings pages.
     * [level] is the key's own ([SettingScopes.levelOf]), the project's for an organization's key a project may override
     * ([SettingsCatalog.isOverride]), or the organization's for a project's key it may hold for its projects — a default
     * each of them follows until it sets its own ([SettingsCatalog.isProjectDefault]). A row's encryption is the catalog's,
     * never a caller's — a row made now, and one changed that was kept in the clear — and a new row's category is the
     * catalog's too; the value passes today's checks. A key the catalog does not know
     * is refused: its rows are changed by id ([update]). Refused too: a secret's mask sent back as its value, an override
     * or a default saved empty ([requireNotEmptyOverride]), and a row another save made at the same moment ([insert]).
     */
    @Transactional
    fun put(
        key: String,
        level: SettingLevel,
        request: SettingEntryRequest,
    ): SettingsResponse {
        if (level == SettingLevel.PLATFORM) requireMayChange(level, key, "change")
        val entry = SettingsCatalog.entry(key) ?: throw IllegalArgumentException("Unknown setting '$key': change its row by its id")
        requireNotPortalWritten(key)
        require(level == entry.homeLevel || SettingsCatalog.isOverride(key, level) || SettingsCatalog.isProjectDefault(key, level)) {
            "$key is set on the ${entry.homeLevel.label} level" +
                when {
                    entry.homeLevel == SettingLevel.ORG -> ", and a project may not override it"
                    entry.homeLevel == SettingLevel.PROJECT && level == SettingLevel.ORG -> ", and an organization may not set it for its projects"
                    else -> ""
                }
        }
        requireMayChange(level, key, "change")
        if (level == SettingLevel.PROJECT) requireAddressesKept(key, request.value, lookup.effective(key)?.let(::decrypted))
        return write(entry, level, request)
    }

    /**
     * Sets [key] — one the portal writes itself ([PORTAL_WRITTEN]), never a page — on the open organization's own row, made
     * or changed, encrypted by the catalog's word. For the portal's own code, which has checked who asked: Connect with
     * Atlassian's completion, by a manager of the organization, and the rotation of its refresh token, by nobody. In a
     * transaction of its own, committed when this returns: a rotated token must outlive a caller's rollback, or Atlassian
     * would hold a token the portal no longer has.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun putPortalKey(
        key: String,
        value: String,
    ) {
        require(key in PORTAL_WRITTEN) { "$key is not a setting the portal writes itself" }
        val entry = SettingsCatalog.entry(key) ?: error("$key is not in the settings catalog")
        val (orgId, _) = placeFor(SettingLevel.ORG)
        val stored = if (entry.encrypted) encryptionService.encrypt(value) else value
        val row = repository.findAllByKey(key).firstOrNull { it.orgId == orgId && it.projectId == null }
        if (row != null) {
            row.encrypted = entry.encrypted
            row.value = stored
            repository.save(row)
        } else {
            insert(SettingsEntry(key = key, value = stored, category = entry.category, encrypted = entry.encrypted, orgId = orgId))
        }
        changed(key)
    }

    /**
     * Changes the open organization's row of [key] — one the portal writes itself — to [value], only while the row is there
     * and its value, decrypted, still [holds]: read afresh, in a transaction of its own, whatever a caller's transaction saw.
     * False, and nothing written, when it is gone or changed — a Disconnect or a new connection got there first.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun replacePortalKey(
        key: String,
        value: String,
        holds: (String) -> Boolean,
    ): Boolean {
        require(key in PORTAL_WRITTEN) { "$key is not a setting the portal writes itself" }
        val entry = SettingsCatalog.entry(key) ?: error("$key is not in the settings catalog")
        val (orgId, _) = placeFor(SettingLevel.ORG)
        val row = repository.findAllByKey(key).firstOrNull { it.orgId == orgId && it.projectId == null } ?: return false
        if (!holds(decrypted(row))) return false
        row.encrypted = entry.encrypted
        row.value = if (entry.encrypted) encryptionService.encrypt(value) else value
        repository.save(row)
        changed(key)
        return true
    }

    /** Deletes the open organization's row of [key], one the portal writes itself ([putPortalKey]); false when it has none. */
    @Transactional
    fun removePortalKey(key: String): Boolean {
        require(key in PORTAL_WRITTEN) { "$key is not a setting the portal writes itself" }
        val (orgId, _) = placeFor(SettingLevel.ORG)
        val row = repository.findAllByKey(key).firstOrNull { it.orgId == orgId && it.projectId == null } ?: return false
        repository.delete(row)
        changed(key)
        return true
    }

    /**
     * The portal's own write of server setting [key] — one it may set itself, at a new installation's first start
     * ([PORTAL_WRITTEN_PLATFORM]) — to [value] on the platform's row, made or changed, only while the row's value now [holds]
     * (null for no row): false, and nothing written, otherwise. Checked as a page's save is ([validated]). For the start's own
     * code, which runs as nobody.
     */
    @Transactional
    fun putPlatformByPortal(
        key: String,
        value: String,
        holds: (String?) -> Boolean,
    ): Boolean {
        require(key in PORTAL_WRITTEN_PLATFORM) { "$key is not a server setting the portal writes itself" }
        val entry = SettingsCatalog.entry(key) ?: error("$key is not in the settings catalog")
        val row = repository.findAllByKey(key).firstOrNull { it.orgId == null && it.projectId == null }
        if (!holds(row?.value)) return false
        val checked = validated(key, value)
        if (row != null) {
            row.value = checked
            repository.save(row)
        } else {
            insert(SettingsEntry(key = key, value = checked, category = entry.category, encrypted = false))
        }
        changed(key)
        return true
    }

    /**
     * Sets server setting [key] — a key whose catalog home is the platform, else [NotAServerSetting] (400) — on the platform's
     * row, for the platform admin panel (`/admin/settings`): as [put] sets a key, with the same checks, encryption
     * and eviction. For a platform ADMIN alone, who needs no tenant: the platform's rows are no tenant's.
     */
    @Transactional
    fun putPlatform(
        key: String,
        request: SettingEntryRequest,
    ): SettingsResponse {
        requirePlatformAdmin(key, "change")
        val entry = SettingsCatalog.entry(key)?.takeIf { it.homeLevel == SettingLevel.PLATFORM } ?: throw NotAServerSetting(key)
        return write(entry, SettingLevel.PLATFORM, request)
    }

    /**
     * The platform admin panel's Save changes: each server setting set as [putPlatform] sets it, in this one transaction, so
     * one refused change — an organization's key, a value that does not validate — leaves every key as it was. Each key once,
     * each with a value: a server setting has no level above it to reset to.
     */
    @Transactional
    fun savePlatform(changes: List<SettingChange>) {
        require(changes.isNotEmpty()) { "Nothing to save" }
        require(changes.map { it.key }.toSet().size == changes.size) { "Each setting is named once in a save" }
        changes.forEach { change ->
            require(!change.reset && change.value != null) { "${change.key} needs a value: a server setting has nothing to reset to" }
        }
        changes.forEach { change -> putPlatform(change.key, SettingEntryRequest(change.value!!)) }
    }

    /**
     * Changes the platform's row [id] — one the catalog does not place, the panel's "Other settings" — as [update] changes a
     * row: any other row is not found (404) here. For a platform ADMIN alone.
     */
    @Transactional
    fun updatePlatformRow(
        id: UUID,
        request: UpdateSettingsRequest,
    ): SettingsResponse {
        val entry = platformRowOrThrow(id)
        requirePlatformAdmin(entry.key, "change")
        return change(entry, request)
    }

    /** [entry]'s key set on [level] as [request] asks, the caller already allowed to: what [put] and [putPlatform] share. */
    private fun write(
        entry: SettingsCatalogEntry,
        level: SettingLevel,
        request: SettingEntryRequest,
    ): SettingsResponse {
        val key = entry.key
        val (orgId, projectId) = placeFor(level)
        requireAllowed(entry.category, key, request.value)
        val rows = repository.findAllByKey(key)
        val followsDefault =
            level == SettingLevel.PROJECT && SettingsCatalog.mayBeProjectDefault(key) && rows.any { it.orgId == orgId && it.projectId == null }
        requireNotEmptyOverride(entry, level, request.value, followsDefault)
        requireOrganizationDefault(key, level, request.value)
        val row = rows.firstOrNull { it.orgId == orgId && it.projectId == projectId }
        val secret = entry.encrypted || row?.encrypted == true
        // A page shows a secret as its mask: sent back unchanged, the mask itself would be stored as the secret.
        require(!secret || request.value.trim() != MASKED_VALUE) { "Send the new value, not the masked one" }
        val value = validated(key, request.value)
        val saved =
            if (row != null) {
                row.encrypted = entry.encrypted
                row.value = if (entry.encrypted) encryptionService.encrypt(value) else value
                row.description = request.description ?: row.description
                repository.save(row)
            } else {
                insert(
                    SettingsEntry(
                        key = key,
                        value = if (entry.encrypted) encryptionService.encrypt(value) else value,
                        category = entry.category,
                        encrypted = entry.encrypted,
                        description = request.description,
                        orgId = orgId,
                        projectId = projectId,
                    ),
                )
            }
        changed(key)
        events?.publishEvent(SettingSaved(key, level, orgId, projectId))
        return saved.toResponse()
    }

    /**
     * A page's Save changes: each change set ([put]) or reset ([reset] on a project's page, [removeDefault] on an
     * organization's) in this one transaction, so one refused change leaves every key as it was. Each key once, and each
     * change either a value or a reset; the server's page saves on the platform admin panel instead.
     */
    @Transactional
    fun saveAll(
        level: SettingLevel,
        changes: List<SettingChange>,
    ) {
        require(level != SettingLevel.PLATFORM) { "The server's settings are saved on the platform admin panel" }
        require(changes.isNotEmpty()) { "Nothing to save" }
        require(changes.map { it.key }.toSet().size == changes.size) { "Each setting is named once in a save" }
        changes.forEach { change ->
            require((change.value != null) != change.reset) { "${change.key} is either set to a value or reset, not both nor neither" }
        }
        // Where documents are kept is checked against the other settings of the page (S3's keys, region and bucket), so it
        // is saved after them: S3 set up and chosen in one Save changes is then accepted, in whatever order the page sent it.
        changes.sortedBy { it.key == DeliverySettingKeys.DOC_STORAGE_TARGETS }.forEach { change ->
            when {
                !change.reset -> put(change.key, level, SettingEntryRequest(change.value!!))
                level == SettingLevel.PROJECT -> reset(change.key)
                else -> removeDefault(change.key)
            }
        }
    }

    /**
     * Reset to organization: deletes the open project's own row of [key], so the project reads its organization's value
     * again — an organization's key a project overrides, or a project's key its organization holds a default of
     * ([SettingsCatalog.mayBeProjectDefault]); for the latter only while the organization has its row, as there is nothing
     * else to reset to. Any other row is not deleted here — the pages never delete a key's row on its own level.
     */
    @Transactional
    fun reset(key: String) {
        val entry = SettingsCatalog.entry(key) ?: throw IllegalArgumentException("Unknown setting '$key'")
        require(entry.overridable || SettingsCatalog.mayBeProjectDefault(key)) {
            "$key is not an organization's setting a project overrides, nor one the organization sets for its projects: there is nothing to reset it to"
        }
        requireMayChange(SettingLevel.PROJECT, key, "reset")
        val (orgId, projectId) = placeFor(SettingLevel.PROJECT)
        val rows = repository.findAllByKey(key)
        if (!entry.overridable) {
            require(rows.any { it.orgId == orgId && it.projectId == null }) { "$key has no value of the organization's to reset it to" }
        }
        val row =
            rows.firstOrNull { it.orgId == orgId && it.projectId == projectId } ?: throw NotFoundException("$key has no value of this project's own")
        deleteGuards.forEach { it.checkDeletable(row) }
        repository.delete(row)
        changed(key)
    }

    /**
     * Removes the open organization's default of a project's [key] ([SettingsCatalog.mayBeProjectDefault]): its projects
     * without a value of their own read the default in the code again, and those with one keep it. No other row of the key
     * is touched.
     */
    @Transactional
    fun removeDefault(key: String) {
        require(SettingsCatalog.mayBeProjectDefault(key)) {
            "$key is not a setting an organization sets for its projects: there is no default of it to remove"
        }
        requireMayChange(SettingLevel.ORG, key, "remove")
        val (orgId, _) = placeFor(SettingLevel.ORG)
        val row =
            repository.findAllByKey(key).firstOrNull { it.orgId == orgId && it.projectId == null }
                ?: throw NotFoundException("$key has no default of the organization's")
        deleteGuards.forEach { it.checkDeletable(row) }
        repository.delete(row)
        changed(key)
    }

    /**
     * Delivery and system settings may be saved empty — for some that is the choice their help describes ("leave empty to
     * turn it off"), and every other one then reads as its default. An integration token or URL may not: saved empty, the
     * integration would stop with nothing on the page saying why.
     */
    private fun requireAllowed(
        category: SettingsCategory,
        key: String,
        value: String,
    ) {
        require(value.isNotBlank() || category != SettingsCategory.INTEGRATION_TOKEN) { "$key cannot be saved empty" }
    }

    /**
     * A project's own row of its organization's setting, saved empty, does not fall back to the organization's value: it
     * reads as the default in code. Refused, but where empty is a value of its own
     * ([DeliverySettingsResolver.EMPTY_IS_A_VALUE]): Reset to organization gives a project its organization's value back.
     * The same for a project's own row of a project setting its organization holds a default of ([followsDefault]). So is
     * an organization's default for its projects saved empty, which its projects would read as the default in code:
     * removing it ([removeDefault]) says so. A token is never saved empty anyway ([requireAllowed]); a key's row on its own
     * level may be, as before.
     */
    private fun requireNotEmptyOverride(
        entry: SettingsCatalogEntry,
        level: SettingLevel,
        value: String,
        followsDefault: Boolean,
    ) {
        if (value.isNotBlank() || entry.key in DeliverySettingsResolver.EMPTY_IS_A_VALUE) return
        require(!SettingsCatalog.isOverride(entry.key, level) && !followsDefault) { "Reset to organization instead of saving it empty" }
        require(!SettingsCatalog.isProjectDefault(entry.key, level)) { "Remove the default instead of saving it empty" }
    }

    /**
     * Saves [row], a new one, flushed at once: a row of its key and level that another save made at the same moment —
     * neither saw the other's — is met here (`uq_settings_level_key`) rather than at the commit, and answered as a
     * conflict (409) instead of a 500. Any other broken constraint is let through as it is.
     */
    private fun insert(row: SettingsEntry): SettingsEntry =
        try {
            repository.save(row).also { repository.flush() }
        } catch (e: DataIntegrityViolationException) {
            throw if (violatedConstraint(e) == LEVEL_KEY_CONSTRAINT) IllegalStateException(SAVED_AT_THE_SAME_MOMENT, e) else e
        }

    /** The constraint [e] says was broken, as the database names it; null when it names none. */
    private fun violatedConstraint(e: DataIntegrityViolationException): String? =
        generateSequence<Throwable>(e) { it.cause }.filterIsInstance<ConstraintViolationException>().firstOrNull()?.constraintName

    /**
     * An organization's default for its projects is read by every one of them: an executor setting names no agent there,
     * as an agent serves one project ([PhaseExecutorPolicyService.organizationDefaultProblem]). Refused (400) on the pages and by
     * row id alike.
     */
    private fun requireOrganizationDefault(
        key: String,
        level: SettingLevel,
        value: String,
    ) {
        if (!SettingsCatalog.isProjectDefault(key, level)) return
        PhaseExecutorPolicyService.organizationDefaultProblem(key, value)?.let { throw IllegalArgumentException(it) }
    }

    /**
     * [value] as [key] is stored: a secret the catalog knows without the whitespace around it — a pasted trailing space in
     * the SMTP password broke the mail server's sign-in (535), and no token or password of a service has any — then through
     * every check. On every save of the pages, the rows API and the admin panel.
     */
    private fun validated(
        key: String,
        value: String,
    ): String {
        val given = if (SettingsCatalog.entry(key)?.encrypted == true) value.trim() else value
        return validators.fold(given) { v, validator -> validator.validate(key, v) }
    }

    /**
     * After [key] changed, once the change is committed: the resolver forgets what it cached, and an interval's job takes
     * the new cadence without a restart. Evicted inside the transaction, a read in between — another request, a job —
     * would cache the old row again until the next write. With no transaction open, at once. Until then the transaction
     * reads [key] as it wrote it ([SettingsWrittenNow]).
     */
    private fun changed(key: String) {
        SettingsWrittenNow.mark(key)
        val apply = {
            deliverySettingsResolver.evict()
            if (key in DeliveryScheduleManager.INTERVAL_KEYS) deliveryScheduleManager.reschedule(key)
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return apply()
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() = apply()
            },
        )
    }

    /**
     * [entry]'s value as it was saved, decrypted when it is a secret — for a reader that found the row itself. A secret
     * that does not open fails loudly, naming the row's key, organization and project ([EncryptionService.decrypt]).
     */
    fun decrypted(entry: SettingsEntry): String =
        if (entry.encrypted) {
            encryptionService.decrypt(entry.value) { SecretPlaces.setting(entry.key, entry.orgId, entry.projectId) }
        } else {
            entry.value
        }

    /**
     * Of [rows], the ones the caller sees on the settings API: of those the open tenant sees ([SettingsLookup.visibleTo]), the
     * organization's and its projects' to its MANAGER — a platform ADMIN who does not manage the organization sees none of
     * them. The server's rows are nobody's here, a platform ADMIN's included: they are changed at `/admin/settings`
     * ([putPlatform], [updatePlatformRow]).
     */
    private fun seen(rows: List<SettingsEntry>): List<SettingsEntry> {
        if (!Caller.isManager()) return emptyList()
        return lookup.visibleTo(rows).filter { it.level != SettingLevel.PLATFORM }
    }

    /** The platform's row [id]; any other row is not found, as one that does not exist. */
    private fun platformRowOrThrow(id: UUID): SettingsEntry =
        repository.findById(id).orElse(null)?.takeIf { it.level == SettingLevel.PLATFORM } ?: throw NotFoundException("Server setting not found: $id")

    /** The row [id] names, when the caller sees it ([seen]); any other row is not there for them, as if it did not exist. */
    private fun findOrThrow(id: UUID): SettingsEntry =
        repository
            .findById(id)
            .orElse(null)
            ?.takeIf { seen(listOf(it)).isNotEmpty() }
            ?: throw NotFoundException("Settings entry not found: $id")

    /** Refuses a key the portal writes itself ([putPortalKey]) to the settings API: its value is a connection's, not a page's. */
    private fun requireNotPortalWritten(key: String) =
        require(key !in PORTAL_WRITTEN) { "$key is set by Connect with Atlassian in Organization settings → Connections → Jira" }

    /**
     * Refuses to [action] ("change", "reset" or "remove") the row of [key] on [level] on the settings API
     * unless the caller may: an organization's or a project's setting is the organization's MANAGER's, and a project's row
     * is its PROJECT_MANAGER's and LEAD's too ([Roles.PROJECT_SETTINGS]) — a project's own key, or its own value of an
     * organization's connection — but for the sections that stay the organization manager's
     * ([SettingsCatalog.ORGANIZATION_MANAGERS_SECTIONS]) and a key the catalog does not know. A server setting is nobody's
     * here — the platform admin panel changes it ([requirePlatformAdmin]). The refusal names the key and the action, never a value.
     */
    private fun requireMayChange(
        level: SettingLevel,
        key: String,
        action: String,
    ) {
        if (mayChange(level, key)) return
        if (level == SettingLevel.PLATFORM) throw AccessDeniedException(SERVER_SETTINGS_MOVED)
        val runsProject = level == SettingLevel.PROJECT && runsProjectSettings()
        if (runsProject) {
            SettingsCatalog.entry(key)?.section?.let(SettingsCatalog.ORGANIZATION_MANAGERS_SECTIONS::get)?.let {
                throw AccessDeniedException("Only an organization manager changes $it")
            }
        }
        throw AccessDeniedException(
            if (level == SettingLevel.PROJECT && !runsProject) {
                "Only a manager of the organization, or a Project Manager or Lead of the project, may $action the setting '$key'"
            } else {
                "Only a manager of the organization may $action the setting '$key'"
            },
        )
    }

    /**
     * A project's addresses for a connection — `JIRA_URL`, `TEST_SERVER_BASE_URL`, those inside a source connector's
     * settings ([OutboundAddressSettings.FIELDS]) — are changed by a manager of the organization alone: a project signs in
     * with its organization's credentials wherever it has none of its own, and an address a Project Manager or Lead pointed
     * elsewhere would hand those credentials to whatever answers there. They keep every other field, and may save the
     * addresses the project reads [now]; a reset to the organization's is theirs too.
     */
    private fun requireAddressesKept(
        key: String,
        value: String,
        now: String?,
    ) {
        if (key !in OutboundAddressSettings.FIELDS || Caller.isManager()) return
        if (OutboundAddressSettings.addressesOf(key, value) == OutboundAddressSettings.addressesOf(key, now.orEmpty())) return
        throw AccessDeniedException(
            "Only a manager of the organization changes the address in '$key' for a project: the project signs in there with " +
                "the organization's credentials",
        )
    }

    /** Refuses to [action] server setting [key] unless the caller is a platform ADMIN: the panel's entry points check it themselves. */
    private fun requirePlatformAdmin(
        key: String,
        action: String,
    ) {
        if (!Caller.isAdmin()) throw AccessDeniedException("Only the platform's administrator may $action the server setting '$key'")
    }

    /** Where a new row of [level] goes: no organization for the platform, the open organization, the open project. */
    private fun placeFor(level: SettingLevel): Pair<UUID?, UUID?> {
        val tenant = lookup.tenant()
        return when (level) {
            SettingLevel.PLATFORM -> null to null
            SettingLevel.ORG -> (tenant ?: throw IllegalArgumentException("Open an organization to add its settings")).orgId to null
            SettingLevel.PROJECT -> {
                val projectId = tenant?.projectId ?: throw IllegalArgumentException("Open a project to add its settings")
                tenant.orgId to projectId
            }
        }
    }

    private fun SettingsEntry.toResponse(): SettingsResponse =
        SettingsResponse(
            id = id.toString(),
            key = key,
            value = if (encrypted) MASKED_VALUE else value,
            hasValue = value.isNotBlank(),
            category = category,
            encrypted = encrypted,
            description = description,
            createdAt = createdAt,
            updatedAt = updatedAt,
            level = level,
        )

    companion object {
        /** The keys only the portal's own code writes ([putPortalKey]): Connect with Atlassian's row. */
        val PORTAL_WRITTEN: Set<String> = setOf(IntegrationKeys.JIRA_OAUTH)

        /**
         * The server settings the portal sets itself ([putPlatformByPortal]): the session sandbox's switch, which a new
         * installation's first start turns on where the sandbox can run
         * ([com.synder.cruise.delivery.process.NewInstallationSandbox]).
         */
        val PORTAL_WRITTEN_PLATFORM: Set<String> = setOf(DeliverySettingKeys.SESSION_SANDBOX)

        /**
         * Whether the caller may change the row of [key] on [level] on the settings API — the rule [requireMayChange] refuses
         * by: an organization's or a project's setting is the organization's MANAGER's, and a project's row is its
         * PROJECT_MANAGER's and LEAD's too, but for the sections that stay the organization manager's and a key the catalog
         * does not know. A server setting is nobody's here.
         */
        fun mayChange(
            level: SettingLevel,
            key: String,
        ): Boolean =
            when {
                level == SettingLevel.PLATFORM -> false
                Caller.isManager() -> true
                level == SettingLevel.PROJECT && runsProjectSettings() ->
                    SettingsCatalog.entry(key)?.section?.let { it !in SettingsCatalog.ORGANIZATION_MANAGERS_SECTIONS } == true
                else -> false
            }

        /** Whether the caller holds a project role that changes the request's project's settings ([Roles.PROJECT_SETTINGS]). */
        fun runsProjectSettings(): Boolean = Roles.PROJECT_SETTINGS.any(Caller::hasRole)

        /** A key is set once per level. */
        private const val LEVEL_KEY_CONSTRAINT = "uq_settings_level_key"

        private const val SAVED_AT_THE_SAME_MOMENT = "The setting was saved by someone else at the same moment: reload and try again"
    }
}
