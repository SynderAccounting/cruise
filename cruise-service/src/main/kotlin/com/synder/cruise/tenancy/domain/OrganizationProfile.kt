package com.synder.cruise.tenancy.domain

import com.synder.cruise.shared.text.TextRules
import java.security.SecureRandom

/**
 * The rules of an organization's name, website and slug — what Organization settings → Profile and the new-organization
 * wizard check, and what the database holds (`organizations.name` varchar(200), `website` varchar(255), `slug` varchar(63),
 * unique).
 */
object OrganizationProfile {
    /** The longest name: `organizations.name` is varchar(200). */
    const val NAME_MAX_LENGTH = 200

    /** The longest website: `organizations.website` is varchar(255). */
    const val WEBSITE_MAX_LENGTH = 255

    const val NAME_PROBLEM = "The organization's name is 1 to 200 characters"

    const val NAME_CONTROL_PROBLEM = "Enter the organization's name without control characters"

    const val WEBSITE_PROBLEM = "The website is an http:// or https:// address"

    const val WEBSITE_LENGTH_PROBLEM = "The website is 255 characters at most"

    /** An address with a host: `http://` or `https://`, no spaces. */
    val WEBSITE = Regex("""https?://[^\s/?#]+\.[^\s]*""", RegexOption.IGNORE_CASE)

    /** The longest slug: `organizations.slug` is varchar(63). */
    private const val SLUG_MAX_LENGTH = 63

    /** A slug when the name has no letter or digit it can keep. */
    private const val NAMELESS = "organization"

    /** What a slug cannot hold: anything but lower-case letters, digits and hyphens. */
    private val NOT_IN_A_SLUG = Regex("[^a-z0-9-]+")

    /** How many characters a taken slug's suffix has, after its hyphen. */
    private const val SUFFIX_LENGTH = 4

    /** What a taken slug's suffix is drawn from. */
    private const val SUFFIX_CHARACTERS = "abcdefghijklmnopqrstuvwxyz0123456789"

    /** Draws a taken slug's suffix: one no one can guess from the slugs made before. */
    private val random = SecureRandom()

    /**
     * [name] trimmed; throws [IllegalArgumentException] with [NAME_PROBLEM] when it is empty or too long, and with
     * [NAME_CONTROL_PROBLEM] when it holds a control character — a line break included — as a person's name may not
     * ([TextRules.NO_CONTROL_CHARACTERS]).
     */
    fun nameOf(name: String?): String {
        val trimmed = name?.trim()?.takeIf { it.isNotEmpty() && it.length <= NAME_MAX_LENGTH } ?: throw IllegalArgumentException(NAME_PROBLEM)
        require(TextRules.hasNoControlCharacters(trimmed)) { NAME_CONTROL_PROBLEM }
        return trimmed
    }

    /**
     * [website] trimmed — null when empty; throws [IllegalArgumentException] with [WEBSITE_LENGTH_PROBLEM] when it is too
     * long, and with [WEBSITE_PROBLEM] when it is no http(s) address.
     */
    fun websiteOf(website: String?): String? {
        val trimmed = website?.trim()?.ifEmpty { null } ?: return null
        require(trimmed.length <= WEBSITE_MAX_LENGTH) { WEBSITE_LENGTH_PROBLEM }
        require(WEBSITE.matches(trimmed)) { WEBSITE_PROBLEM }
        return trimmed
    }

    /**
     * The slug of a new organization named [name]: its lower-case letters, digits and hyphens, every other run of characters
     * a hyphen, cut to 63 — "organization" when nothing is left. While [taken] says another organization has it, a hyphen and
     * four lower-case letters or digits drawn at random take the place of its end, drawn again while that one is taken too:
     * never a count, so a slug does not tell its creator how many organizations share the name.
     */
    fun slugOf(
        name: String,
        taken: (String) -> Boolean,
    ): String {
        val base = fit(name.lowercase().replace(NOT_IN_A_SLUG, "-").trim('-'), suffix = "").ifEmpty { NAMELESS }
        if (!taken(base)) return base
        return generateSequence { fit(base, suffix = "-${randomSuffix()}") }.first { !taken(it) }
    }

    /** [SUFFIX_LENGTH] characters of [SUFFIX_CHARACTERS], each drawn by [random]. */
    private fun randomSuffix(): String = String(CharArray(SUFFIX_LENGTH) { SUFFIX_CHARACTERS[random.nextInt(SUFFIX_CHARACTERS.length)] })

    /** [slug] cut so that [suffix] fits after it within 63 characters, with no hyphen left where it was cut. */
    private fun fit(
        slug: String,
        suffix: String,
    ): String = slug.take(SLUG_MAX_LENGTH - suffix.length).trimEnd('-') + suffix
}
