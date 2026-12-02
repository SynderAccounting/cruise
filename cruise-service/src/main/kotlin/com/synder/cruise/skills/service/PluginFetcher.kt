package com.synder.cruise.skills.service

import com.synder.cruise.delivery.service.readable
import java.io.File
import java.nio.file.Path
import java.time.Duration
import org.springframework.stereotype.Component

/**
 * A Claude Code plugin's files fetched into a staging directory and read, as a GitHub repository's are ([RepositoryGit], the
 * same limits and time): its marketplace's repository copied at its newest commit and its list read ([MarketplaceFile]), its
 * entry found by name, and its files — a folder of that copy, or of another public GitHub repository copied as the entry
 * names it. The plugin's whole folder is kept, made fit to keep ([CollectionTree]); only its skills are read
 * ([PluginFolders]) and what else it holds is counted ([PluginLeftOut]). Throws [CollectionProblem] saying why it cannot.
 */
@Component
class PluginFetcher(
    private val repositories: RepositoryGit,
    private val limits: CollectionLimits = CollectionLimits(),
) {
    /** The marketplace of [repository], copied into [stage] at its newest commit within [timeout] and read. */
    fun readMarketplace(
        repository: GitHubSkillRepository,
        stage: File,
        timeout: Duration,
    ): MarketplaceRead {
        val dir = File(stage, "marketplace")
        val commit = repositories.clone(repository, dir, timeout)
        CollectionTree.prepare(dir.toPath(), limits, REPOSITORY)
        return MarketplaceRead(dir.toPath(), commit, MarketplaceFile.read(dir.toPath(), repository.repo))
    }

    /** [source]'s plugin fetched into [stage] within [timeout] in all, and read. */
    fun fetch(
        source: PluginSource,
        stage: File,
        timeout: Duration,
    ): FetchedCollection {
        val deadline = System.nanoTime() + timeout.toNanos()
        val market = readMarketplace(source.marketplace, stage, timeout)
        val entry = entryOf(market, source)
        return when (val origin = entry.origin) {
            is PluginOrigin.InRepository -> read(folderOf(market.dir, origin.path, source.marketplace), source, entry, market.commit)
            is PluginOrigin.OnGitHub -> {
                val left =
                    Duration.ofNanos(deadline - System.nanoTime()).takeIf { it >= MIN_LEFT }
                        ?: throw CollectionProblem("Reading the plugin ${source.plugin} took longer than ${timeout.readable()}: try again later")
                val dir = File(stage, "plugin")
                val commit = repositories.clone(origin.repository, dir, left, origin.pin)
                CollectionTree.prepare(dir.toPath(), limits, REPOSITORY)
                read(folderOf(dir.toPath(), origin.path, origin.repository), source, entry, commit)
            }
            is PluginOrigin.Refused -> throw CollectionProblem("The plugin ${source.plugin} cannot be installed: ${origin.reason}")
        }
    }

    /**
     * The commit of the repository holding plugin [plugin]'s files that an install would take now, as [market] lists it: the
     * marketplace's own for a folder of it, else read within [timeout], git working in [stage].
     */
    fun newestCommit(
        market: MarketplaceRead,
        source: PluginSource,
        stage: File,
        timeout: Duration,
    ): String =
        when (val origin = entryOf(market, source).origin) {
            is PluginOrigin.InRepository -> market.commit
            is PluginOrigin.OnGitHub -> repositories.newestCommit(origin.repository, stage, timeout, origin.pin)
            is PluginOrigin.Refused -> throw CollectionProblem("The plugin ${source.plugin} cannot be installed: ${origin.reason}")
        }

    /** The plugin at [root] as [source]'s collection keeps it, its files' commit [commit]: its whole folder, its skills read. */
    private fun read(
        root: Path,
        source: PluginSource,
        entry: MarketplaceEntry,
        commit: String,
    ): FetchedCollection {
        val bytes = CollectionTree.prepare(root, limits, PLUGIN)
        val components = (JsonFiles.read(root, MANIFEST)?.let(PluginComponents::of) ?: PluginComponents.NONE) + entry.components
        val folders = PluginFolders.skillsOf(root, components)
        if (folders.size > limits.maxSkills) throw CollectionProblem(limits.tooManySkills(PLUGIN))
        val scan = SkillScanner.scanFolders(root.toFile(), folders, rootName = source.plugin)
        if (scan.skills.isEmpty()) throw CollectionProblem("The plugin ${source.plugin} holds no skill: Cruise installs a plugin's skills only")
        val plugin = FetchedPlugin(source.plugin, folders, PluginLeftOut.of(root, components))
        return FetchedCollection(root, source.marketplace.address, commit, scan, bytes, plugin)
    }

    private fun entryOf(
        market: MarketplaceRead,
        source: PluginSource,
    ): MarketplaceEntry =
        market.marketplace.plugin(source.plugin)
            ?: throw CollectionProblem(
                "${source.marketplace.address} lists no plugin called ${source.plugin}: it was renamed or removed from the marketplace",
            )

    private fun folderOf(
        dir: Path,
        path: String,
        repository: GitHubSkillRepository,
    ): Path = ManifestPaths.folderIn(dir, path) ?: throw CollectionProblem("The plugin's folder, $path, is not in ${repository.address}")

    companion object {
        /** The plugin's own manifest, which a plugin may leave out. */
        const val MANIFEST = ".claude-plugin/plugin.json"

        private const val REPOSITORY = "The repository"
        private const val PLUGIN = "The plugin"

        /** The least time a plugin's own repository is given to be copied in, once its marketplace is read. */
        private val MIN_LEFT: Duration = Duration.ofSeconds(1)
    }
}
