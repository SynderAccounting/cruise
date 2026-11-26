package com.synder.cruise.delivery.docs

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.settings.service.SettingValidator
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component

/**
 * Refuses choosing S3 for documents ([DeliverySettingKeys.DOC_STORAGE_TARGETS]) while S3 cannot be reached at all: the
 * access key, the secret key, the region and the bucket are not all set for whoever saves — and says which are missing.
 * A phase whose document has nowhere to go stops, so the choice is not offered before it can work.
 *
 * A value that already had S3 keeps it: what was chosen can be saved again beside another target, or taken off.
 */
@Component
class DocumentStorageChoice(
    private val settings: DeliverySettingsResolver,
    /** Asked for when a value is checked, not when this is made: the resolver is made of the service that holds the validators. */
    private val credentials: ObjectProvider<CredentialResolver>,
) : SettingValidator {
    private val mapper = ObjectMapper()

    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != DeliverySettingKeys.DOC_STORAGE_TARGETS || !names(listed(value)).contains(DocumentStorageTargets.S3)) return value
        if (names(settings.getList(key, emptyList())).contains(DocumentStorageTargets.S3)) return value
        val missing = missing()
        require(missing.isEmpty()) { refusal(missing) }
        return value
    }

    /** What S3 still needs before a document can be written there, by the names Settings → Files shows; none when it is all set. */
    fun missing(): List<String> {
        val keys = credentials.getObject()
        return listOfNotNull(
            ACCESS_KEY.takeIf { keys.resolveOrNull(DeliverySettingKeys.S3_ACCESS_KEY).isNullOrBlank() },
            SECRET_KEY.takeIf { keys.resolveOrNull(DeliverySettingKeys.S3_SECRET_KEY).isNullOrBlank() },
            REGION.takeIf { settings.getString(DeliverySettingKeys.S3_REGION, "").isBlank() },
            BUCKET.takeIf { settings.getString(DeliverySettingKeys.S3_BUCKET, "").isBlank() },
        )
    }

    /** The entries of a list as it is saved — a JSON array of strings; none for a value that is not one. */
    private fun listed(value: String): List<String> =
        runCatching { mapper.readTree(value) }
            .getOrNull()
            ?.takeIf { it.isArray }
            ?.map { it.asText() }
            .orEmpty()

    private fun names(entries: List<String>): Set<String> = entries.map { it.trim().uppercase() }.toSet()

    companion object {
        const val ACCESS_KEY = "Access key"
        const val SECRET_KEY = "Secret key"
        const val REGION = "Region"
        const val BUCKET = "Bucket"

        /** What refusing S3 says while [missing] are not set. */
        fun refusal(missing: List<String>): String =
            "S3 Storage cannot be chosen yet: set its ${missing.joinToString(
                ", ",
            )} under Files first — without ${if (missing.size == 1) "it" else "them"} " +
                "a document has nowhere to go"
    }
}
