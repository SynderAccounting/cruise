package com.synder.cruise.skills.service

import com.synder.cruise.shared.text.TextRules
import com.synder.cruise.skills.domain.SkillSourceType
import java.io.File

/**
 * The skills of a Claude Code plugin, [plugin], that the marketplace of a public GitHub repository lists ([marketplace]):
 * read from the marketplace's newest commit, wherever its entry puts the plugin's files ([PluginFetcher]). With [ref] — the
 * commit of the repository holding the plugin's files that a preview read — an install or an update takes that commit only.
 */
class PluginSource(
    val marketplace: GitHubSkillRepository,
    val plugin: String,
    override val ref: String? = null,
) : SkillSource {
    override val type: SkillSourceType = SkillSourceType.PLUGIN

    override val defaultName: String = plugin.take(SkillSource.MAX_NAME)

    override val pluginName: String get() = plugin

    override fun fetch(
        fetcher: SkillFetcher,
        stage: File,
    ): FetchedCollection = fetcher.fromPlugin(this, stage)

    companion object {
        /**
         * Plugin [plugin] of the marketplace at [url], at commit [ref] when given; refused when [url] is no public GitHub
         * repository's address, or [plugin] no plugin's name.
         */
        fun of(
            url: String,
            plugin: String?,
            ref: String? = null,
        ): PluginSource {
            val marketplace = GitHubSkillRepository.parse(url) ?: throw SkillRefusal.badAddress()
            val name = plugin?.trim()?.takeIf { it.isNotEmpty() && it.length <= MarketplaceFile.MAX_NAME && TextRules.hasNoControlCharacters(it) }
            return PluginSource(marketplace, name ?: throw SkillRefusal.badPlugin(), ref?.trim()?.takeIf { it.isNotEmpty() })
        }
    }
}
