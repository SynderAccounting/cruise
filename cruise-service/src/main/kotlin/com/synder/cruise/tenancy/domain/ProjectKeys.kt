package com.synder.cruise.tenancy.domain

/**
 * The rules of a project's key and of the directory a new project gets. The key is the project's address, `/p/{key}`, and
 * never changes; the database holds the same rule (`ck_projects_key`). The directory name — the storage
 * key — never changes either, and is a name of its own under the repositories' base (`ck_projects_storage_key`).
 */
object ProjectKeys {
    /** The longest key: `projects.key` is varchar(40). */
    const val MAX_LENGTH = 40

    const val FORMAT_PROBLEM =
        "A project's key is 1 to 40 lower-case letters, digits and hyphens, starting and ending with a letter or a digit"

    const val ID_PROBLEM = "A project's key cannot be spelled like a project's id"

    /** The longest storage key: `projects.storage_key` is varchar(63), a directory name. */
    private const val STORAGE_MAX_LENGTH = 63

    /** The same pattern as `ck_projects_key`. */
    private val FORMAT = Regex("^[a-z0-9](?:[a-z0-9-]{0,38}[a-z0-9])?$")

    /** A request names its project by id before key (`TenantAccessService`): a key spelled like an id would name another project. */
    private val ID_SHAPED = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** What a directory name cannot hold, in a slug: anything but lower-case letters, digits and hyphens. */
    private val NOT_IN_A_NAME = Regex("[^a-z0-9-]+")

    /** Why [key] cannot be a project's key; null when it can. */
    fun problemWith(key: String): String? =
        when {
            !FORMAT.matches(key) -> FORMAT_PROBLEM
            ID_SHAPED.matches(key) -> ID_PROBLEM
            else -> null
        }

    /**
     * The directory name of a new project with [key] in the organization whose slug is [orgSlug]: `{orgSlug}-{key}`, cut
     * to 63 characters; while [taken] says another project — of any organization — has it, `-2`, `-3`… in place of its
     * end. A name of its own: lower-case letters, digits and hyphens, a letter or a digit first.
     */
    fun storageKey(
        orgSlug: String,
        key: String,
        taken: (String) -> Boolean,
    ): String {
        val slug = orgSlug.lowercase().replace(NOT_IN_A_NAME, "-").trim('-')
        val name = fit(listOf(slug, key).filter { it.isNotEmpty() }.joinToString("-"), suffix = "")
        if (!taken(name)) return name
        return generateSequence(2) { it + 1 }.map { fit(name, suffix = "-$it") }.first { !taken(it) }
    }

    /** [name] cut so that [suffix] fits after it within 63 characters, with no hyphen left where it was cut. */
    private fun fit(
        name: String,
        suffix: String,
    ): String = name.take(STORAGE_MAX_LENGTH - suffix.length).trimEnd('-') + suffix
}
