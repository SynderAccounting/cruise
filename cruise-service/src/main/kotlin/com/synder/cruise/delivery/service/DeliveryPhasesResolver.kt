package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.isQaPhase
import org.springframework.stereotype.Component

/** Resolves the ordered phase set for a Jira issue type from `delivery.phases-by-issue-type`. */
@Component
class DeliveryPhasesResolver(
    private val settings: DeliverySettingsResolver,
    /** Whether the organization has QA ([QaFeature]); null only in tests that build this by hand, which have QA. */
    private val qa: QaFeature? = null,
) {
    /**
     * @param labels the issue's Jira labels. An issue carrying the configured dev-testing label is tested by
     *   its developer, so it gets no QA phases and its REVIEW is the last one — approving that closes the
     *   task. Read only when the issue actually has labels, which keeps the setting lookup off the path of
     *   every label-less caller. In an organization without QA every task is dev-tested so ([QaFeature]).
     */
    fun phasesFor(
        issueType: String?,
        labels: List<String> = emptyList(),
    ): List<DeliveryPhase> {
        val map = settings.getStringListMap(DeliverySettingKeys.PHASES_BY_ISSUE_TYPE, emptyMap())
        val names =
            issueType?.let { t -> map.entries.firstOrNull { it.key.equals(t, ignoreCase = true) }?.value }
                ?: map["Default"]
        val full = DeliveryPhase.entries.filter { it != DeliveryPhase.DONE }
        val byType =
            if (names.isNullOrEmpty()) {
                full
            } else {
                val set =
                    names
                        .mapNotNull { runCatching { DeliveryPhase.valueOf(it.trim().uppercase()) }.getOrNull() }
                        .filterNot { it == DeliveryPhase.DONE }
                        .toSet()
                // A type may legitimately omit IMPLEMENT (e.g. a research-only Jira task); only an all-invalid
                // config falls back to the full set so a task always has at least one phase.
                if (set.isEmpty()) full else DeliveryPhase.entries.filter { it != DeliveryPhase.DONE && it in set }
            }
        // An organization without QA: whatever the label, no QA phase — REVIEW is the last one and closes the task.
        if (qa?.enabled() == false) return byType.filterNot { it.isQaPhase }.ifEmpty { full.filterNot { it.isQaPhase } }
        if (labels.isEmpty()) return byType
        val devTestingLabel = settings.getString(DeliverySettingKeys.QA_DEV_TESTING_LABEL, "")
        if (!QaPhasePermission.devTested(labels, devTestingLabel)) return byType
        val withoutQa = byType.filterNot { it.isQaPhase }
        // Same rule as the all-invalid fallback above: a task must always have at least one phase, so a type
        // configured as QA-only keeps what it asked for rather than being emptied by the label.
        return withoutQa.ifEmpty { byType }
    }
}
