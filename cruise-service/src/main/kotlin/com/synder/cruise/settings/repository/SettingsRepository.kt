package com.synder.cruise.settings.repository

import com.synder.cruise.settings.domain.SettingsEntry
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface SettingsRepository : JpaRepository<SettingsEntry, UUID> {
    /** Every row of [key]: the platform's, and each organization's and project's that set it. */
    fun findAllByKey(key: String): List<SettingsEntry>

    /** Every row of each of [keys], in one query: what [findAllByKey] reads for each. */
    fun findAllByKeyIn(keys: Collection<String>): List<SettingsEntry>

    /** An organization's rows and its projects': what its settings pages show, and no other organization's. */
    fun findAllByOrgId(orgId: UUID): List<SettingsEntry>

    /** The platform's rows: the server's settings. */
    fun findAllByOrgIdIsNull(): List<SettingsEntry>
}
