package com.synder.cruise.configuration

/**
 * Where a project's pages live: under its organization's slug and its own key, `/o/{orgSlug}/p/{projectKey}`. Neither
 * ever changes — a slug is given once, a key never changes — so a link once written keeps working.
 */
data class ProjectAddress(
    val orgSlug: String,
    val projectKey: String,
)
