package com.synder.cruise.delivery.config

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.stereotype.Component

/**
 * Refuses a repository list ([DeliverySettingKeys.TARGET_REPOS]) or a primary repository
 * ([DeliverySettingKeys.PRIMARY_REPO]) that holds something other than a name ([RepoNames]), saying which entry.
 */
@Component
class RepoNamesSetting : SettingValidator {
    private val mapper = ObjectMapper()

    override fun validate(
        key: String,
        value: String,
    ): String {
        when (key) {
            DeliverySettingKeys.TARGET_REPOS -> listed(value).firstOrNull { !RepoNames.isName(it) }?.let { refuse(key, it) }
            DeliverySettingKeys.PRIMARY_REPO -> value.trim().takeIf { it.isNotEmpty() && !RepoNames.isName(it) }?.let { refuse(key, it) }
        }
        return value
    }

    /** The entries of a list as it is saved — a JSON array of strings; none for a value that is not one, which names no repository either. */
    private fun listed(value: String): List<String> =
        runCatching { mapper.readTree(value) }
            .getOrNull()
            ?.takeIf { it.isArray }
            ?.map { it.asText() }
            .orEmpty()

    private fun refuse(
        key: String,
        entry: String,
    ): Nothing = throw IllegalArgumentException("$key: ${RepoNames.refusal(entry)}")
}
