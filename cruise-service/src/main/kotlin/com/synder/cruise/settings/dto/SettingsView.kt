package com.synder.cruise.settings.dto

import com.synder.cruise.settings.domain.SettingLevel

/**
 * One settings page ([page]): project settings (the open project's keys, and its organization's connections, which it
 * inherits or overrides), organization settings → Connections, or the server's settings. [entries] are the catalog's
 * keys of the page, in its order; [unknown] the rows on the page's level the catalog does not place there, edited by id.
 */
data class SettingsView(
    val page: SettingLevel,
    /** The project page's project; null on the other pages. */
    val project: SettingsViewProject?,
    /** The organization of the project and organization pages; null on the server's. */
    val organization: SettingsViewOrganization?,
    val entries: List<SettingsViewEntry>,
    val unknown: List<SettingsViewRow>,
    /** On the project page: the organization's other projects whose Jira sync takes this project's issues too. */
    val jiraSyncOverlaps: List<JiraSyncOverlap> = emptyList(),
    /**
     * On the organization's page: every project's key the organization may hold for its projects, in the catalog's order —
     * its default (source ORG) where it has a row, else none (source DEFAULT) — each with the projects that set their own
     * ([SettingsViewEntry.overriddenIn]). Empty on the other pages.
     */
    val projectDefaults: List<SettingsViewEntry> = emptyList(),
)
