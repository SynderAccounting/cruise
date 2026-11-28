package com.synder.cruise.settings.service

import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.integration.Integration
import com.synder.cruise.integration.IntegrationAvailability
import com.synder.cruise.security.Caller
import com.synder.cruise.settings.domain.SettingFeature
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsCatalog
import com.synder.cruise.settings.domain.SettingsCatalogEntry
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.dto.MASKED_VALUE
import com.synder.cruise.settings.dto.SettingSource
import com.synder.cruise.settings.dto.SettingsView
import com.synder.cruise.settings.dto.SettingsViewEntry
import com.synder.cruise.settings.dto.SettingsViewInherited
import com.synder.cruise.settings.dto.SettingsViewOrganization
import com.synder.cruise.settings.dto.SettingsViewProject
import com.synder.cruise.settings.dto.SettingsViewRow
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * The three settings pages, each built from [SettingsCatalog] and the rows of its level. A page reads its own
 * organization's rows, or the platform's, and nobody else's: the project page ([view]) is the organization's MANAGER's and
 * the project's PROJECT_MANAGER's and LEAD's, the organization page its MANAGER's alone, and neither carries a platform row; the
 * server's page ([platformView]) is the platform ADMIN's, on the admin panel.
 */
@Service
class SettingsViewService(
    private val repository: SettingsRepository,
    private val lookup: SettingsLookup,
    private val settingsService: SettingsService,
    private val projects: ProjectRepository,
    private val organizations: OrganizationRepository,
    private val jiraSyncOverlaps: JiraSyncOverlaps,
    /** Whether the organization has QA: without it the QA settings are left off both pages. */
    private val qa: QaFeature,
    /** The integrations the organization may use: the keys of any other are left off both pages, their rows kept. */
    private val integrations: IntegrationAvailability,
) {
    /** A project's or an organization's page; the server's is the platform admin panel's ([platformView]), refused here (400). */
    @Transactional(readOnly = true)
    fun view(page: SettingLevel): SettingsView =
        when (page) {
            SettingLevel.PROJECT -> projectPage()
            SettingLevel.ORG -> organizationPage()
            SettingLevel.PLATFORM -> throw IllegalArgumentException(SERVER_SETTINGS_MOVED)
        }

    /** The server's own settings, for the platform admin panel (`GET /api/admin/settings`): a platform ADMIN's alone. */
    @Transactional(readOnly = true)
    fun platformView(): SettingsView = serverPage()

    /**
     * The open project's keys, and its organization's: each from the project's own row, else the organization's — with the
     * organization's other projects whose Jira sync would take this project's issues ([JiraSyncOverlaps]). Under a project's
     * own row, the organization's value of the key: of an organization's key, set or not; of a project's, when the
     * organization holds a default of it ([SettingsCatalog.mayBeProjectDefault]) — what Reset to organization gives back.
     */
    private fun projectPage(): SettingsView {
        requireProjectManager()
        val tenant = lookup.tenant()?.takeIf { it.projectId != null } ?: throw IllegalArgumentException("Open a project to see its settings")
        val project =
            projects.findById(tenant.projectId!!).orElse(null)?.takeIf { it.orgId == tenant.orgId }
                ?: throw NotFoundException("Project not found: ${tenant.projectId}")
        val rows = repository.findAllByOrgId(tenant.orgId)
        val own = rows.filter { it.projectId == tenant.projectId }.associateBy { it.key }
        val inherited = rows.filter { it.projectId == null }.associateBy { it.key }
        val entries =
            ofTheOrganization(SettingsCatalog.entries.filter { it.homeLevel != SettingLevel.PLATFORM }).map { entry ->
                val projectRow = own[entry.key]
                val orgRow = inherited[entry.key]
                when {
                    projectRow != null ->
                        entryOf(
                            entry,
                            projectRow,
                            SettingSource.PROJECT,
                            inherited =
                                when {
                                    entry.homeLevel == SettingLevel.ORG -> inheritedOf(entry, orgRow)
                                    orgRow != null && SettingsCatalog.mayBeProjectDefault(entry.key) -> inheritedOf(entry, orgRow)
                                    else -> null
                                },
                        )
                    orgRow != null -> entryOf(entry, orgRow, SettingSource.ORG)
                    else -> entryOf(entry, null, SettingSource.DEFAULT)
                }
            }
        return SettingsView(
            page = SettingLevel.PROJECT,
            project = projectOf(project),
            organization = organizationOf(tenant),
            entries = entries,
            unknown = own.values.filterNot(::placed).map(::rowOf),
            jiraSyncOverlaps = jiraSyncOverlaps.of(tenant),
        )
    }

    /**
     * The organization's connections, each with the projects that override it; and every project's key it may hold for its
     * projects ([SettingsCatalog.mayBeProjectDefault]) — its default where it has a row, else none — each with the projects
     * that set their own.
     */
    private fun organizationPage(): SettingsView {
        requireManager()
        val tenant = lookup.tenant() ?: throw IllegalArgumentException("Open an organization to see its settings")
        val rows = repository.findAllByOrgId(tenant.orgId)
        val orgRows = rows.filter { it.projectId == null }
        val byKey = orgRows.associateBy { it.key }
        val itsProjects = projects.findByOrgIdOrderByCreatedAtAsc(tenant.orgId)
        val overriders =
            rows
                .filter { it.projectId != null && SettingsCatalog.isOverride(it.key, it.level) }
                .groupBy({ it.key }, { it.projectId!! })
        val entries =
            ofTheOrganization(SettingsCatalog.of(SettingLevel.ORG)).map { entry ->
                val row = byKey[entry.key]
                val overriding = overriders[entry.key].orEmpty().toSet()
                entryOf(
                    entry,
                    row,
                    if (row != null) SettingSource.ORG else SettingSource.DEFAULT,
                    overriddenIn = itsProjects.filter { it.id in overriding }.map(::projectOf),
                )
            }
        val ownValues = rows.filter { it.projectId != null }.groupBy({ it.key }, { it.projectId!! })
        val projectDefaults =
            ofTheOrganization(SettingsCatalog.entries.filter { SettingsCatalog.mayBeProjectDefault(it.key) }).map { entry ->
                val row = byKey[entry.key]
                val setTheirOwn = ownValues[entry.key].orEmpty().toSet()
                entryOf(
                    entry,
                    row,
                    if (row != null) SettingSource.ORG else SettingSource.DEFAULT,
                    overriddenIn = itsProjects.filter { it.id in setTheirOwn }.map(::projectOf),
                )
            }
        return SettingsView(
            page = SettingLevel.ORG,
            project = null,
            organization = organizationOf(tenant),
            entries = entries,
            unknown = orgRows.filterNot(::placed).map(::rowOf),
            projectDefaults = projectDefaults,
        )
    }

    /** The server's own settings: the platform's rows. */
    private fun serverPage(): SettingsView {
        if (!Caller.isAdmin()) throw AccessDeniedException("Only the platform's administrator sees the server's settings")
        val rows = repository.findAllByOrgIdIsNull()
        val byKey = rows.associateBy { it.key }
        val entries =
            SettingsCatalog.of(SettingLevel.PLATFORM).map { entry ->
                val row = byKey[entry.key]
                entryOf(entry, row, if (row != null) SettingSource.PLATFORM else SettingSource.DEFAULT)
            }
        return SettingsView(
            page = SettingLevel.PLATFORM,
            project = null,
            organization = null,
            entries = entries,
            unknown = rows.filterNot(::placed).map(::rowOf),
        )
    }

    /**
     * [entries] but a part of the product the organization does not have: the QA ones without QA, and the keys of an
     * integration it may not use ([IntegrationAvailability]) — their rows stay, unshown, and are not "other settings" either.
     */
    private fun ofTheOrganization(entries: List<SettingsCatalogEntry>): List<SettingsCatalogEntry> {
        val qaOn = qa.enabled()
        val tenant = lookup.tenant()
        val available = integrations.availableTo(tenant?.orgId).toSet()
        return entries
            .filter { it.feature != SettingFeature.QA || qaOn }
            .filter { entry -> Integration.ofKey(entry.key)?.let { it in available } ?: true }
    }

    private fun requireManager() {
        if (!Caller.isManager()) throw AccessDeniedException("Only a manager of the organization sees its settings")
    }

    /**
     * The project page's readers: a manager of the organization, or a Project Manager or Lead of the open project — and a
     * demo account, which reads it without changing it.
     */
    private fun requireProjectManager() {
        if (!Caller.isManager() && !SettingsService.runsProjectSettings() && !Caller.isDemo()) {
            throw AccessDeniedException(PROJECT_PAGE_REFUSED)
        }
    }

    /**
     * Whether the catalog places [row] where it is: a key's row on its own level, a project's override of its organization's,
     * or an organization's default for its projects ([SettingsCatalog.isProjectDefault]) — shown under Defaults for projects.
     */
    private fun placed(row: SettingsEntry): Boolean {
        val entry = SettingsCatalog.entry(row.key) ?: return false
        return row.level == entry.homeLevel || SettingsCatalog.isOverride(row.key, row.level) || SettingsCatalog.isProjectDefault(row.key, row.level)
    }

    private fun entryOf(
        entry: SettingsCatalogEntry,
        row: SettingsEntry?,
        source: SettingSource,
        inherited: SettingsViewInherited? = null,
        overriddenIn: List<SettingsViewProject> = emptyList(),
    ): SettingsViewEntry =
        SettingsViewEntry(
            key = entry.key,
            section = entry.section.id,
            editor = entry.editor,
            homeLevel = entry.homeLevel,
            overridable = entry.overridable,
            encrypted = entry.encrypted,
            feature = entry.feature,
            source = source,
            rowId = row?.id,
            value = row?.let { shown(it, entry.encrypted) },
            hasValue = row?.let(::isSet) ?: false,
            description = row?.description,
            updatedAt = row?.updatedAt,
            inherited = inherited,
            overriddenIn = overriddenIn,
        )

    private fun inheritedOf(
        entry: SettingsCatalogEntry,
        row: SettingsEntry?,
    ) = SettingsViewInherited(rowId = row?.id, value = row?.let { shown(it, entry.encrypted) }, hasValue = row?.let(::isSet) ?: false)

    /** A row the catalog does not place: a known secret's — a project row of a Slack token, say — masked all the same. */
    private fun rowOf(row: SettingsEntry) =
        SettingsViewRow(
            rowId = row.id!!,
            key = row.key,
            level = row.level,
            value = shown(row, secret = SettingsCatalog.entry(row.key)?.encrypted == true),
            hasValue = isSet(row),
            encrypted = row.encrypted,
            description = row.description,
            updatedAt = row.updatedAt,
        )

    /** [row]'s value as a page may show it: a secret — the row's say or the catalog's — masked when set, empty when not. */
    private fun shown(
        row: SettingsEntry,
        secret: Boolean,
    ): String =
        when {
            !row.encrypted && !secret -> row.value
            isSet(row) -> MASKED_VALUE
            else -> ""
        }

    private fun isSet(row: SettingsEntry): Boolean = settingsService.decrypted(row).isNotBlank()

    private fun projectOf(project: Project) = SettingsViewProject(id = project.id!!, key = project.key, name = project.name)

    private fun organizationOf(tenant: Tenant): SettingsViewOrganization {
        val organization = organizations.findById(tenant.orgId).orElse(null) ?: throw NotFoundException("Organization not found: ${tenant.orgId}")
        return SettingsViewOrganization(id = tenant.orgId, name = organization.name)
    }

    private companion object {
        const val PROJECT_PAGE_REFUSED =
            "Only a manager of the organization, or a Project Manager or Lead of the project, sees the project's settings"
    }
}
