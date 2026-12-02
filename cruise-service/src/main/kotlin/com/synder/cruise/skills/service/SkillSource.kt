package com.synder.cruise.skills.service

import com.synder.cruise.shared.text.TextRules
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillSourceType
import java.io.File

/**
 * Where a collection's files come from — a public GitHub repository ([GitHubSource]), a Claude Code plugin of a marketplace
 * on GitHub ([PluginSource]) or an uploaded `.zip` ([ArchiveSource]) — as a preview, an install or an update names it: the
 * kind of source the collection keeps, what it is called unless its installer names it, the commit a preview read ([ref])
 * when one is asked for, and how its files are fetched into a staging directory and read ([SkillFetcher]).
 */
sealed interface SkillSource {
    val type: SkillSourceType

    /** What a collection of this source is called unless its installer names it: the repository's or plugin's name, or "Your own". */
    val defaultName: String

    /** The plugin's name in its marketplace, for a plugin; null otherwise. */
    val pluginName: String? get() = null

    /**
     * The commit a preview read, which an install or an update takes only: refused once the source has moved on, so what is
     * installed is what was looked at ([movedOn]). Null to take the newest, and for an archive.
     */
    val ref: String? get() = null

    /** The files fetched into [stage] and read; throws [CollectionProblem] saying why they cannot be. */
    fun fetch(
        fetcher: SkillFetcher,
        stage: File,
    ): FetchedCollection

    /** Whether [fetched] is not what the preview read: the source has a newer commit than [ref]. */
    fun movedOn(fetched: FetchedCollection): Boolean = ref != null && fetched.sourceRef != ref

    /** The name a collection of this source is installed under: [chosen] trimmed, else [defaultName]; refused when it is no collection's name. */
    fun nameOf(chosen: String?): String {
        val name = chosen?.trim()?.takeIf { it.isNotEmpty() } ?: defaultName
        if (name.length > MAX_NAME || !TextRules.hasNoControlCharacters(name)) throw SkillRefusal.badName()
        return name
    }

    companion object {
        /** The longest name a collection has. */
        const val MAX_NAME = 80

        /**
         * Where an update of [collection] fetches its files again: its repository's default branch, or its plugin as its
         * marketplace lists it now, at [ref] when given — the commit the update's preview read — or [archive], the fixed
         * archive uploaded for it. Refused when an archive comes for a collection fetched from a source, or none for an
         * archive's; throws [CollectionProblem] when the address the collection keeps is no GitHub repository's.
         */
        fun of(
            collection: SkillCollection,
            archive: ArchiveSource?,
            ref: String? = null,
        ): SkillSource {
            if (collection.sourceType == SkillSourceType.ARCHIVE) return archive ?: throw SkillRefusal.noSource(collection.name)
            if (archive != null) throw SkillRefusal.fromGitHub(collection.name)
            val repository =
                collection.sourceUrl?.let(GitHubSkillRepository::parse)
                    ?: throw CollectionProblem("Its address, ${collection.sourceUrl}, is not a GitHub repository's")
            if (collection.sourceType == SkillSourceType.GITHUB) return GitHubSource(repository, ref)
            val plugin = collection.pluginName ?: throw CollectionProblem("It names no plugin of its marketplace")
            return PluginSource(repository, plugin, ref)
        }
    }
}
