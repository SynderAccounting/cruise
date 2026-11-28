package com.synder.cruise.integration

import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.settings.service.SettingsService
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * An integration's credential or address as the work running now uses it: a per-user override on this thread, else the
 * setting's row that applies ([SettingsLookup]). A key of an integration the organization may not use reads as unset
 * ([IntegrationAvailability]): its saved rows stay, unused.
 */
@Component
class CredentialResolver(
    private val lookup: SettingsLookup,
    private val settingsService: SettingsService,
    private val availability: IntegrationAvailability,
) {
    companion object {
        private val overrides = ThreadLocal<Map<String, String>>()

        /**
         * Runs [block] with per-user credential overrides in force on the current thread, and returns its
         * value. The one key given today is GITHUB_TOKEN: a person's token for the task's project.
         *
         * Thread-local, so it only covers work done on this thread — see [com.synder.cruise.delivery.service.TaskGitHubIdentityService].
         */
        fun <T> withCredentials(
            credentials: Map<String, String>,
            block: () -> T,
        ): T {
            val previous = overrides.get()
            overrides.set(credentials)
            return try {
                block()
            } finally {
                if (previous != null) overrides.set(previous) else overrides.remove()
            }
        }

        /** The override in force on this thread for [key], if any. */
        fun overrideOf(key: String): String? = overrides.get()?.get(key)

        /**
         * Runs [block] with the override for [key] lifted — that one credential falls back to the portal's
         * own configured value while every other override stays in force — and returns its value.
         *
         * This is how a per-user token is kept to the operations it belongs on. Counting approvals or reading
         * CI leaves no trace on GitHub and gains nothing from running as a person, but it does inherit their
         * token's blind spots: a fine-grained PAT that cannot see the repository answers 404, and a number
         * nobody's account has anything to do with silently stops being read.
         */
        fun <T> withoutOverride(
            key: String,
            block: () -> T,
        ): T {
            val previous = overrides.get()
            if (previous == null || key !in previous) return block()
            overrides.set(previous - key)
            return try {
                block()
            } finally {
                overrides.set(previous)
            }
        }
    }

    fun resolve(key: String): String {
        // Check ThreadLocal override first
        val override = overrides.get()?.get(key)
        if (override != null) return override
        Integration.ofKey(key)?.takeUnless(availability::isAvailable)?.let { integration ->
            throw IntegrationException(integration.title, "${integration.title} is not available for this organization")
        }

        val entry =
            lookup.effective(key)
                ?: throw IntegrationException("CredentialResolver", "Settings key '$key' not found")

        val value = settingsService.decrypted(entry)
        if (value.isBlank()) {
            throw IntegrationException("CredentialResolver", "Settings key '$key' has empty value — configure it in Settings")
        }
        return value
    }

    fun resolveOrNull(key: String): String? {
        val override = overrides.get()?.get(key)
        if (override != null) return override
        if (!availability.isAvailableKey(key)) return null

        val entry = lookup.effective(key) ?: return null
        return settingsService.decrypted(entry).ifBlank { null }
    }
}
