package com.synder.cruise.skills.service

import com.synder.cruise.security.Caller
import com.synder.cruise.skills.dto.MarketplacePluginResponse
import com.synder.cruise.skills.dto.MarketplaceResponse
import java.util.UUID
import org.springframework.stereotype.Service

/**
 * A Claude Code plugin marketplace read for a manager to choose a plugin of: its repository copied as an install copies one
 * ([PluginFetcher]) and its list read, installing nothing. Each plugin says where its files are and whether Cruise installs
 * it — a folder of the marketplace that is there, or a public GitHub repository — and why not. One read at a time per
 * organization, as a change; none while Claude is not ready for the organization's sessions ([ClaudeReadiness]), as no
 * install is.
 */
@Service
class MarketplaceService(
    private val directories: SkillDirectories,
    private val plugins: PluginFetcher,
    private val lock: SkillLibraryLock,
    private val readiness: ClaudeReadiness,
) {
    /** The marketplace of the public GitHub repository at [url]; refused when [url] is no such repository's address. */
    fun read(
        orgId: UUID,
        url: String,
    ): MarketplaceResponse {
        val repository = GitHubSkillRepository.parse(url) ?: throw SkillRefusal.badAddress()
        Caller.refuseDemo()
        readiness.require(orgId)
        return lock.locked(orgId) {
            directories.staged(orgId) { stage ->
                val read =
                    try {
                        plugins.readMarketplace(repository, stage, SkillFetcher.CLONE_TIMEOUT)
                    } catch (e: CollectionProblem) {
                        throw SkillRefusal.readFailed(e.message)
                    }
                MarketplaceResponse(
                    url = repository.address,
                    name = read.marketplace.name,
                    commit = read.commit,
                    plugins = read.marketplace.plugins.map { pluginOf(it, read) },
                )
            }
        }
    }

    private fun pluginOf(
        entry: MarketplaceEntry,
        read: MarketplaceRead,
    ): MarketplacePluginResponse {
        val origin = entry.origin
        val reason =
            when {
                origin is PluginOrigin.Refused -> origin.reason
                origin is PluginOrigin.InRepository && ManifestPaths.folderIn(read.dir, origin.path) == null ->
                    "Its folder, ${origin.path.ifEmpty { "the root" }}, is not in the marketplace's repository"
                else -> null
            }
        return MarketplacePluginResponse(
            name = entry.name,
            description = entry.description,
            version = entry.version,
            source = origin.words,
            installable = reason == null,
            reason = reason,
        )
    }
}
