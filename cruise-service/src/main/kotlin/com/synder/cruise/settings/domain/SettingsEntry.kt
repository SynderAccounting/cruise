package com.synder.cruise.settings.domain

import com.synder.cruise.shared.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.util.UUID

@Entity
@Table(name = "settings")
class SettingsEntry(
    @Column(nullable = false, length = 100)
    val key: String,
    /** Text: a connector's section, with its link rules and recipes, runs past what a varchar held. */
    @Column(nullable = false, columnDefinition = "text")
    var value: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    val category: SettingsCategory,
    /**
     * Whether [value] is stored encrypted: the catalog's word for a key it knows, set on every write
     * ([com.synder.cruise.settings.service.SettingsService]) — a row a raw create stored in the clear before that rule
     * is encrypted at its next change.
     */
    @Column(nullable = false)
    var encrypted: Boolean = false,
    @Column(length = 500)
    var description: String? = null,
    /** The organization the row belongs to; null for a platform row. */
    @Column(name = "org_id")
    val orgId: UUID? = null,
    /** The project the row belongs to; null for a platform or an organization row. */
    @Column(name = "project_id")
    val projectId: UUID? = null,
) : BaseEntity() {
    /** Which of the three levels the row is on. */
    val level: SettingLevel
        get() =
            when {
                orgId == null -> SettingLevel.PLATFORM
                projectId == null -> SettingLevel.ORG
                else -> SettingLevel.PROJECT
            }
}
