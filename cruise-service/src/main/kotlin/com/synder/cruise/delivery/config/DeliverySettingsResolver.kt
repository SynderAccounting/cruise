package com.synder.cruise.delivery.config

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.settings.service.SettingsLookup
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/** Reads delivery.* settings with type coercion + fallback to built-in defaults. Cache cleared on write. */
@Component
class DeliverySettingsResolver(
    private val lookup: SettingsLookup,
) {
    private val mapper = ObjectMapper()
    private val cache = ConcurrentHashMap<String, Stored>()

    fun evict() = cache.clear()

    /**
     * The row's value as saved — empty included — or null when no level sets it. Cached per tenant until the next write, an
     * unset setting as well: most settings are unset, and each card of a list reads several of them. A setting the
     * transaction running now wrote is read as it wrote it, and not cached ([SettingsWrittenNow]).
     */
    private fun stored(key: String): String? {
        if (SettingsWrittenNow.contains(key)) return lookup.effective(key)?.value
        val cacheKey = lookup.cacheKey(key)
        cache[cacheKey]?.let { return it.value }
        return lookup.effective(key)?.value.also { cache[cacheKey] = Stored(it) }
    }

    /** A cached read of a setting: the row's [value], null when no level sets it. */
    private class Stored(
        val value: String?,
    )

    /** A value to use: a missing row and one saved empty both read as unset. */
    private fun raw(key: String): String? = stored(key)?.takeIf { it.isNotBlank() }?.let { forTheProject(key, it) }

    /**
     * The setting, or [default] when it is unset. Saved empty, a setting whose emptiness means something
     * ([EMPTY_IS_A_VALUE]) answers "" — what its help promises — and any other answers [default].
     */
    fun getString(
        key: String,
        default: String,
    ): String {
        val value = stored(key)
        val text =
            when {
                value == null -> default
                value.isNotBlank() -> value
                key in EMPTY_IS_A_VALUE -> ""
                else -> default
            }
        return forTheProject(key, text)
    }

    /**
     * [value] of [key] as the work running now uses it: the repositories' base becomes the open project's own directory
     * ([projectRoot]); every other setting is what it says. Both ways a value leaves the resolver — [getString] and [raw],
     * under every typed read — pass here.
     */
    private fun forTheProject(
        key: String,
        value: String,
    ): String = if (key == DeliverySettingKeys.REPOS_BASE_PATH) projectRoot(value) else value

    /**
     * `delivery.repos-base-path` is read per project: `{base}/.projects/{storage key}`. Every reader of the setting — clones,
     * worktrees, documents, snapshots, scratch, the Gradle home — gets the open project's own directory with no change of
     * its own. With no project open there is none to give: the platform's own work and an organization with no project
     * chosen are refused, and so is a project with an empty storage key — never handed the base itself.
     */
    private fun projectRoot(base: String): String {
        val tenant =
            lookup.tenant()?.takeIf { it.projectId != null }
                ?: throw IllegalStateException("No project is open: the repositories' base belongs to a project")
        val storage = tenant.storageKey
        check(storage.isNotEmpty()) {
            "Project ${tenant.projectId} has an empty storage key, so no directory of its own under the repositories' base"
        }
        require(STORAGE_KEY.matches(storage)) {
            "Project ${tenant.projectId} has a storage key that is not a directory name of its own: '$storage'"
        }
        return File(File(base, PROJECTS_DIR), storage).path
    }

    /**
     * The repositories' base itself, `delivery.repos-base-path` as the server's row says it — not the open project's
     * directory under it ([getString] answers that). What the session sandbox needs to tell the base from a tool's, and where
     * the organizations' skills live; [default] when no row sets it.
     */
    fun reposBase(default: String): String = stored(DeliverySettingKeys.REPOS_BASE_PATH)?.takeIf { it.isNotBlank() } ?: default

    /**
     * For settings that have no sensible built-in default — a wrong guess would silently act on the wrong
     * external system. Throws instead, naming the setting to fix.
     */
    fun requireString(key: String): String =
        raw(key) ?: throw IllegalStateException("Setting '$key' is not configured — set it in the portal settings")

    /**
     * The Jira project new issues are created in and synced from. Deliberately has no fallback: guessing it
     * would create issues in someone else's project.
     */
    fun jiraProjectKey(): String = requireString(DeliverySettingKeys.JIRA_PROJECT_KEY)

    /** Whether red CI on a watched PR gets an automatic fix session. */
    fun prFixCiEnabled(): Boolean = getBoolean(DeliverySettingKeys.PR_FIX_CI, true)

    fun getInt(
        key: String,
        default: Int,
    ): Int = raw(key)?.trim()?.toIntOrNull() ?: default

    fun getLong(
        key: String,
        default: Long,
    ): Long = raw(key)?.trim()?.toLongOrNull() ?: default

    fun getBoolean(
        key: String,
        default: Boolean,
    ): Boolean = raw(key)?.trim()?.lowercase()?.let { it == "true" || it == "1" } ?: default

    fun getList(
        key: String,
        default: List<String>,
    ): List<String> {
        val v = raw(key) ?: return default
        return try {
            mapper.readValue(v, Array<String>::class.java).toList()
        } catch (e: Exception) {
            logger.warn { "delivery setting '$key' is not a JSON string array; using default. ($v)" }
            default
        }
    }

    /**
     * The Jira status this project named for [step] (`delivery.jira-status-map`), or null when it named none. Nothing
     * stands in for a missing name: workflows differ between organizations, so the portal takes no step it was not given
     * a status for.
     */
    fun jiraStatus(step: JiraStep): String? = named(DeliverySettingKeys.JIRA_STATUS_MAP, step.key)

    /** The Jira status this project named for [step] of a QA bug's fix (`delivery.bug-status-map`); null when none. */
    fun bugStatus(step: BugStep): String? = named(DeliverySettingKeys.BUG_STATUS_MAP, step.key)

    /** The text [setting]'s JSON object holds under [name]; null when the setting is unset or unreadable, or the text blank. */
    private fun named(
        setting: String,
        name: String,
    ): String? {
        val value = raw(setting) ?: return null
        val names =
            try {
                mapper.readValue(value, Map::class.java)
            } catch (e: Exception) {
                logger.warn { "delivery setting '$setting' is not a JSON object: nothing is named in it. ($value)" }
                return null
            }
        return (names[name] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun getStringMap(
        key: String,
        default: Map<String, String>,
    ): Map<String, String> {
        val v = raw(key) ?: return default
        return try {
            @Suppress("UNCHECKED_CAST")
            mapper.readValue(v, Map::class.java) as Map<String, String>
        } catch (e: Exception) {
            logger.warn { "delivery setting '$key' is not a JSON object; using default. ($v)" }
            default
        }
    }

    /**
     * Accounts whose approval is not a human one. Empty means the human-approval gate is asleep — which is
     * the state a fresh installation is in, and the behaviour that shipped before the gate existed.
     */
    fun botLogins(): Set<String> =
        getString(DeliverySettingKeys.REVIEWERS_BOTS, "")
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    companion object {
        /**
         * Where every project's directory lives, under the repositories' base. Dot-prefixed like every directory the portal
         * keeps there (`.worktrees`, `.sources`, `.gradle` …), so no clone can be named the same.
         */
        const val PROJECTS_DIR = ".projects"

        /**
         * A project's directory name: lowercase letters, digits and hyphens, not starting with a hyphen — no `..`, no
         * slash. The same rule as the database's `ck_projects_storage_key`.
         */
        private val STORAGE_KEY = Regex("^[a-z0-9][a-z0-9-]{0,62}$")

        /**
         * Settings whose empty value is a choice — no dev-testing label, no sync label, no label put on an issue when work
         * starts, no frontend folders, no bot reviewers — rather than "use the default". Saved empty through Settings, they
         * read as "". Any other setting saved empty reads as its default, so clearing one is never a way to break it.
         */
        val EMPTY_IS_A_VALUE =
            setOf(
                DeliverySettingKeys.QA_DEV_TESTING_LABEL,
                DeliverySettingKeys.JIRA_SYNC_LABEL,
                DeliverySettingKeys.JIRA_AI_LABEL,
                DeliverySettingKeys.FRONTEND_PATHS,
                DeliverySettingKeys.REVIEWERS_BOTS,
            )
    }

    fun getStringListMap(
        key: String,
        default: Map<String, List<String>>,
    ): Map<String, List<String>> {
        val v = raw(key) ?: return default
        return try {
            @Suppress("UNCHECKED_CAST")
            (mapper.readValue(v, Map::class.java) as Map<String, *>).mapValues { (_, value) ->
                (value as List<*>).map { it.toString() }
            }
        } catch (e: Exception) {
            logger.warn { "delivery setting '$key' is not a JSON object of string arrays; using default. ($v)" }
            default
        }
    }
}
